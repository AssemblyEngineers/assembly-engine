package org.assemblyengine.engine.plan.directory;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.RandomAccess;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// The validated cells and their request layout. The units cover every write and clear exactly
/// once, and the optional stages partition those same units. Confirmation and conflict order comes
/// from the chunk files, independently of the write order.
final class PlanCellLayout {
  static final Pattern ELEMENT_NAME = Pattern.compile("[a-z][a-z0-9_]*");

  /// The name check leaves numeric range checks until after the chunk's cell schemas pass.
  static final Pattern CHUNK_NAME =
      Pattern.compile("cells/c\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)\\.json");

  private static final int MAX_UNIT_CELLS = 4096;
  private static final String CO_OWNERS = "co_owners";
  private static final String MAX_CELLS = "max_cells";
  private static final String STAGES = "stages";
  private static final Comparator<Position> BOTTOM_UP =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private final PlanReading.Cells cells;
  private final Map<Position, Cell> writes;
  private final Map<Position, List<String>> contenders;
  private final @Nullable Staging staging;

  /// Takes ownership of the chunk accumulator's write index once validation is complete.
  private PlanCellLayout(
      PlanReading.Cells cells,
      Map<Position, Cell> writes,
      @Nullable Staging staging,
      Map<Position, List<String>> contenders) {
    this.cells = cells;
    this.contenders = Map.copyOf(contenders);
    this.writes = Collections.unmodifiableMap(writes);
    this.staging = staging;
  }

  /// Reads files already checked for canonical bytes and fingerprints, in code point path order.
  /// Chunk failures take precedence over ownership, which takes precedence over the order and stage
  /// checks.
  static PlanCellLayout read(
      SequencedMap<String, PlanFile> files, PlanReading.Declared declared, PlanScope scope) {
    var chunks = new Chunks(declared, scope);
    for (Map.Entry<String, PlanFile> file : files.entrySet()) {
      String path = file.getKey();
      Matcher chunkName = CHUNK_NAME.matcher(path);
      if (chunkName.matches()) {
        chunks.read(path, chunkName, file.getValue().value());
      }
    }

    chunks.checkOwnership();
    PlanFile order =
        Objects.requireNonNull(files.get(PlanPaths.ORDER), "order.json was checked present");
    PlanReading.Cells cells = chunks.orderedCells(order.value());
    PlanFile stages = files.get(Staging.FILE);
    Staging staging = stages == null ? null : readStaging(stages.value(), cells.units());
    return new PlanCellLayout(cells, chunks.writes, staging, chunks.contenders);
  }

  Map<Position, List<String>> contenders() {
    return contenders;
  }

  /// The transaction cells and the cells kept outside the transaction.
  PlanReading.Cells cells() {
    return cells;
  }

  /// The optional, validated split of the write units into consecutive stages.
  Optional<Staging> staging() {
    return Optional.ofNullable(staging);
  }

  /// Consecutive stage boundaries in unit order. Once the counts have been fitted, the last
  /// boundary is the number of units, so selecting a stage need not revisit earlier counts. Keeping
  /// the counts as differences lets `stages.json` use the same layout as its readers.
  static final class StageOffsets extends AbstractList<Integer> implements RandomAccess {
    private final int[] offsets;

    /// Snapshots the counts in one pass, also for counts supplied as a sequential list.
    StageOffsets(List<Integer> counts) {
      offsets = new int[counts.size() + 1];
      int i = 0;
      for (int count : counts) {
        offsets[i + 1] = offsets[i] + count;
        i++;
      }
    }

    @Override
    public Integer get(int index) {
      return offsets[index + 1] - offsets[index];
    }

    @Override
    public int size() {
      return offsets.length - 1;
    }

    List<List<Cell>> units(List<List<Cell>> units, int stage) {
      return units.subList(offsets[stage], offsets[stage + 1]);
    }
  }

  /// The owners of the request's cells can be looked up by position, since unit positions and
  /// confirm positions are disjoint and each occurs once in the layout.
  static PlanReading.Cells stageCells(
      List<List<Cell>> units,
      List<PlanReading.Confirm> confirms,
      Map<Position, PlanCell.Owner> owners,
      Map<Position, List<String>> coOwners) {
    return new PlanReading.Cells(
        units,
        confirms,
        List.of(),
        ownershipOf(units, confirms, owners),
        ownershipOf(units, confirms, coOwners));
  }

