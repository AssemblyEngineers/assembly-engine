package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.GameSettings;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// A game for testing the core: two dimensions of two sections each, chunks whose records the test
/// chooses, and a log of every question the core asked.
///
/// It enforces the threading contract of [GameAccess]: a world question outside a server-thread
/// task fails. Each task given to [#onServerThread] advances the game time by one tick, so the tick
/// a route reports says which task it read in. A task given to [#afterTick] waits for [#tick].
///
/// It also holds a world of cells with a memory and a disk, so a test can save chunks the way the
/// game does, honoring a [SaveFence], and [#crash] a server: what was only in memory is lost.
final class FakeGame implements GameAccess {
  static final String OVERWORLD = "minecraft:overworld";
  static final String NETHER = "minecraft:the_nether";
  static final int LAYERS = 32;
  static final long CELLS_PER_CHUNK = 16L * 16L * LAYERS;
  static final int BIOME_CELLS_PER_CHUNK = 4 * LAYERS;
  static final String PLAINS = "minecraft:plains";
  static final long FIRST_TICK = 1000;
  static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  /// A write the core asked for.
  ///
  /// @param dimension the dimension
  /// @param at the cell
  /// @param content what the core wrote
  /// @param drops the drops it allowed
  record Write(String dimension, Position at, Content content, ItemDrops drops) {}

  /// A call that moved the entities out of cells.
  ///
  /// @param cells the cells the core gave
  /// @param writesBefore how many writes the core had made when it asked, so a test can tell a call
  ///   made after the whole unit from one made between its writes
  record Relocation(List<Position> cells, int writesBefore) {}

  /// A chunk of a dimension the core retained.
  private record Held(String dimension, ChunkPos chunk) {}

  /// An item the game dropped for the block that stood in a cell, which the core held or added.
  record Popped(String dimension, Position at) {}

  /// A write of one content to one cell, which makes the game change other cells.
  private record Trigger(String dimension, Position at, Content content) {}

  /// A cell the game changes in reaction to a write, and what it changes it to.
  private record Reaction(Position at, Content becomes) {}

  /// What a write that throws partway leaves in its cell, and what it throws.
  private record HalfWrite(Content left, Supplier<RuntimeException> fault) {}

  /// A block in one cell that has another as its support.
  private record Dependence(String dimension, Position dependent, Position support) {}

  /// A question whether a block would lose its support.
  ///
  /// @param dependent the cell of the block
  /// @param support the cell asked about
  /// @param content what that cell would hold
  record SupportQuestion(Position dependent, Position support, Content content) {}

  /// The calls of one kind that throw: the numbers, counted from when the test armed them, and what
  /// they throw.
  private static final class Failing {
    final Set<Integer> numbers;
    final Supplier<RuntimeException> fault;
    int calls;

    Failing(Set<Integer> numbers, Supplier<RuntimeException> fault) {
      this.numbers = numbers;
      this.fault = fault;
    }
  }

