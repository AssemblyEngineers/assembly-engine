package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.ownership.OriginalHistory;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the contract's histories against real plan files, receipts and index merges.
class OriginalHistoryTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Position AT = new Position(0, 64, 0);
  private static final Position OTHER = new Position(32, 64, 0);
  private static final Position NEIGHBOR = new Position(160, 90, 0);
  private static final String DIMENSION = OriginalSite.DIMENSION;
  private static final long TICK = 100;
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String ZERO =
      "sha256:9fed2b589a063dbc76b280b6918a5b8fdbace8ffbb41331e35046f3bf1fe3fc7";
  @TempDir Path root;

  @Test
  void fingerprintsBindCompleteObjectsAndSurviveCleanUndo() throws IOException {
    var empty = history(root, AT, new JsonString("stone"), TICK);
    assertEquals(ZERO, empty.prefix().orElseThrow().fingerprint().text());
    var receipt =
        FIXTURES.resolve("receipt/applied-adopted/receipts").resolve(FIRST).resolve("receipt.json");
    var acceptance = FIXTURES.resolve("index/drift-accepted/index/accepted/a-000000000001.json");
    var first = ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(receipt))).value();
    var accepted =
        ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(acceptance))).value();
    assertEquals(
        "sha256:f9e903cf7e2e7b892961a2321bcda14c19590e2c5b43ef19ab764a9633eb0ae9",
        fingerprint(first, List.of()));
    assertEquals(
        "sha256:dd6d032b9d199d4c533e56a225fef4a95bc91fef34a269d97e4ab071d680d838",
        fingerprint(first, List.of(accepted)));
    var site = new OriginalSite(root);
    apply(site, unowned(AT, PlanData.STONE, PlanData.AIR), DIMENSION, Map.of());
    var before = history(root, AT, new JsonString("air"), TICK);
    var prefix = before.prefix().orElseThrow();
    site.undo(1, List.of());
    var restored = history(root, AT, new JsonString("stone"), TICK);
    assertTrue(restored.contains(prefix));
    assertEquals(2, restored.prefix().orElseThrow().receipts());
  }

  private static String fingerprint(JsonValue receipt, List<JsonValue> acceptances) {
    return Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonString(DIMENSION),
                    new JsonArray(List.of(receipt)),
                    new JsonArray(acceptances))))
        .text();
  }

  @Test
  void acceptanceAfterRestoredFailureExtendsTheSavedPrefix() throws IOException {
    var site = new OriginalSite(root);
    append(
        site,
        AT,
        array(
            parse(
                """
                [["stone","dirt","grade"],["failed","restored"]]
                """)));
    var saved = savedOriginals();
    site.accept(AT, PlanData.DIRT, state("grass_block"));
    assertTrue(saved.matches(history(root, AT, new JsonString("grass_block"), TICK)));
  }

  @Test
  void undoOfScopedReleaseDoesNotRestoreAnAcceptedBase() throws IOException {
    var site = new OriginalSite(root);
    append(
        site,
        AT,
        array(
            parse(
                """
                [["stone","dirt","grade"],["dirt","grass_block","road","scoped"],["release","road"]]
                """)));
    var saved = savedOriginals();
    site.accept(AT, PlanData.DIRT, state("grass_block"));
    site.undo(3, List.of());
    assertTrue(saved.matches(history(root, AT, new JsonString("grass_block"), TICK)));
  }

  @Test
  void scopedWriteWithCoOwnerReleaseCarriesTheBaseContent() throws IOException {
    var site = new OriginalSite(root);
    append(
        site,
        AT,
        array(
            parse(
                """
                [["stone","dirt","grade","co-owner road"]]
                """)));
    var saved = savedOriginals();
    var scoped =
        write(
            AT,
            array(
                parse(
                    """
                    ["dirt","grass_block","surface","scoped"]
                    """)));
    var plan = site.plan(DIMENSION, List.of(scoped), List.of(), List.of("road"), 0);
    site.apply(plan.request(java.util.OptionalInt.empty()).orElseThrow(), Map.of(), 1);
    append(
        site,
        AT,
        array(
            parse(
                """
                [["release","surface"]]
                """)));
    site.accept(AT, PlanData.DIRT, state("grass_block"));
    assertTrue(saved.matches(history(root, AT, new JsonString("grass_block"), TICK)));
  }

  private OriginalBlocks.Saved savedOriginals() {
    var originals = new OriginalBlocks(history(root, AT, new JsonString("dirt"), TICK));
    assertEquals(
        Map.of(
            AT,
            new BlockState("minecraft:stone", Map.of()),
            NEIGHBOR,
            new BlockState("minecraft:stone", Map.of())),
        originals.observe(List.of(AT, NEIGHBOR)));
    return OriginalBlocks.read(originals.observation());
  }

  @Test
  void invalidOriginalMembersRefuseTheWholeEnvelope() {
    var prefix = "[0,0,\"" + ZERO + "\"]";
    var row = "[[0,64,0],false]";
    assertTrue(envelope(prefix, row));
    for (String bad :
        List.of(
            "",
            row + "," + row,
            "[[1,64,0],false]," + row,
            "[[2147483648,64,0],false]",
            "[[0,64,0],true]",
            "[[0,64,0],null]",
            "[[0,64,0],null,[\"stone\",{}]]",
            "[[0,64,0],null,[\"minecraft:stone\",{\"x\":1}]]",
            "[[0,64,0],\"" + FIRST + "\",[\"minecraft:stone\",{}]]")) {
      assertFalse(envelope(prefix, bad), bad);
    }
    assertFalse(envelope("null", "[[0,64,0],null,[\"minecraft:stone\",{}]]"));
    assertFalse(envelope("[0,-1,\"" + ZERO + "\"]", row));
    assertFalse(envelope("[0,0,\"sha256:bad\"]", row));
  }

  private static boolean envelope(String prefix, String rows) {
    var context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"solved\","
            + "\"originalBlocks\":{\"dimension\":\"minecraft:overworld\",\"prefix\":"
            + prefix
            + ",\"rows\":["
            + rows
            + "]}}";
    return SolvedData.read(
            SolvedData.write(
                context.getBytes(java.nio.charset.StandardCharsets.UTF_8), new byte[0]))
        .isPresent();
  }

  @Test
  void coverageFaultsWithholdOnlyTheProvedScope() throws IOException {
    var built = new OriginalSite(root);
    apply(built, unowned(AT, PlanData.STONE, PlanData.AIR), DIMENSION, Map.of());
    var saved = new OriginalBlocks(history(root, AT, new JsonString("air"), TICK));
    saved.observe(List.of(AT));
    var read = OriginalBlocks.read(saved.observation());
    var plans = root.resolve(PlanPaths.PLANS);
    Files.move(plans, root.resolve("away"));
    var missing = history(root, AT, new JsonString("air"), TICK);
    assertEquals(OriginalBlocks.Unknown.INSTANCE, missing.answer(AT));
    assertTrue(missing.answer(NEIGHBOR) instanceof OriginalBlocks.Origin);
    assertFalse(read.matches(missing));
    var unknown = new OriginalBlocks(missing);
    unknown.observe(List.of(AT));
    assertTrue(OriginalBlocks.read(unknown.observation()).matches(missing));
    Files.move(root.resolve("away"), plans);
    assertFalse(
        OriginalBlocks.read(unknown.observation())
            .matches(history(root, AT, new JsonString("air"), TICK)));
    assertTrue(history(root, AT, new JsonString("air"), 1).prefix().isEmpty());
    var request = root.resolve("receipts").resolve(FIRST).resolve("request.json");
    Files.writeString(request, "{}");
    var broken = history(root, AT, new JsonString("air"), TICK);
    assertTrue(broken.prefix().isEmpty());
    assertEquals(OriginalBlocks.Unknown.INSTANCE, broken.answer(NEIGHBOR));
    assertFalse(read.matches(broken));
  }

  @Test
  void unfinishedAndInterruptedMergesRefuseCoverage() throws IOException {
    var built = new OriginalSite(root);
    apply(built, unowned(AT, PlanData.STONE, PlanData.AIR), DIMENSION, Map.of());
    var pending = root.resolve(IndexReader.PENDING);
    Files.writeString(pending, "{}");
    assertTrue(history(root, AT, new JsonString("air"), TICK).prefix().isEmpty());
    Files.delete(pending);
    built.undo(1, List.of());
    var second = root.resolve("receipts").resolve(SECOND).resolve("receipt.json");
    Files.delete(second);
    assertTrue(history(root, AT, new JsonString("stone"), TICK).prefix().isEmpty());
  }

  @Test
  void historiesAndReplayMatchTheIndependentFixture() throws IOException {
    var path = FIXTURES.resolve("solver-builders/original-histories.jsonl");
    for (String line : Files.readAllLines(path)) {
      var fixture = ((JsonObject) parse(line)).members();
      var id = text(fixture.get("id"));
      if (fixture.containsKey("fault") || fixture.containsKey("laterFault")) {
        faults(fixture, id);
        continue;
      }
      var site = Files.createDirectory(root.resolve(id));
      var at = fixture.containsKey("at") ? position(fixture.get("at")) : AT;
      var built = new OriginalSite(site);
      append(built, at, array(fixture.get("history")));
      check(site, at, fixture, built);
    }
  }

  /// Each corruption gets a separate copy of the indicated history, with the saved context taken
  /// before any later fault. Some damages leave an unrelated chunk answerable.
  private void faults(Map<String, JsonValue> fixture, String id) throws IOException {
    var cases = fixture.getOrDefault("laterFault", fixture.get("fault"));
    for (var raw : array(cases)) {
      var fault = text(raw);
      var site = Files.createDirectory(root.resolve(id + "-" + fault));
      var built = new OriginalSite(site);
      append(built, AT, array(fixture.get("history")));
      if (fixture.containsKey("fault") && fixture.containsKey("laterFault")) {
        damage(site, text(array(fixture.get("fault")).getFirst()));
      }
      var before = new OriginalBlocks(history(site, AT, fixture.get("world"), TICK));
      before.observe(List.of(AT));
      var saved = OriginalBlocks.read(before.observation());
      var now = damage(site, fault);
      if (fixture.containsKey("laterFault")) {
        assertEquals(text(fixture.get("replay")).equals("fresh"), saved.matches(now), fault);
      } else {
        assertEquals(OriginalBlocks.Unknown.INSTANCE, now.answer(AT), fault);
        if (fixture.containsKey("replay")) {
          var unknown = new OriginalBlocks(now);
          unknown.observe(List.of(AT));
          Files.move(site.resolve("away"), site.resolve(PlanPaths.PLANS));
          assertFalse(
              OriginalBlocks.read(unknown.observation())
                  .matches(history(site, AT, fixture.get("now"), TICK)),
              fault);
        }
      }
      if (fault.contains("missing") && fault.contains("plan"))
        assertTrue(now.answer(NEIGHBOR) instanceof OriginalBlocks.Origin, fault);
    }
  }

  /// Damage only the named evidence. Receipt substitutions retain canonical JSON so their saved
  /// prefixes must detect even a change that preserves the write itself.
  private static OriginalBlocks.History damage(Path root, String fault) throws IOException {
    var receipt = root.resolve("receipts").resolve(FIRST).resolve("receipt.json");
    var rollback = root.resolve("receipts").resolve(SECOND).resolve("receipt.json");
    var index = root.resolve("index/manifest.json");
    var snapshot = new JsonString("air");
    switch (fault) {
      case "missing receipt" -> Files.delete(receipt);
      case "sequence gap" ->
          Files.move(receipt.getParent(), receipt.getParent().resolveSibling(SECOND));
      case "bad request fingerprint", "unreadable first request" ->
          Files.writeString(receipt.resolveSibling("request.json"), "{}");
      case "wrong plan" -> change(receipt, "plan_id", new JsonString("p-0000000000000000"));
      case "wrong stage" -> change(receipt, "stage", new JsonInteger(1));
      case "missing plan", "missing first plan", "missing adoption plan" -> {
        var plans = root.resolve(PlanPaths.PLANS);
        if (Files.exists(plans)) Files.move(plans, root.resolve("away"));
      }
      case "unreadable plan" -> {
        try (var plans = Files.list(root.resolve(PlanPaths.PLANS))) {
          Files.writeString(plans.findFirst().orElseThrow().resolve("manifest.json"), "{}");
        }
      }
      case "removed index" -> Files.delete(index);
      case "damaged index", "unaccounted index span" -> Files.writeString(index, "{}");
      case "unmerged apply" -> change(receipt, "index", JsonNull.NULL);
      case "prepared receipt" -> change(receipt, "state", new JsonString("prepared"));
      case "pending index", "pending merge" ->
          Files.writeString(root.resolve(IndexReader.PENDING), "{}");
      case "wrong site", "missing store" -> root = root.resolve("absent");
      case "wrong snapshot dimension", "changed dimension" -> {
        return OriginalHistory.withoutSnapshot(root, DIMENSION);
      }
      case "snapshot at finish tick" -> {
        return history(root, AT, snapshot, 1);
      }
      case "snapshot before finish tick" -> {
        return history(root, AT, snapshot, 0);
      }
      case "wrong confirmation coverage" ->
          change(rollback, "confirm_chunks", new JsonArray(List.of()));
      case "wrong rollback target" -> change(rollback, "rolls_back", new JsonString(SECOND));
      case "wrong reversal units" ->
          Files.writeString(rollback.resolveSibling("request.json"), "{}");
      case "unmerged rollback" -> change(rollback, "index", JsonNull.NULL);
      case "snapshot at rollback finish tick" -> {
        return history(root, AT, snapshot, 2);
      }
      case "interrupted reversal" -> change(receipt, "state", new JsonString("done"));
      case "shortened history" -> {
        Files.move(root.resolve("receipts"), root.resolve("old-receipts"));
        Files.move(root.resolve("index"), root.resolve("old-index"));
      }
      case "substituted receipt", "different receipt bytes at the same count" ->
          change(receipt, "server", new JsonString("another"));
      default -> throw new AssertionError(fault);
    }
    return history(root, AT, snapshot, TICK);
  }

  private static void change(Path file, String field, JsonValue value) throws IOException {
    var members = new LinkedHashMap<>(((JsonObject) parse(Files.readString(file))).members());
    if (value == JsonNull.NULL) members.remove(field);
    else members.put(field, value);
    Files.write(file, CanonicalJson.write(new JsonObject(members)));
  }

  /// Each answer is checked twice, with reversed order and duplicate cells. A saved row carries its
  /// own receipt identity, while a separately captured world read would still guard the standing
  /// cell.
  private static void check(
      Path site, Position at, Map<String, JsonValue> fixture, OriginalSite built)
      throws IOException {
    var id = text(fixture.get("id"));
    var history = history(site, at, fixture.get("world"), TICK);
    var queries = new OriginalBlocks(history);
    if (fixture.containsKey("positions")) {
      var second = position(array(fixture.get("positions")).getLast());
      assertEquals(Map.of(), queries.observe(List.of(at, second, at)), id);
      assertEquals(Map.of(), queries.observe(List.of(second, at)), id);
      assertEquals(List.of(unknown(at), unknown(second)), rows(queries), id);
      return;
    }
    var expected = fixture.get("answer");
    var result = queries.observe(List.of(NEIGHBOR, at, at));
    assertEquals(result, queries.observe(List.of(at, NEIGHBOR)), id);
    assertThrows(UnsupportedOperationException.class, result::clear);
    assertEquals(new BlockState("minecraft:stone", Map.of()), result.get(NEIGHBOR), id);
    var row = unknown(at);
    if (expected == JsonBoolean.FALSE) {
      assertFalse(result.containsKey(at), id);
    } else {
      var fields = array(expected);
      var state = state(text(fields.getLast()));
      assertEquals(new BlockState(state.block(), state.properties()), result.get(at), id);
      var receipt =
          fields.getFirst() == JsonNull.NULL
              ? JsonNull.NULL
              : new JsonString("r-" + "0".repeat(11) + ((JsonInteger) fields.getFirst()).value());
      row = new JsonArray(List.of(PositionJson.write(at), receipt, encoded(state)));
    }
    assertEquals(
        List.of(
            row,
            new JsonArray(
                List.of(PositionJson.write(NEIGHBOR), JsonNull.NULL, encoded(PlanData.STONE)))),
        rows(queries),
        id);
    var saved = OriginalBlocks.read(queries.observation());
    assertTrue(saved.matches(history), id);
    if (fixture.containsKey("first")) {
      var store =
          new ElementWrites(
              site,
              ElementWrites.Reads.of(site),
              DIMENSION,
              _ -> Optional.of(state(text(fixture.get("world")))),
              Set.of("grade", "road"),
              _ -> true);
      var first = store.firstBlocks(List.of(at)).orElseThrow();
      var answer = fixture.get("first");
      if (answer == JsonNull.NULL) assertTrue(first.isEmpty(), id);
      else assertEquals(state(text(answer)).block(), first.get(at).block(), id);
    }
    if (fixture.containsKey("later")) {
      append(built, at, array(fixture.get("later")));
      var now = history(site, at, fixture.get("now"), TICK);
      if (id.equals("accepted-drift-replay-after-undo")) {
        assertEquals(OriginalBlocks.Unknown.INSTANCE, now.answer(at), id);
        assertEquals(history.answer(NEIGHBOR), now.answer(NEIGHBOR), id);
        assertEquals(1, now.prefix().orElseThrow().acceptances(), id);
      }
      boolean current =
          saved.matches(now)
              && (!fixture.containsKey("read") || fixture.get("world").equals(fixture.get("now")));
      assertEquals(text(fixture.get("replay")).equals("fresh"), current, id);
    }
  }

  /// Build ordinary writes, index-only releases, adoptions and the two stages of the same plan.
  private static void append(OriginalSite site, Position at, List<JsonValue> events)
      throws IOException {
    for (var event : events) {
      var fields = array(event);
      switch (text(fields.getFirst())) {
        case "accept" -> site.accept(at, PlanData.DIRT, state(text(fields.getLast())));
        case "undo" -> {
          var left =
              fields.size() == 2
                  ? List.<RollbackOutcome.LeftCell>of()
                  : List.of(
                      new RollbackOutcome.LeftCell(
                          at.x(), at.y(), at.z(), RollbackOutcome.LeftCause.CHANGED));
          site.undo((int) ((JsonInteger) fields.get(1)).value(), left);
        }
        case "adopt" -> {
          var confirm =
              new ConfirmCell(
                  at,
                  state(text(fields.get(1))),
                  new PlanCell.Owner(text(fields.getLast()), PlanCell.Role.BASE));
          var plan =
              site.plan(
                  DIMENSION,
                  List.of(unowned(OTHER, PlanData.STONE, PlanData.AIR)),
                  List.of(confirm),
                  List.of(),
                  0);
          site.apply(plan.request(java.util.OptionalInt.empty()).orElseThrow(), Map.of(), 1);
        }
        case "release", "carry" -> {
          var releases = List.of(text(fields.get(1)));
          if (fields.size() == 2) {
            var plan = site.plan(DIMENSION, List.of(), List.of(), releases, 0);
            site.apply(plan.request(java.util.OptionalInt.empty()).orElseThrow(), Map.of(), 0);
          } else {
            var last = array(events.getLast());
            var plan =
                site.plan(
                    DIMENSION,
                    List.of(unowned(OTHER, PlanData.STONE, PlanData.AIR), write(at, last)),
                    List.of(),
                    releases,
                    1);
            site.apply(plan.stage(0), Map.of(), 1);
            site.apply(plan.stage(1), Map.of(), 1);
            return;
          }
        }
        case "neighbor" ->
            apply(
                site,
                unowned(new Position(1, 64, 0), PlanData.STONE, PlanData.AIR),
                DIMENSION,
                Map.of());
        case "failed" -> {
          var plan =
              site.plan(
                  DIMENSION,
                  List.of(unowned(at, PlanData.DIRT, PlanData.AIR)),
                  List.of(),
                  List.of(),
                  0);
          site.fail(
              plan.request(java.util.OptionalInt.empty()).orElseThrow(),
              text(fields.getLast()).equals("skipped")
                  ? List.of(Coordinates.toSync(at))
                  : List.of());
        }
        case "predicted-pair" -> predicted(site);
        default -> {
          var extra = fields.size() == 4 ? text(fields.getLast()) : "";
          apply(
              site,
              write(at, fields),
              extra.equals("nether") ? "minecraft:the_nether" : DIMENSION,
              masks(extra));
        }
      }
    }
  }

  /// Protocol 0.3.0 counts a predicted shape for writes but ignores it in the expectation.
  private static void predicted(OriginalSite site) throws IOException {
    var from = state("straight");
    var to = state("outer_left");
    var plan =
        site.plan(
            DIMENSION,
            List.of(unowned(AT, from, to), unowned(new Position(8, 64, 0), from, to)),
            List.of(),
            List.of(),
            0);
    var mask = new Mask(List.of(), List.of(), List.of(), List.of("shape"));
    site.apply(
        plan.request(java.util.OptionalInt.empty()).orElseThrow(), Map.of(from.block(), mask), 1);
  }

  /// Direct writes have no owner for clears. A scoped claim retains the earlier base share.
  private static WriteCell write(Position at, List<JsonValue> fields) {
    var from = state(text(fields.getFirst()));
    var to = state(text(fields.get(1)));
    if (fields.get(2) == JsonNull.NULL) return unowned(at, from, to);
    var extra = fields.size() == 4 ? text(fields.getLast()) : "";
    var role =
        extra.equals("scoped")
            ? new PlanCell.Role("test:surface", "surface", true)
            : PlanCell.Role.BASE;
    return new WriteCell(
        at,
        from,
        to,
        Optional.of(new PlanCell.Owner(text(fields.get(2)), role)),
        extra.equals("co-owner road") ? List.of("road") : List.of());
  }

  private static WriteCell unowned(Position at, Content from, Content to) {
    return new WriteCell(at, from, to, Optional.empty(), List.of());
  }

  private static void apply(
      OriginalSite site, WriteCell cell, String dimension, Map<String, Mask> masks)
      throws IOException {
    var plan = site.plan(dimension, List.of(cell), List.of(), List.of(), 0);
    site.apply(plan.request(java.util.OptionalInt.empty()).orElseThrow(), masks, 1);
  }

  /// A transition must be symmetric. The recorded input survives either accepted live state.
  private static Map<String, Mask> masks(String extra) {
    return switch (extra) {
      case "mask-axis" ->
          Map.of("minecraft:oak_log", new Mask(List.of("axis"), List.of(), List.of()));
      case "mask-transition" ->
          Map.of(
              "minecraft:dirt", new Mask(List.of(), List.of(), List.of("minecraft:grass_block")),
              "minecraft:grass_block", new Mask(List.of(), List.of(), List.of("minecraft:dirt")));
      default -> Map.of();
    };
  }

  /// Expand the fixture's abbreviated block names and exact properties.
  private static Content state(String name) {
    return switch (name) {
      case "chest+" ->
          new Content.WithPayload("minecraft:chest", Map.of(), "CgAACQAFSXRlbXMAAAAAAAA=");
      case "log:x", "log:z" ->
          new Content.Plain("minecraft:oak_log", Map.of("axis", name.substring(4)));
      case "straight", "outer_left" ->
          new Content.Plain(
              "minecraft:oak_stairs",
              Map.of("shape", name, "half", "bottom", "facing", "north", "waterlogged", "false"));
      default -> new Content.Plain("minecraft:" + name, Map.of());
    };
  }

  private static OriginalBlocks.History history(
      Path site, Position at, JsonValue world, long tick) {
    return OriginalHistory.open(
        site,
        ElementWrites.Reads.of(site),
        DIMENSION,
        tick,
        cell -> {
          if (!cell.equals(at)) return Optional.of(PlanData.STONE);
          if (world instanceof JsonArray) return Optional.of(state("outer_left"));
          return text(world).equals("?") ? Optional.empty() : Optional.of(state(text(world)));
        });
  }

  private static JsonArray encoded(Content state) {
    return org.assemblyengine.engine.solve.SolveInputs.state(
        new org.assemblyengine.engine.solve.CapturedWorld.State(state.block(), state.properties()));
  }

  private static JsonArray unknown(Position at) {
    return new JsonArray(List.of(PositionJson.write(at), JsonBoolean.FALSE));
  }

  private static List<JsonValue> rows(OriginalBlocks queries) {
    return array(queries.observation().members().get("rows"));
  }

  private static Position position(JsonValue value) {
    var fields = array(value);
    return new Position(
        ((JsonInteger) fields.getFirst()).value(),
        ((JsonInteger) fields.get(1)).value(),
        ((JsonInteger) fields.getLast()).value());
  }

  private static List<JsonValue> array(JsonValue value) {
    return ((JsonArray) value).elements();
  }

  private static String text(JsonValue value) {
    return ((JsonString) value).value();
  }

  private static JsonValue parse(String line) {
    return ((ReadResult.Accepted)
            CanonicalJson.readValue(line.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        .value();
  }
}