  /// A request can include clears and other unowned cells, so missing entries stay absent.
  private static <T> Map<Position, T> ownershipOf(
      List<List<Cell>> units, List<PlanReading.Confirm> confirms, Map<Position, T> ownership) {
    if (ownership.isEmpty()) {
      return Map.of();
    }
    var selected = new LinkedHashMap<Position, T>();
    units.forEach(unit -> unit.forEach(cell -> keepOwner(cell.at(), ownership, selected)));
    confirms.forEach(confirm -> keepOwner(confirm.at(), ownership, selected));
    return selected;
  }

  /// The index has no null values, so a lookup also tests whether the position has an entry.
  private static <T> void keepOwner(
      Position at, Map<Position, T> ownership, Map<Position, T> selected) {
    T owner = ownership.get(at);
    if (owner != null) {
      selected.put(at, owner);
    }
  }

  /// Projects supports after the plan's other files have passed validation. A write in another
  /// stage can be an external support for this stage even though it belongs to the whole request.
  PlanReading.Supports supports(JsonValue registry) {
    Tree blocks =
        Tree.of(registry, PlanReading.Stage.SCHEMA.cause(), PlanPaths.REGISTRY).member("blocks");
    return new PlanReading.Supports(externalSupports(blocks, writes), stageSupports(blocks));
  }

  /// Each stage excludes the write positions in its own contiguous slice of validated units.
  private List<List<Position>> stageSupports(Tree blocks) {
    if (staging == null) {
      return List.of();
    }
    StageOffsets offsets = staging.offsets();
    var supports = new ArrayList<List<Position>>(offsets.size());
    for (int i = 0; i < offsets.size(); i++) {
      var stageWrites = new LinkedHashMap<Position, Cell>();
      for (List<Cell> unit : offsets.units(cells.units(), i)) {
        for (Cell cell : unit) {
          stageWrites.put(cell.at(), cell);
        }
      }

      supports.add(externalSupports(blocks, stageWrites));
    }
    return supports;
  }

  /// The distinct supports outside a request, in y, z, x order. The registry is held to its schema,
  /// so a block may be absent, and a rule may name a property its block lacks.
  private static List<Position> externalSupports(Tree blocks, Map<Position, Cell> writes) {
    var supports = new TreeSet<Position>(BOTTOM_UP);
    for (Cell cell : writes.values()) {
      Content write = cell.write();
      blocks
          .optional(write.block())
          .flatMap(block -> block.member("traits").optional("support"))
          .flatMap(rules -> supportOf(rules, write.properties()))
          .map(direction -> DirectSupport.at(cell.at(), direction))
          .filter(at -> !writes.containsKey(at))
          .ifPresent(supports::add);
    }
    return List.copyOf(supports);
  }

  /// The direction of the first rule whose conditions the written state satisfies.
  private static Optional<Registry.Direction> supportOf(
      Tree rules, Map<String, String> properties) {
    for (Tree rule : rules.array()) {
      boolean holds = true;
      for (Map.Entry<String, Tree> when : rule.member("when").entries().entrySet()) {
        holds &= when.getValue().string().equals(properties.get(when.getKey()));
      }
      if (holds) {
        String name = rule.member("direction").string();
        return Arrays.stream(Registry.Direction.values())
            .filter(direction -> direction.name().toLowerCase(Locale.ROOT).equals(name))
            .findFirst();
      }
    }
    return Optional.empty();
  }

  /// Collects cells in chunk-file order and defers cross-file refusals until every chunk passes.
  /// Contenders and co-owners are checked before primary owners, regardless of where each occurs.
  private static final class Chunks {
    private final PlanReading.Declared declared;
    private final PlanScope scope;
    private final Map<Position, Cell> writes = new LinkedHashMap<>();
    private final Map<Position, PlanCell.Owner> owners = new LinkedHashMap<>();
    private final Map<Position, List<String>> coOwners = new LinkedHashMap<>();
    private final List<PlanReading.Confirm> confirms = new ArrayList<>();
    private final List<Position> conflicts = new ArrayList<>();
    private final Map<Position, List<String>> contenders = new LinkedHashMap<>();
    private final Set<String> referencedElements = new LinkedHashSet<>();
    private @Nullable String firstOwnerProblem;