  private final List<Info.Dimension> dimensions =
      new ArrayList<>(
          List.of(
              new Info.Dimension(OVERWORLD, -64, LAYERS), new Info.Dimension(NETHER, 0, LAYERS)));
  private final Map<String, Map<ChunkPos, ChunkRecord>> records = new LinkedHashMap<>();
  private final Set<ChunkPos> undecodable = new LinkedHashSet<>();
  private final Map<ChunkPos, List<String>> biomeCells = new LinkedHashMap<>();
  private final List<String> questions = new ArrayList<>();
  private final Map<String, Long> firstAsked = new LinkedHashMap<>();
  private final Map<String, Map<Position, Content>> memory = new LinkedHashMap<>();
  private final Map<String, Map<Position, Content>> disk = new LinkedHashMap<>();
  private final Map<Held, Integer> retained = new LinkedHashMap<>();
  private final Map<Held, Integer> retainedAt = new LinkedHashMap<>();
  private final List<ChunkPos> retains = new ArrayList<>();
  private final Map<ChunkPos, Integer> slowEntities = new LinkedHashMap<>();
  private final List<Write> writes = new ArrayList<>();
  private final List<Popped> heldDrops = new ArrayList<>();
  private final List<Popped> addedDrops = new ArrayList<>();
  private final List<Popped> discardedDrops = new ArrayList<>();
  private final Map<Trigger, List<Reaction>> reactions = new LinkedHashMap<>();
  private final Map<Trigger, Supplier<RuntimeException>> breaking = new LinkedHashMap<>();
  private final Map<Trigger, HalfWrite> halfWrites = new LinkedHashMap<>();
  private final Map<Trigger, Content> altered = new LinkedHashMap<>();
  private final Map<Dependence, Set<Content>> dependences = new LinkedHashMap<>();
  private final List<SupportQuestion> supportQuestions = new ArrayList<>();
  private final List<Relocation> relocations = new ArrayList<>();
  private final ConcurrentLinkedQueue<Runnable> queued = new ConcurrentLinkedQueue<>();
  private Map<String, List<ChunkPos>> forceloaded = Map.of();
  private Registry registry = Fixtures.registry();
  private String failure = "";
  private long tick = FIRST_TICK;
  private boolean inTask;
  private long nanos;
  private long nanosPerReading;
  private int ticksRun;
  private int mostRetained;
  private boolean keepsHalvesWithTheirOwn;
  private Position stuck = new Position(Long.MIN_VALUE, 0, 0);
  private Path journal;
  private Runnable whenRetained = () -> {};
  private Runnable whenAddingDrop = () -> {};
  private Runnable whenRead = () -> {};
  private int hookedRead;
  private int chunkReads;
  private final Map<String, Failing> failing = new LinkedHashMap<>();
  private volatile boolean shutDown;

  /// Sets the record of one chunk.
  FakeGame chunk(String dimension, int cx, int cz, ChunkRecord record) {
    records
        .computeIfAbsent(dimension, ignored -> new LinkedHashMap<>())
        .put(new ChunkPos(cx, cz), record);
    return this;
  }

  /// Makes every chunk of the inclusive range full.
  FakeGame full(String dimension, int fromX, int fromZ, int toX, int toZ) {
    for (int cz = fromZ; cz <= toZ; cz++) {
      for (int cx = fromX; cx <= toX; cx++) {
        chunk(dimension, cx, cz, ChunkRecord.FULL);
      }
    }
    return this;
  }

  /// Makes the cells of a full chunk fail to decode.
  FakeGame undecodable(int cx, int cz) {
    undecodable.add(new ChunkPos(cx, cz));
    return this;
  }

  /// Replaces the dimensions the server has, in the given order.
  FakeGame withDimensions(Info.Dimension... replacement) {
    dimensions.clear();
    dimensions.addAll(List.of(replacement));
    return this;
  }

  /// Sets the forceloaded chunks of each dimension.
  FakeGame forceloaded(Map<String, List<ChunkPos>> chunks) {
    forceloaded = chunks;
    return this;
  }

  /// Sets the registry the game dumps.
  FakeGame registry(Registry dump) {
    registry = dump;
    return this;
  }

  /// Makes the registry dump break an invariant with the given message.
  FakeGame failingRegistry(String message) {
    failure = message;
    return this;
  }

  /// Sets the game time.
  FakeGame at(long gameTime) {
    tick = gameTime;
    return this;
  }

  /// Makes every reading of the work clock a number of nanoseconds later than the one before, so a
  /// test decides how many units fit in the 20 ms of a tick.
  FakeGame nanosPerReading(long step) {
    nanosPerReading = step;
    return this;
  }

  /// Runs a hook each time the core retains a chunk, which a test uses to look at the server while
  /// the core restores.
  FakeGame onRetain(Runnable hook) {
    whenRetained = hook;
    return this;
  }

  /// Runs a hook as the game is about to add each held item, which a test uses to stop the server
  /// while the game is adding a group.
  FakeGame onAddHeldDrop(Runnable hook) {
    whenAddingDrop = hook;
    return this;
  }

  /// Puts the journal in a directory, such as the one a game that crashed left.
  FakeGame journalIn(Path directory) {
    journal = directory;
    return this;
  }

  /// Makes the entities of a chunk load only a number of ticks after the chunk is retained, as the
  /// game's do.
  FakeGame slowEntities(int cx, int cz, int ticks) {
    slowEntities.put(new ChunkPos(cx, cz), ticks);
    return this;
  }

