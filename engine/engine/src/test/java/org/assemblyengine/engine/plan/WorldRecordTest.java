package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.SolveInputs;
import org.assemblyengine.engine.solve.SolveInputs.Query;
import org.assemblyengine.engine.solve.SolveInputs.Read;
import org.assemblyengine.engine.solve.WorldReads;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.junit.jupiter.api.Test;

/// Checks that a record gives back the questions that went into it, and which of them a compile
/// asks its world.
class WorldRecordTest {
  private static final long SEED = 365L;
  private static final int SETS = 300;
  private static final List<Integer> COLUMNS = List.of(Integer.MIN_VALUE, -1, 0, 1, 17);
  private static final List<Integer> HEIGHTS =
      List.of(Integer.MIN_VALUE, -64, -16, 0, 16, 320, Integer.MAX_VALUE - 39);

  /// Answers from a table of the values a record holds, and keeps every question it was asked.
  private static final class Told implements CapturedWorld {
    private final SnapshotTiles snapshot = PlanData.airChunk();
    private final Map<Query, JsonValue> answers;
    private final List<Query> asked = new ArrayList<>();

    private Told(Map<Query, JsonValue> answers) {
      this.answers = answers;
    }

    @Override
    public String block(int x, int y, int z) {
      throw new AssertionError("block identity is not a separate observed projection");
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
      var answer = ask(new Query(x, y, z, Read.STATE));
      return answer == JsonNull.NULL ? Optional.empty() : Optional.of(decoded(answer));
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      var answer = ask(new Query(x, y, z, Read.ENTITY));
      return answer == JsonNull.NULL ? Optional.empty() : Optional.of(answer == JsonBoolean.TRUE);
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      var answer = ask(new Query(x, y, z, Read.BIOME));
      return answer == JsonNull.NULL
          ? Optional.empty()
          : Optional.of(((JsonString) answer).value());
    }

    private JsonValue ask(Query query) {
      asked.add(query);
      var answer = answers.get(query);
      if (answer == null) throw new AssertionError("the solver never asked " + query);
      return answer;
    }

    private static State decoded(JsonValue answer) {
      var pair = ((JsonArray) answer).elements();
      var properties = new LinkedHashMap<String, String>();
      ((JsonObject) pair.getLast())
          .members()
          .forEach((key, value) -> properties.put(key, ((JsonString) value).value()));
      return new State(((JsonString) pair.getFirst()).value(), properties);
    }
  }

  @Test
  void randomReadsComeBackAsTheSameQuestions() {
    var random = new Random(SEED);
    for (int set = 0; set < SETS; set++) {
      var answers = reads(random);
      byte[] frame = frame(record(answers).encode());

      var world = new Told(answers);
      var read = SolvedData.read(frame, world).orElseThrow();
      assertTrue(read.worldMatches(), "set " + set);
      assertEquals(answers.size(), world.asked.size(), "set " + set);
      assertEquals(
          answers.keySet().stream().sorted().toList(),
          world.asked.stream().sorted().toList(),
          "set " + set);
    }
  }

  @Test
  void oneChangedAnswerIsStale() {
    var random = new Random(SEED);
    for (int set = 0; set < SETS; set++) {
      var answers = reads(random);
      byte[] frame = frame(record(answers).encode());

      var queries = new ArrayList<>(answers.keySet());
      var changed = queries.get(random.nextInt(queries.size()));
      var after = new LinkedHashMap<>(answers);
      after.put(changed, other(changed.read(), answers.get(changed)));

      var read = SolvedData.read(frame, new Told(after)).orElseThrow();
      assertFalse(read.worldMatches(), "set " + set + " " + changed);
    }
  }