    Chunks(PlanReading.Declared declared, PlanScope scope) {
      this.declared = declared;
      this.scope = scope;
    }

    /// Checks every member against the schema before interpreting the chunk's coordinates or
    /// comparing the positions. The next chunk is read only after these checks pass.
    void read(String path, Matcher name, JsonValue value) {
      var positions = new ArrayList<Position>();
      for (Tree node : Tree.of(value, PlanReading.Stage.SCHEMA.cause(), path).array(1)) {
        CellEntry entry = readCell(node, scope);
        add(entry);
        positions.add(entry.at());
      }
      inOrderInChunk(path, name, positions);
    }

    /// Accumulates schema-checked entries without stopping at unresolved ownership.
    private void add(CellEntry entry) {
      switch (entry) {
        case CellEntry.Written(var write, var owner) -> {
          owner.ifPresent(cellOwner -> recordOwner(write.at(), cellOwner));
          writes.put(write.at(), write);
        }
        case CellEntry.Confirmed(var at, var from, var owner) -> {
          recordOwner(at, owner);
          confirms.add(new PlanReading.Confirm(at, from, owner.element()));
        }
        case CellEntry.Conflict(var at, var contenders) -> {
          conflicts.add(at);
          if (scope.shared()) this.contenders.put(at, contenders);
          referencedElements.addAll(contenders);
        }
      }
    }

    /// Resolves the primary owner while retaining the first problem in file and cell order.
    /// Co-owners are recorded even when their primary owner cannot be resolved.
    private void recordOwner(Position at, CellOwner owner) {
      PlanCell.Role role = declared.roles().get(owner.roleName());
      boolean knownElement = scope.shared() || declared.elements().contains(owner.element());
      if (knownElement && role != null) {
        owners.put(at, new PlanCell.Owner(owner.element(), role));
      } else if (firstOwnerProblem == null) {
        firstOwnerProblem =
            knownElement
                ? "a cell is owned under " + owner.roleName() + ", no listed role"
                : "a cell is owned by " + owner.element() + ", no element";
      }

      if (!owner.coOwners().isEmpty()) {
        coOwners.put(at, owner.coOwners());
        referencedElements.addAll(owner.coOwners());
      }
    }

    /// The manifest names all referenced elements and exactly the roles used by owners.
    void checkOwnership() {
      if (scope.shared()) {
        if (firstOwnerProblem != null) throw refusal(PlanReading.Stage.CELLS, firstOwnerProblem);
        return;
      }
      for (String element : referencedElements) {
        if (!declared.elements().contains(element)) {
          throw refusal(PlanReading.Stage.CELLS, "a cell names " + element + ", no element");
        }
      }
      if (firstOwnerProblem != null) {
        throw refusal(PlanReading.Stage.CELLS, firstOwnerProblem);
      }

      var roles = new LinkedHashSet<String>();
      for (PlanCell.Owner owner : owners.values()) {
        roles.add(owner.role().name());
      }
      if (!roles.equals(declared.roles().keySet())) {
        throw refusal(PlanReading.Stage.CELLS, "the manifest lists a role no owner names");
      }
    }

    /// Resolves write order after ownership has passed, preserving chunk order for other cells.
    PlanReading.Cells orderedCells(JsonValue order) {
      return new PlanReading.Cells(units(order, writes), confirms, conflicts, owners, coOwners);
    }
  }

  /// The kind a cell says it is, with the members the schema gives a cell of that kind.
  private enum CellKind {
    WRITE,
    CLEAR,
    CONFIRM,
    CONFLICT;

    /// Reads kind first because it determines which members may be present.
    static CellKind of(Tree kind) {
      return switch (kind.string()) {
        case "write" -> WRITE;
        case "clear" -> CLEAR;
        case "confirm" -> CONFIRM;
        case "conflict" -> CONFLICT;
        default -> throw kind.mismatch("must be write, clear, confirm or conflict");
      };
    }

    /// Applies the kind's member set before looking at any member value besides kind.
    void checkMembers(Tree cell) {
      switch (this) {
        case WRITE -> cell.object(List.of("at", "from", "kind", "owner", "to"), List.of(CO_OWNERS));
        case CLEAR, CONFIRM -> cell.object(List.of("at", "from", "kind", "owner"), List.of());
        case CONFLICT -> cell.object(List.of("at", "elements", "kind"), List.of());
      }
    }
  }

