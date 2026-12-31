package org.assemblyengine.engine.plan;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Exercise the versioned record and combined geometry without publishing to a world.
class ProtectionSharesTest {
  private static final String LAND = "minecraft:overworld";
  private static final String CAVE = "minecraft:the_nether";
  private static final Box SMALL = box(1, 1, 1, 3, 3, 3);
  private static final Box LARGE = box(0, 0, 0, 4, 4, 4);
  private static final ProtectionShares EMPTY = new ProtectionShares("hall", Map.of());

  @Test
  void bothOrdersGiveTheSameDisjointUnionAndDimensionTieBreak() {
    var amber = site(LAND, Map.of("inside", SMALL), Map.of());
    var blue = site(LAND, Map.of("outside", LARGE), Map.of());
    var cyan = site(CAVE, Map.of("outside", LARGE), Map.of());
    var first = EMPTY.replace("amber", amber).replace("blue", blue).replace("cyan", cyan);
    var second = EMPTY.replace("cyan", cyan).replace("blue", blue).replace("amber", amber);
    assertArrayEquals(ProtectionShareFile.write(first), ProtectionShareFile.write(second));
    assertArrayEquals(
        ProtectionShareFile.serverBytes(first), ProtectionShareFile.serverBytes(second));
    var boxes = first.serverList().boxes();
    assertEquals(8, boxes.size());
    assertEquals(LAND, boxes.getFirst().dimension());
    assertEquals(CAVE, boxes.get(1).dimension());
    assertEquals(boxes.getFirst().min(), boxes.get(1).min());
    for (int x = -1; x <= 5; x++) {
      for (int y = -1; y <= 5; y++) {
        for (int z = -1; z <= 5; z++) {
          var at = new org.assemblyengine.sync.protocol.Position(x, y, z);
          long count = boxes.stream().filter(box -> box.contains(LAND, at)).count();
          assertEquals(x >= 0 && y >= 0 && z >= 0 && x <= 4 && y <= 4 && z <= 4 ? 1 : 0, count);
        }
      }
    }
  }

  @Test
  void inclusiveCutsHandleLongLimitsAndIdenticalBoxes() {
    var full = box(Long.MIN_VALUE, 0, 0, Long.MAX_VALUE, 0, 0);
    var left = box(Long.MIN_VALUE, 0, 0, Long.MIN_VALUE, 0, 0);
    var right = box(Long.MAX_VALUE, 0, 0, Long.MAX_VALUE, 0, 0);
    var shares =
        EMPTY
            .replace("a", site(LAND, Map.of("left", left, "right", right), Map.of()))
            .replace("b", site(LAND, Map.of("whole", full), Map.of()))
            .replace("c", site(LAND, Map.of("whole", full), Map.of()));
    var boxes = shares.serverList().boxes();
    assertEquals(3, boxes.size());
    assertEquals(Long.MIN_VALUE + 1, boxes.get(1).min().x());
    assertEquals(Long.MAX_VALUE - 1, boxes.get(1).max().x());
  }