  /// Makes the next write fail with a broken invariant, as a game that refuses a cell does.
  FakeGame failNextWrite() {
    return failWrites(1);
  }

  /// Makes the writes numbered from now (the next is 1) fail with a broken invariant.
  FakeGame failWrites(Integer... numbers) {
    return failCalls(
        "writeCell", () -> new IllegalStateException("the game refused a cell"), numbers);
  }

  /// Makes selected calls of a method throw, counting from 1 when armed. For `addHeldDrop`, the
  /// count is per entity passed to the game.
  FakeGame failCalls(String call, Supplier<RuntimeException> fault, Integer... numbers) {
    failing.put(call, new Failing(new LinkedHashSet<>(List.of(numbers)), fault));
    return this;
  }

  private void maybeFail(String call) {
    Failing armed = failing.get(call);
    if (armed != null && armed.numbers.contains(++armed.calls)) {
      throw armed.fault.get();
    }
  }

  /// Makes the entities of one cell have nowhere to go.
  FakeGame stuckAt(Position cell) {
    stuck = cell;
    return this;
  }

  /// Puts a cell in the world, in memory and on disk, as it was before the test began.
  FakeGame cell(String dimension, long x, long y, long z, Content content) {
    var at = new Position(x, y, z);
    memory.computeIfAbsent(dimension, ignored -> new LinkedHashMap<>()).put(at, content);
    disk.computeIfAbsent(dimension, ignored -> new LinkedHashMap<>()).put(at, content);
    return this;
  }

  /// Makes the game change another cell in memory whenever the core writes `content` to `written`,
  /// in the same call, as the shape update does that removes a block whose support the write took
  /// away. The reactions to one write happen in the order the test adds them, and one cell may
  /// react more than once. The other cell's chunk need not be retained.
  FakeGame reacts(Position written, Content content, Position other, Content becomes) {
    reactions
        .computeIfAbsent(new Trigger(OVERWORLD, written, content), ignored -> new ArrayList<>())
        .add(new Reaction(other, becomes));
    return this;
  }

  /// Makes the write of `content` to `written` leave `left` in the cell, and tell the caller
  /// nothing of it, as a block entity does that drops the stack of an item it cannot load from the
  /// data it was given.
  FakeGame alters(Position written, Content content, Content left) {
    altered.put(new Trigger(OVERWORLD, written, content), left);
    return this;
  }

  /// Makes the game keep a half of a two-cell block (a content whose `half` is `lower` or `upper`)
  /// only beside the other half of its own block, as it does for a door or a tall plant: a write
  /// turns to air each such half above or below the cell that has no half of its block beside it on
  /// its other side, and each cell that turns to air does the same in turn, whichever half is
  /// written first. The cells it turns to air are changes the game makes in the write's own call.
  FakeGame keepsHalvesWithTheirOwn() {
    keepsHalvesWithTheirOwn = true;
    return this;
  }

  /// Makes the write of `content` to `written` throw what the supplier makes once the game has made
  /// its reactions to it, as a block whose `neighborChanged` throws after a shape update removed
  /// another does: the cells it changed stay changed.
  FakeGame breaksAfterReacting(
      Position written, Content content, Supplier<RuntimeException> fault) {
    breaking.put(new Trigger(OVERWORLD, written, content), fault);
    return this;
  }

  /// Makes the write of `content` to `written` leave `left` in the cell and throw what the supplier
  /// makes, as a write does that sets the block and then fails to load its block entity's data.
  FakeGame breaksHalfwayThrough(
      Position written, Content content, Content left, Supplier<RuntimeException> fault) {
    halfWrites.put(new Trigger(OVERWORLD, written, content), new HalfWrite(left, fault));
    return this;
  }

  /// Makes the block in `dependent` have `support` as its support, which the game keeps in place
  /// only while `support` holds one of `keeping`, as its `canSurvive` decides. The test puts the
  /// block in its cell itself.
  FakeGame dependsOn(Position dependent, Position support, Content... keeping) {
    dependences.put(
        new Dependence(OVERWORLD, dependent, support), new LinkedHashSet<>(List.of(keeping)));
    return this;
  }