  /// A cell whose members match its schema, before checking its chunk or the manifest.
  private sealed interface CellEntry {
    /// The position used for chunk membership and ordering across cell kinds.
    Position at();

    /// Write and clear share the same transaction shape once content is read.
    record Written(Cell cell, Optional<CellOwner> owner) implements CellEntry {
      @Override
      public Position at() {
        return cell.at();
      }
    }

    /// A cell whose content the named owner adopts in place.
    record Confirmed(Position at, Content from, CellOwner owner) implements CellEntry {}

    /// A cell whose contenders prevent it from appearing in a write unit.
    record Conflict(Position at, List<String> contenders) implements CellEntry {}
  }

  /// An owner and its co-owners as named in the cell file, still to be checked against the
  /// manifest.
  private record CellOwner(String element, String roleName, List<String> coOwners) {}

  /// Reads kind and member set before position, then owner and content or conflict contenders.
  private static CellEntry readCell(Tree node, PlanScope scope) {
    CellKind kind = CellKind.of(node.member("kind"));
    kind.checkMembers(node);
    Position at = node.member("at").position();
    return switch (kind) {
      case WRITE -> readWrite(node, at, scope);
      case CLEAR -> readClear(node, at, scope);
      case CONFIRM -> readConfirm(node, at, scope);
      case CONFLICT -> new CellEntry.Conflict(at, names(node.member("elements"), 2, scope));
    };
  }

  /// Air is represented by a clear so a write must state a different destination content.
  private static CellEntry.Written readWrite(Tree node, Position at, PlanScope scope) {
    Optional<CellOwner> owner = readOwner(node, scope);
    Content from = Contents.read(node.member("from"));
    Tree to = node.member("to");
    Content written = Contents.read(to);
    if (written.equals(WriteCell.AIR)) {
      throw to.mismatch("must not be air, which a clear cell writes");
    }
    return new CellEntry.Written(new Cell(at, from, written), owner);
  }

  /// A clear's kind supplies the air destination that the transaction needs.
  private static CellEntry.Written readClear(Tree node, Position at, PlanScope scope) {
    Optional<CellOwner> owner = readOwner(node, scope);
    Content from = Contents.read(node.member("from"));
    return new CellEntry.Written(new Cell(at, from, WriteCell.AIR), owner);
  }

  /// Confirmation adopts in place and therefore requires an owner.
  private static CellEntry.Confirmed readConfirm(Tree node, Position at, PlanScope scope) {
    CellOwner owner =
        readOwner(node, scope).orElseThrow(() -> node.member("owner").mismatch("must be an owner"));
    Content from = Contents.read(node.member("from"));
    return new CellEntry.Confirmed(at, from, owner);
  }

  /// Presence of co-owners depends on the primary owner. Their array is checked before the primary
  /// owner's members so the first schema refusal is deterministic.
  private static Optional<CellOwner> readOwner(Tree node, PlanScope scope) {
    Tree owner = node.member("owner");
    if (owner.value() == JsonNull.NULL) {
      node.optional(CO_OWNERS)
          .ifPresent(coOwners -> {
            throw coOwners.mismatch("must be absent from a cell with no owner");
          });
      return Optional.empty();
    }

    List<String> coOwners =
        node.optional(CO_OWNERS).map(listed -> names(listed, 1, scope)).orElse(List.of());
    owner.object(List.of("element", "role"), List.of());
    String element = scope.contender(owner.member("element"));
    String roleName = owner.member("role").resourceId();
    return Optional.of(new CellOwner(element, roleName, coOwners));
  }

  /// An array of distinct element names, retained in wire order for ownership checks.
  private static List<String> names(Tree node, int minimum, PlanScope scope) {
    var names = new ArrayList<String>();
    for (Tree name : node.array(minimum)) {
      String read = scope.contender(name);
      if (names.contains(read)) {
        throw name.mismatch("must not repeat a name");
      }
      names.add(read);
    }
    return names;
  }