  @Test
  void checkedSeedKeepsLocalExceptionsAndMatchesOrdinaryBytes() {
    var site =
        site(
            LAND,
            Map.of("inside", SMALL, "outside", box(6, 0, 0, 6, 0, 0)),
            Map.of("inside", Set.of("gate", "door")));
    var seeded = ProtectionShares.seed("amber", new Outcome.Done<>(site));
    var original = ((Outcome.Done<ProtectionShares>) seeded).value();
    var bytes = ProtectionShareFile.write(original);
    var restored = accepted(ProtectionShareFile.read("hall", bytes));
    assertEquals(original, restored);
    assertArrayEquals(bytes, ProtectionShareFile.write(restored));
    assertArrayEquals(ProtectionsFile.of(site), ProtectionShareFile.serverBytes(restored));
    var share = restored.shares().get("amber");
    assertEquals(List.of("amber.door", "amber.gate"), share.protections().getFirst().allows());
    var at = Coordinates.toSync(SMALL.min());
    assertFalse(share.blocks("amber.door", LAND, at));
    assertTrue(share.blocks("blue.door", LAND, at));
    assertFalse(share.blocks("blue.door", CAVE, at));
    var conflicts = restored.conflicts("blue", LAND, at, Map.of());
    assertEquals(1, conflicts.size());
    assertTrue(conflicts.getFirst().contains("blue"));
    assertTrue(conflicts.getFirst().contains("amber"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            EMPTY.replace(
                "blue",
                site(LAND, Map.of("inside", SMALL), Map.of("inside", Set.of("amber.door")))));
  }

  /// Only the clear named by a local exception can use it. A release has no writer.
  @Test
  void ownerlessWritesRequireTheirOwnAllowance() {
    var share =
        EMPTY
            .replace("amber", site(LAND, Map.of("inside", SMALL), Map.of("inside", Set.of("door"))))
            .shares()
            .get("amber");
    assertFalse(share.blocksWrite(LAND, clear("amber.door")));
    assertTrue(share.blocksWrite(LAND, clear("amber.other")));
    assertTrue(share.blocksWrite(LAND, clear("blue.door")));
    var release =
        new PlanRow(
            SMALL.min(),
            0,
            List.of(),
            Optional.empty(),
            List.of(),
            Optional.empty(),
            Optional.empty());
    assertTrue(share.blocksWrite(LAND, release));
  }

  /// A fictional element clears a cell without taking ownership of its air.
  private static PlanRow clear(String name) {
    var at = SMALL.min();
    var setter = new Composition.Setter(name, WriteCell.AIR, Optional.empty(), Standing.AIR);
    var claim =
        new Contribution(setter, List.of(at), List.of(), Optional.empty(), Optional.empty());
    var result = new Result(WriteCell.AIR, Optional.empty(), List.of());
    var state =
        new State(PlanData.STONE, List.of(claim), result, Optional.empty(), Optional.empty());
    return new PlanRow(
        at,
        0,
        List.of(claim),
        Optional.of(result),
        List.of(),
        Optional.empty(),
        Optional.of(state));
  }

  @Test
  void brokenDesignRefusesActivation() {
    var bad =
        SiteCheck.inspect(Map.of("site.ae", "broken".getBytes(UTF_8)), Kinds.NONE, path -> false);
    assertInstanceOf(Outcome.Refused.class, ProtectionShares.seed("amber", bad.outcome()));
  }

  @Test
  void replacementRetainsDistantAndRemovedSharesAndDistinguishesEmptyFromUnplanned() {
    var guard = site(LAND, Map.of("inside", SMALL), Map.of());
    var empty = site(LAND, Map.of(), Map.of());
    var old = EMPTY.replace("amber", guard).replace("blue", guard);
    var changed = old.replace("blue", empty);
    var restored = accepted(ProtectionShareFile.read("hall", ProtectionShareFile.write(changed)));
    assertEquals(1, restored.serverList().boxes().size());
    assertEquals(old.shares().get("amber"), restored.shares().get("amber"));
    assertTrue(restored.shares().get("blue").protections().isEmpty());
    assertEquals(List.of("cyan"), restored.unplannedCandidates(Set.of("amber", "blue", "cyan")));
    var at = Coordinates.toSync(SMALL.min());
    var current = Map.of("blue", ProtectionShare.from("blue", guard));
    assertEquals(2, restored.conflicts("cyan", LAND, at, current).size());
    assertEquals(1, restored.conflicts("cyan", LAND, at, Map.of()).size());
    assertTrue(restored.conflicts("amber", LAND, at, Map.of()).isEmpty());
  }

  @Test
  void inventoryAndFingerprintsRefuseLostOrAlteredShares() {
    var seeded = EMPTY.replace("amber", site(LAND, Map.of("inside", SMALL), Map.of()));
    var bytes = ProtectionShareFile.write(seeded);
    assertInstanceOf(Reading.Refused.class, ProtectionShareFile.read("other", bytes));
    assertInstanceOf(Reading.Refused.class, ProtectionShareFile.read("hall", new byte[0]));
    var root = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
    var invalid = field(root, "published", new JsonObject(Map.of("amber", JsonInteger.of(1))));
    var reading = ProtectionShareFile.read("hall", CanonicalJson.write(invalid));
    var refused = assertInstanceOf(Reading.Refused.class, reading);
    assertTrue(refused.refusal().reason().contains("/published/amber must be a string"));
    assertTrue(refused.refusal().reason().contains("Plan assembly amber again."));
    var missing = field(root, "shares", new JsonObject(Map.of()));
    assertDamaged(missing);
    var shares = (JsonObject) root.members().get("shares");
    var amber = (JsonObject) shares.members().get("amber");
    var changed = field(amber, "dimension", new JsonString(CAVE));
    assertDamaged(field(root, "shares", field(shares, "amber", changed)));
    var omitted = field(missing, "published", new JsonObject(Map.of()));
    assertInstanceOf(
        Reading.Refused.class, ProtectionShareFile.read("hall", CanonicalJson.write(omitted)));
    var malformed = field(amber, "dimension", new JsonString("not_a_dimension"));
    var forged = field(root, "shares", field(shares, "amber", malformed));
    var published =
        new JsonObject(Map.of("amber", new JsonString(Fingerprint.of(malformed).text())));
    assertDamaged(field(forged, "published", published));
  }

  @Test
  void removalRequiresAbsencePreviewAndMatchingConfirmation() {
    var initial =
        EMPTY
            .replace("amber", site(LAND, Map.of("outside", LARGE), Map.of()))
            .replace("blue", site(LAND, Map.of("inside", SMALL), Map.of()));
    var present = Set.of("blue");
    assertInstanceOf(Reading.Refused.class, initial.previewRemoval("blue", present));
    assertInstanceOf(Reading.Refused.class, initial.previewRemoval("cyan", present));
    var preview = accepted(initial.previewRemoval("amber", present));
    assertEquals(6, preview.lostPlanning().size());
    assertEquals(preview.lostPlanning(), preview.lostServer());
    assertTrue(
        preview.lostPlanning().stream()
            .noneMatch(box -> box.contains(LAND, Coordinates.toSync(SMALL.min()))));
    assertInstanceOf(Reading.Refused.class, initial.remove(preview, "blue", present));
    assertInstanceOf(
        Reading.Refused.class, initial.remove(preview, "amber", Set.of("amber", "blue")));
    var changed = initial.replace("cyan", site(LAND, Map.of(), Map.of()));
    assertInstanceOf(Reading.Refused.class, changed.remove(preview, "amber", present));
    var after = accepted(initial.remove(preview, "amber", present));
    assertEquals(Set.of("blue"), after.shares().keySet());
    assertEquals(1, after.serverList().boxes().size());
  }

  @Test
  void conditionalOverlapRetainsPlanningCoverageOnly() {
    var initial =
        EMPTY
            .replace("amber", site(LAND, Map.of("inside", SMALL), Map.of()))
            .replace("blue", site(LAND, Map.of("inside", SMALL), Map.of("inside", Set.of("door"))));
    var preview = accepted(initial.previewRemoval("amber", Set.of("blue")));
    assertEquals(initial.serverList().boxes(), preview.lostServer());
    assertTrue(preview.lostPlanning().isEmpty());
    var after = accepted(initial.remove(preview, "amber", Set.of("blue")));
    assertTrue(after.serverList().boxes().isEmpty());
    assertEquals(
        1, after.conflicts("cyan", LAND, Coordinates.toSync(SMALL.min()), Map.of()).size());
  }

  private static void assertDamaged(JsonObject root) {
    var reading = ProtectionShareFile.read("hall", CanonicalJson.write(root));
    var refused = assertInstanceOf(Reading.Refused.class, reading);
    assertTrue(refused.refusal().reason().contains("Plan assembly amber again."));
  }

  private static JsonObject field(JsonObject root, String name, JsonValue value) {
    var fields = new java.util.TreeMap<>(root.members());
    fields.put(name, value);
    return new JsonObject(fields);
  }

  private static <T> T accepted(Reading<T> reading) {
    return switch (reading) {
      case Reading.Accepted<T> ok -> ok.value();
      case Reading.Refused<T> refused -> throw new AssertionError(refused.refusal());
    };
  }

  private static Site site(
      String dimension, Map<String, Box> boxes, Map<String, Set<String>> allows) {
    return new Site(
        "hall",
        dimension,
        box(0, 0, 0, 10, 10, 10),
        List.of(),
        List.of(),
        boxes.values().stream()
            .sorted(java.util.Comparator.comparing(Box::min, Coordinates.BOTTOM_UP))
            .toList(),
        List.of(),
        Map.of(),
        List.of(),
        List.of(),
        Map.of(),
        boxes,
        allows);
  }

  private static Box box(long x, long y, long z, long maxX, long maxY, long maxZ) {
    return new Box(new Position(x, y, z), new Position(maxX, maxY, maxZ));
  }
}