  /// Changes a cell in memory only, as a player does.
  void change(String dimension, long x, long y, long z, Content content) {
    memory
        .computeIfAbsent(dimension, ignored -> new LinkedHashMap<>())
        .put(new Position(x, y, z), content);
  }

  /// What a cell holds in memory.
  Content memoryAt(String dimension, long x, long y, long z) {
    return memory.getOrDefault(dimension, Map.of()).getOrDefault(new Position(x, y, z), AIR);
  }

  /// What a cell holds on disk.
  Content diskAt(String dimension, long x, long y, long z) {
    return disk.getOrDefault(dimension, Map.of()).getOrDefault(new Position(x, y, z), AIR);
  }

  /// Saves every chunk with a cell in memory that the fence does not hold, as the game's autosave
  /// does.
  void save(SaveFence fence) {
    for (Map.Entry<String, Map<Position, Content>> world : memory.entrySet()) {
      for (Map.Entry<Position, Content> cell : world.getValue().entrySet()) {
        ChunkPos chunk = Chunks.of(cell.getKey());
        if (!fence.holds(world.getKey(), chunk.cx(), chunk.cz())) {
          disk.computeIfAbsent(world.getKey(), ignored -> new LinkedHashMap<>())
              .put(cell.getKey(), cell.getValue());
        }
      }
    }
  }

  /// Loses everything that was only in memory, as a killed server does: the world is what the disk
  /// holds, nothing is retained and no task waits.
  void crash() {
    memory.clear();
    for (Map.Entry<String, Map<Position, Content>> world : disk.entrySet()) {
      memory.put(world.getKey(), new LinkedHashMap<>(world.getValue()));
    }
    retained.clear();
    retainedAt.clear();
    heldDrops.clear();
    queued.clear();
  }

  /// Runs one tick: the game time advances, then the tasks queued before it run.
  synchronized void tick() {
    tick++;
    ticksRun++;
    int waiting = queued.size();
    for (int i = 0; i < waiting; i++) {
      Runnable task = queued.poll();
      inTask = true;
      try {
        task.run();
      } finally {
        inTask = false;
      }
    }
  }

  /// Ticks until the condition holds, giving the journal's writer thread a moment between ticks,
  /// and fails the test when it does not hold in time.
  void tickUntil(BooleanSupplier condition) {
    for (int attempt = 0; attempt < 2000; attempt++) {
      if (condition.getAsBoolean()) {
        return;
      }
      tick();
      pause();
    }
    throw new AssertionError("the condition did not hold after 2000 ticks");
  }

  /// Waits for the journal's writer thread to hand a confirmation back, which is a task waiting for
  /// the next tick.
  void awaitQueued() {
    for (int attempt = 0; attempt < 5000 && queued.isEmpty(); attempt++) {
      pause();
    }
    if (queued.isEmpty()) {
      throw new AssertionError("no task was queued for the next tick");
    }
  }

  /// Lets a test replay a scheduled task while a requested shutdown has yet to take effect.
  void repeatNextTask() {
    queued.add(queued.element());
  }

  /// Waits for the journal's writer thread to hand a confirmation back, then runs the tick that
  /// receives it.
  void tickAfterConfirmation() {
    awaitQueued();
    tick();
  }

  private static void pause() {
    try {
      Thread.sleep(1);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError("interrupted while waiting for the journal", e);
    }
  }

  /// The game time now.
  long now() {
    return tick;
  }

  /// Every write the core asked for, in order.
  List<Write> writes() {
    return List.copyOf(writes);
  }

  /// Every call that moved entities out of cells, in order.
  List<Relocation> relocations() {
    return List.copyOf(relocations);
  }

  /// The most chunks that were retained at the same time.
  int mostRetained() {
    return mostRetained;
  }

  /// How many chunks are retained now.
  int retainedNow() {
    return retained.size();
  }

  /// Every question the core asked whether a block would lose its support, in order.
  List<SupportQuestion> supportQuestions() {
    return List.copyOf(supportQuestions);
  }