  /// Strict order forbids duplicate positions across all cell kinds in a chunk.
  private static void inOrderInChunk(String file, Matcher name, List<Position> positions) {
    long cx;
    long cz;
    try {
      cx = Long.parseLong(name.group(1));
      cz = Long.parseLong(name.group(2));
    } catch (NumberFormatException _) {
      throw refusal(PlanReading.Stage.FILES, file + " names a chunk beyond the integers");
    }

    for (int i = 0; i < positions.size(); i++) {
      Position at = positions.get(i);
      if (Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE) != cx
          || Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE) != cz) {
        throw refusal(PlanReading.Stage.CELLS, file + " holds a cell outside its chunk");
      }
      if (i > 0 && BOTTOM_UP.compare(positions.get(i - 1), at) >= 0) {
        throw refusal(PlanReading.Stage.CELLS, file + " is not in ascending order");
      }
    }
  }

  /// A unit may name only writes or clears, and the set of positions must cover all of them.
  private static List<List<Cell>> units(JsonValue order, Map<Position, Cell> writes) {
    var units = new ArrayList<List<Cell>>();
    var seen = new LinkedHashSet<Position>();
    Tree root =
        Tree.of(order, PlanReading.Stage.SCHEMA.cause(), PlanPaths.ORDER)
            .object(List.of("units"), List.of());

    for (Tree unit : root.member("units").array()) {
      List<Tree> members = unit.array(1);
      if (members.size() > MAX_UNIT_CELLS) {
        throw unit.mismatch("must hold at most 4096 cells");
      }

      var cellsOfUnit = new ArrayList<Cell>();
      for (Tree member : members) {
        cellsOfUnit.add(unitCell(member, writes, seen));
      }
      units.add(cellsOfUnit);
    }

    if (seen.size() != writes.size()) {
      throw refusal(PlanReading.Stage.CELLS, PlanPaths.ORDER + " does not hold every cell");
    }
    return units;
  }

  /// Resolves a position against the writes and guards uniqueness across unit boundaries.
  private static Cell unitCell(Tree node, Map<Position, Cell> writes, Set<Position> seen) {
    Position at = node.position();
    Cell cell = writes.get(at);
    if (cell == null) {
      throw refusal(
          PlanReading.Stage.CELLS, PlanPaths.ORDER + " holds a position that is no write cell");
    }
    if (!seen.add(at)) {
      throw refusal(PlanReading.Stage.CELLS, PlanPaths.ORDER + " holds a position twice");
    }
    return cell;
  }

  /// Validates every count's schema before checking whether any count fits the remaining units.
  /// Stage packing and request byte limits are writer responsibilities.
  private static Staging readStaging(JsonValue value, List<List<Cell>> units) {
    Tree root =
        Tree.of(value, PlanReading.Stage.SCHEMA.cause(), Staging.FILE)
            .object(List.of(MAX_CELLS, STAGES), List.of());
    int maxCells =
        (int) root.member(MAX_CELLS).integerBetween(Staging.MIN_CELLS, Staging.MAX_CELLS);
    var counts = new ArrayList<Long>();
    for (Tree stage : root.member(STAGES).array()) {
      counts.add(stage.integerBetween(1, Long.MAX_VALUE));
    }

    return new Staging(maxCells, fitStages(units, counts, maxCells));
  }

  /// Compares each count with the remaining units before narrowing it, and sums cells as longs so
  /// an oversize stage cannot wrap past the limit.
  private static List<Integer> fitStages(List<List<Cell>> units, List<Long> counts, int maxCells) {
    var stages = new ArrayList<Integer>();
    int next = 0;
    for (long count : counts) {
      if (count > units.size() - next) {
        throw refusal(PlanReading.Stage.CELLS, Staging.FILE + " does not add up to the units");
      }

      int end = next + (int) count;
      long cells = 0;
      for (List<Cell> unit : units.subList(next, end)) {
        cells += unit.size();
      }
      if (cells > maxCells) {
        throw refusal(
            PlanReading.Stage.CELLS, Staging.FILE + " has a stage of more than max_cells cells");
      }

      next = end;
      stages.add((int) count);
    }
    if (next != units.size()) {
      throw refusal(PlanReading.Stage.CELLS, Staging.FILE + " does not add up to the units");
    }
    return stages;
  }

  private static Abort refusal(PlanReading.Stage stage, String reason) {
    return new Abort(new Refusal(stage.cause(), reason));
  }
}