  @Test
  void aReviewChecksEachSavedColumnOnceAndRechecksItOnAChangedSnapshot() {
    var frame = context(stone("[[0,0,0,2,0]]"));
    var first = new Query(0, 0, 0, Read.STATE);
    var second = new Query(0, 1, 0, Read.STATE);
    var state = block("minecraft:stone");
    var original = new Told(Map.of(first, state, second, state));
    var changed = new Told(Map.of(first, state, second, block("minecraft:air")));
    var snapshot = PlanData.snapshot(0, 0, 1, 1, List.of(PlanData.unsafe(0, 0)));
    var other = PlanData.airChunk();
    Engine.sharingPhysicalReplay(() -> {
      assertTrue(SolvedData.readOriginal(frame).isPresent());
      assertTrue(SolvedData.readPlanning(frame, original, snapshot).orElseThrow().worldMatches());
      assertTrue(
          SolvedData.readPlanning(frame.clone(), original, snapshot).orElseThrow().worldMatches());
      assertEquals(List.of(first, second), original.asked);
      assertFalse(SolvedData.readPlanning(frame, changed, other).orElseThrow().worldMatches());
      assertFalse(SolvedData.readPlanning(frame, changed, other).orElseThrow().worldMatches());
      assertEquals(List.of(first, second), changed.asked);
      assertTrue(SolvedData.readOriginal(frame).orElseThrow().worldMatches());
      assertTrue(SolvedData.readPlanning(frame, changed, null).isPresent());
      assertEquals(4, changed.asked.size());
      return null;
    });
    assertTrue(SolvedData.readPlanning(frame, original, snapshot).orElseThrow().worldMatches());
    assertEquals(4, original.asked.size());
  }

  @Test
  void proposalChecksReuseOnlyIdenticalBytesWithinOneRun()
      throws InterruptedException, ExecutionException {
    var original = context(stone("[[0,0,0,1,0]]"));
    var replacement = context(stone("[[1,0,0,1,0]]"));
    assertEquals(original.length, replacement.length);
    var first = new Query(0, 0, 0, Read.STATE);
    var second = new Query(1, 0, 0, Read.STATE);
    var world = new Told(Map.of(first, block("minecraft:stone"), second, block("minecraft:air")));
    var review = new SolvedData.Review();
    var file = original.clone();
    assertTrue(checkProposal(review, file, world));
    assertTrue(checkProposal(review, file.clone(), world));
    assertEquals(List.of(first), world.asked);

    System.arraycopy(replacement, 0, file, 0, file.length);
    assertFalse(checkProposal(review, file, world));
    assertTrue(checkProposal(review, original, world));
    assertEquals(List.of(first, second), world.asked);

    assertTrue(checkProposal(new SolvedData.Review(), original, world));
    assertEquals(List.of(first, second, first), world.asked);
  }

  /// Each prefix runs on a fresh compile thread, as in a stale solve.
  private static boolean checkProposal(SolvedData.Review review, byte[] bytes, Told world)
      throws InterruptedException, ExecutionException {
    var task =
        new FutureTask<Boolean>(() ->
            review.during(() ->
                SolvedData.readPlanning(bytes, world, world.snapshot)
                    .orElseThrow()
                    .worldMatches()));
    Thread.ofPlatform().start(task);
    return task.get();
  }

  @Test
  void asksNothingAfterTheFirstDifference() {
    byte[] frame = context(stone("[[0,0,0,5,0],[1,0,0,5,0]]"));
    var answers = new LinkedHashMap<Query, JsonValue>();
    answers.put(new Query(0, 0, 0, Read.STATE), block("minecraft:stone"));
    answers.put(new Query(0, 1, 0, Read.STATE), block("minecraft:stone"));
    answers.put(new Query(0, 2, 0, Read.STATE), block("minecraft:air"));
    var world = new Told(answers);

    assertFalse(SolvedData.read(frame, world).orElseThrow().worldMatches());
    assertEquals(3, world.asked.size());
  }

  @Test
  void asksNothingOfARecordThatIsInvalidFurtherOn() {
    for (String runs :
        List.of(
            "[[0,0,0,5,0],[1,0,0,0,0]]",
            "[[0,0,0,5,0],[0,0,0,1,0]]",
            "[[0,0,0,5,0],[1,0,0,67108860,0]]")) {
      var world = new Told(Map.of());
      assertTrue(SolvedData.read(context(stone(runs)), world).isEmpty(), runs);
      assertEquals(List.of(), world.asked, runs);
    }
  }