  /// Every chunk the core retained, in order, once each time it retained it.
  List<ChunkPos> retains() {
    return List.copyOf(retains);
  }

  /// Whether the core asked the game to shut the server down.
  boolean shutDownRequested() {
    return shutDown;
  }

  /// Every question the core asked, in order, as `recordOf 1,2`, `readChunk 1,2` or `task`.
  List<String> questions() {
    return List.copyOf(questions);
  }

  /// The game time of the task in which a question was first asked.
  long tickOfFirst(String question) {
    Long asked = firstAsked.get(question);
    if (asked == null) {
      throw new IllegalStateException(question + " was never asked");
    }
    return asked;
  }

  @Override
  public String gameVersion() {
    return "1.20.1";
  }

  @Override
  public String modVersion() {
    return "0.1.0";
  }

  @Override
  public synchronized <T> T onServerThread(Supplier<T> task) {
    questions.add("task");
    tick++;
    inTask = true;
    try {
      return task.get();
    } finally {
      inTask = false;
    }
  }

  @Override
  public long gameTime() {
    insideTask("gameTime");
    maybeFail("gameTime");
    return tick;
  }

  @Override
  public List<Info.Dimension> dimensions() {
    insideTask("dimensions");
    return List.copyOf(dimensions);
  }

  @Override
  public GameSettings settings() {
    insideTask("settings");
    return new GameSettings(3, true, forceloaded, true);
  }

  @Override
  public Registry registry() {
    insideTask("registry");
    if (!failure.isEmpty()) {
      throw new IllegalStateException(failure);
    }
    return registry;
  }

  @Override
  public ChunkRecord recordOf(String dimension, ChunkPos chunk) {
    insideTask("recordOf");
    ask("recordOf " + chunk.cx() + "," + chunk.cz());
    return records.getOrDefault(dimension, Map.of()).getOrDefault(chunk, ChunkRecord.ABSENT);
  }

  @Override
  public boolean readChunk(
      String dimension, ChunkPos chunk, Consumer<Content> cells, Consumer<String> biomes) {
    insideTask("readChunk");
    ask("readChunk " + chunk.cx() + "," + chunk.cz());
    maybeFail("readChunk");
    if (++chunkReads == hookedRead) {
      whenRead.run();
    }
    if (undecodable.contains(chunk)) {
      return false;
    }
    // The lower half is stone and the upper half air, the order a game gives cells: layer by layer.
    for (long cell = 0; cell < CELLS_PER_CHUNK; cell++) {
      cells.accept(cell < CELLS_PER_CHUNK / 2 ? STONE : AIR);
    }
    // A biome cell holds 4 by 4 by 4 cells, so a chunk holds a quarter of its layers' worth of
    // them in the same order, and the biome is plains unless a test gave the chunk its own.
    List<String> own = biomeCells.get(chunk);
    for (int cell = 0; cell < BIOME_CELLS_PER_CHUNK; cell++) {
      biomes.accept(own == null ? PLAINS : own.get(cell));
    }
    return true;
  }

  /// Runs an action in the task that reads the chunk numbered `number` among those read, the first
  /// being 1, as the server beginning to stop during a read does.
  FakeGame whenChunkIsRead(int number, Runnable action) {
    hookedRead = number;
    whenRead = action;
    return this;
  }

  /// Gives a chunk the biome of each of its biome cells, from the lowest layer up and, in each
  /// layer, z and then x ascending.
  FakeGame biomes(int cx, int cz, List<String> cellsInOrder) {
    if (cellsInOrder.size() != BIOME_CELLS_PER_CHUNK) {
      throw new IllegalArgumentException("a chunk holds " + BIOME_CELLS_PER_CHUNK + " biome cells");
    }
    biomeCells.put(new ChunkPos(cx, cz), List.copyOf(cellsInOrder));
    return this;
  }

  @Override
  public void afterTick(Runnable task) {
    queued.add(task);
  }

  @Override
  public long monotonicNanos() {
    nanos += nanosPerReading;
    return nanos;
  }

  @Override
  public Path journalDirectory() {
    if (journal == null) {
      try {
        journal = Files.createTempDirectory("assembly-sync-journal");
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
    return journal;
  }

  @Override
  public Content readCell(String dimension, Position at) {
    insideTask("readCell");
    requireRetained(dimension, at);
    maybeFail("readCell");
    return memory.getOrDefault(dimension, Map.of()).getOrDefault(at, AIR);
  }

  @Override
  public void writeCell(
      String dimension,
      Position at,
      Content content,
      ItemDrops drops,
      BiConsumer<Position, Content> changing) {
    insideTask("writeCell");
    requireRetained(dimension, at);
    maybeFail("writeCell");
    Map<Position, Content> cells =
        memory.computeIfAbsent(dimension, ignored -> new LinkedHashMap<>());
    var trigger = new Trigger(dimension, at, content);
    HalfWrite half = halfWrites.get(trigger);
    if (half != null) {
      cells.put(at, half.left());
      throw half.fault().get();
    }
    cells.put(at, altered.getOrDefault(trigger, content));
    writes.add(new Write(dimension, at, content, drops));
    var given = new LinkedHashSet<Position>();
    for (Reaction reaction : reactions.getOrDefault(trigger, List.of())) {
      if (given.add(reaction.at())) {
        changing.accept(reaction.at(), cells.getOrDefault(reaction.at(), AIR));
      }
      // Every block the game removes in turn drops an item, as a door does.
      if (drops == ItemDrops.HOLD
          && reaction.becomes().equals(AIR)
          && !cells.getOrDefault(reaction.at(), AIR).equals(AIR)) {
        heldDrops.add(new Popped(dimension, reaction.at()));
      }
      cells.put(reaction.at(), reaction.becomes());
    }
    if (keepsHalvesWithTheirOwn) {
      popHalves(dimension, cells, at, given, changing, drops);
    }
    Supplier<RuntimeException> fault = breaking.get(trigger);
    if (fault != null) {
      throw fault.get();
    }
  }

  /// Turns to air each half next to the changed cell that lost the half of its block, and goes on
  /// from each cell it turned. The cell written is not checked itself, as the game checks the
  /// neighbors of a cell it sets. A lower half turned to air drops its block, a door as an item,
  /// while an upper half drops nothing, as the game has it.
  private void popHalves(
      String dimension,
      Map<Position, Content> cells,
      Position changed,
      Set<Position> given,
      BiConsumer<Position, Content> changing,
      ItemDrops drops) {
    var queue = new ArrayDeque<Position>(List.of(changed));
    while (!queue.isEmpty()) {
      Position from = queue.poll();
      for (long dy : new long[] {-1, 1}) {
        var next = new Position(from.x(), from.y() + dy, from.z());
        Content held = cells.getOrDefault(next, AIR);
        if (isHalf(held) && !hasItsOtherHalf(cells, next, held)) {
          if (given.add(next)) {
            changing.accept(next, held);
          }
          if (drops == ItemDrops.HOLD && "lower".equals(held.properties().get("half"))) {
            heldDrops.add(new Popped(dimension, next));
          }
          cells.put(next, AIR);
          queue.add(next);
        }
      }
    }
  }

  private static boolean isHalf(Content content) {
    String half = content.properties().get("half");
    return "lower".equals(half) || "upper".equals(half);
  }

  /// Whether the cell above a lower half, or below an upper half, holds the other half of the same
  /// block.
  private static boolean hasItsOtherHalf(Map<Position, Content> cells, Position at, Content half) {
    boolean lower = "lower".equals(half.properties().get("half"));
    var beside = new Position(at.x(), at.y() + (lower ? 1 : -1), at.z());
    Content other = cells.getOrDefault(beside, AIR);
    return isHalf(other)
        && other.block().equals(half.block())
        && !other.properties().get("half").equals(half.properties().get("half"));
  }

  @Override
  public List<ChunkPos> heldDropChunks(String dimension) {
    insideTask("heldDropChunks");
    return heldDrops.stream()
        .filter(popped -> popped.dimension().equals(dimension))
        .map(popped -> Chunks.of(popped.at()))
        .toList();
  }

  @Override
  public void releaseHeldDrops(String dimension, int count) {
    insideTask("releaseHeldDrops");
    List<Popped> items =
        heldDrops.stream().filter(popped -> popped.dimension().equals(dimension)).toList();
    List<Popped> added = items.subList(0, count);
    for (Popped popped : added) {
      // A chunk that is not retained fails here too, as the game's would not hold its entities.
      if (!entitiesLoaded(dimension, Chunks.of(popped.at()))) {
        throw new IllegalStateException("added items to a chunk whose entities are not loaded");
      }
      whenAddingDrop.run();
      maybeFail("addHeldDrop");
      addedDrops.add(popped);
    }
    // The game binding clears the group only after every add call returns.
    var left = heldDrops.iterator();
    for (int removed = 0; removed < count; ) {
      if (left.next().dimension().equals(dimension)) {
        left.remove();
        removed++;
      }
    }
  }

  @Override
  public void discardHeldDrops(String dimension) {
    insideTask("discardHeldDrops");
    discardedDrops.addAll(
        heldDrops.stream().filter(popped -> popped.dimension().equals(dimension)).toList());
    heldDrops.removeIf(popped -> popped.dimension().equals(dimension));
  }

  /// The items the core forgot, in the order the game dropped them.
  List<Popped> discardedDrops() {
    return List.copyOf(discardedDrops);
  }

  /// The items the core has held and not yet added or discarded, in the order the game dropped
  /// them.
  List<Popped> heldDrops() {
    return List.copyOf(heldDrops);
  }

  /// The items the core added to the world, in the order it added them.
  List<Popped> addedDrops() {
    return List.copyOf(addedDrops);
  }

  @Override
  public boolean losesSupport(
      String dimension, Position dependent, Position support, Content content) {
    insideTask("losesSupport");
    requireRetained(dimension, dependent);
    requireRetained(dimension, support);
    supportQuestions.add(new SupportQuestion(dependent, support, content));
    Set<Content> keeping = dependences.get(new Dependence(dimension, dependent, support));
    return keeping != null && !keeping.contains(content);
  }

  @Override
  public void retain(String dimension, ChunkPos chunk) {
    insideTask("retain");
    if (records.getOrDefault(dimension, Map.of()).get(chunk) != ChunkRecord.FULL) {
      throw new IllegalStateException("retained a chunk that is not full: " + chunk);
    }
    retains.add(chunk);
    retained.merge(new Held(dimension, chunk), 1, Integer::sum);
    retainedAt.putIfAbsent(new Held(dimension, chunk), ticksRun);
    mostRetained = Math.max(mostRetained, retained.size());
    whenRetained.run();
  }

  @Override
  public void release(String dimension, ChunkPos chunk) {
    insideTask("release");
    maybeFail("release");
    var held = new Held(dimension, chunk);
    Integer count = retained.get(held);
    if (count == null) {
      throw new IllegalStateException("released a chunk that was not retained: " + chunk);
    }
    if (count == 1) {
      retained.remove(held);
      retainedAt.remove(held);
    } else {
      retained.put(held, count - 1);
    }
  }

  @Override
  public boolean entitiesLoaded(String dimension, ChunkPos chunk) {
    insideTask("entitiesLoaded");
    var held = new Held(dimension, chunk);
    if (!retainedAt.containsKey(held)) {
      throw new IllegalStateException("asked for the entities of a chunk that is not retained");
    }
    return ticksRun >= retainedAt.get(held) + slowEntities.getOrDefault(chunk, 0);
  }

  @Override
  public Optional<Position> relocateEntities(String dimension, List<Position> cells) {
    insideTask("relocateEntities");
    relocations.add(new Relocation(List.copyOf(cells), writes.size()));
    return cells.stream().filter(cell -> cell.equals(stuck)).findFirst();
  }

  @Override
  public void shutDown() {
    shutDown = true;
  }

  private void requireRetained(String dimension, Position at) {
    if (!retained.containsKey(new Held(dimension, Chunks.of(at)))) {
      throw new IllegalStateException("the cell " + at + " was touched in a chunk not retained");
    }
  }

  private void ask(String question) {
    questions.add(question);
    firstAsked.putIfAbsent(question, tick);
  }

  private void insideTask(String question) {
    if (!inTask) {
      throw new IllegalStateException(question + " was called outside a server-thread task");
    }
  }
}