  /// Checked without a world, since a world would be asked about every one of the cells.
  @Test
  void acceptsARecordOfTheMostCells() {
    for (String runs : List.of("[[0,0,0,67108864,0]]", "[[0,0,0,67108863,0],[1,0,0,1,0]]")) {
      assertTrue(SolvedData.read(context(stone(runs))).isPresent(), runs);
    }
  }

  private static JsonValue block(String block) {
    return SolveInputs.state(new CapturedWorld.State(block, Map.of()));
  }

  private static String stone(String runs) {
    return "{\"cells\":[{\"state\":[\"minecraft:stone\",{}]}],\"runs\":" + runs + "}";
  }

  private static byte[] context(String world) {
    String context =
        "{\"areas\":null,\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\","
            + "\"world\":"
            + world
            + "}";
    return SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }

  private static byte[] frame(JsonObject world) {
    return context(new String(CanonicalJson.write(world), StandardCharsets.UTF_8));
  }

  /// Columns that share cells and runs, around the steps and edges where a run could break.
  private static Map<Query, JsonValue> reads(Random random) {
    var answers = new LinkedHashMap<Query, JsonValue>();
    // A cell is drawn once, so that what it is told of its entity and its state agree.
    var drawn = new LinkedHashSet<List<Integer>>();
    int columns = 1 + random.nextInt(4);
    for (int column = 0; column < columns; column++) {
      int x = COLUMNS.get(random.nextInt(COLUMNS.size()));
      int z = COLUMNS.get(random.nextInt(COLUMNS.size()));
      int base = HEIGHTS.get(random.nextInt(HEIGHTS.size()));
      int cells = 1 + random.nextInt(60);
      for (int cell = 0; cell < cells; cell++) {
        int y = base + random.nextInt(40);
        // One kind of cell is common, as ground and air are in a world.
        boolean common = random.nextInt(4) > 0;
        boolean known = common || random.nextBoolean();
        if (!drawn.add(List.of(x, y, z))) continue;
        for (Read read : Read.values()) {
          if (common ? read != Read.STATE : random.nextInt(3) > 0) continue;
          answers.put(new Query(x, y, z, read), answer(random, read, common, known));
        }
      }
    }
    if (answers.isEmpty()) answers.put(new Query(0, 0, 0, Read.STATE), JsonNull.NULL);
    return shuffled(random, answers);
  }

  private static JsonValue answer(Random random, Read read, boolean common, boolean known) {
    if (!known && read != Read.BIOME) return JsonNull.NULL;
    int choice = common ? 0 : random.nextInt(3);
    return switch (read) {
      case BIOME -> choice == 2 ? JsonNull.NULL : new JsonString("minecraft:biome_" + choice);
      case ENTITY -> choice == 1 ? JsonBoolean.TRUE : JsonBoolean.FALSE;
      case STATE ->
          SolveInputs.state(
              new CapturedWorld.State(
                  "minecraft:block_" + choice,
                  choice == 2 ? Map.of("facing", "east", "lit", "true") : Map.of()));
    };
  }

  /// A solver asks in any order.
  private static Map<Query, JsonValue> shuffled(Random random, Map<Query, JsonValue> answers) {
    var queries = new ArrayList<>(answers.keySet());
    var shuffled = new LinkedHashMap<Query, JsonValue>();
    while (!queries.isEmpty()) {
      var query = queries.remove(random.nextInt(queries.size()));
      shuffled.put(query, answers.get(query));
    }
    return shuffled;
  }

  /// An answer to the same question that differs from the one given.
  private static JsonValue other(Read read, JsonValue answer) {
    if (answer != JsonNull.NULL) return JsonNull.NULL;
    return switch (read) {
      case BIOME -> new JsonString("minecraft:biome_0");
      case ENTITY -> JsonBoolean.FALSE;
      case STATE -> block("minecraft:block_0");
    };
  }

  private static WorldReads record(Map<Query, JsonValue> answers) {
    var record = new WorldReads();
    answers.forEach((query, answer) -> record.record(query, () -> answer));
    return record;
  }
}
