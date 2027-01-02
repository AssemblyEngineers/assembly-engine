package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Yields;
import org.assemblyengine.engine.plan.cells.ClaimComposition.Initial;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Synthetic dab and pin claims at P and R from the shared-claims fixtures.
class ClaimCompositionTest {
  private static final Position P = new Position(1, 1, 1);
  private static final Position R = new Position(1, 2, 1);
  private static final Content STONE = block("stone");
  private static final Content GOLD = block("gold_block");
  private static final Content AIR = block("air");
  private static final Contribution A = dab("amber.a", block("dirt"), 1);
  private static final Contribution B = dab("blue.b", GOLD, 1);
  private static final Contribution C = dab("cyan.c", block("granite"), 1);
  private static final Yields.Pair AB = new Yields.Pair("amber", "blue");
  private static final Yields.Pair BC = new Yields.Pair("blue", "cyan");
  private static final Yields.Pair AC = new Yields.Pair("amber", "cyan");

  private static Content block(String name) {
    return new Content.Plain("minecraft:" + name, Map.of());
  }

  private static Contribution dab(String name, Content content, int line) {
    var owner = new PlanCell.Owner(name, new PlanCell.Role("test:body", "body", false));
    var setter = new Composition.Setter(name, content, Optional.of(owner), Standing.STRUCTURE);
    String path = name.substring(0, name.indexOf('.')) + "/dabs.ae";
    return new Contribution(
        setter,
        List.of(P),
        List.of(),
        Optional.empty(),
        Optional.of(new Place.Position(path, line, 5)));
  }

  private static Contribution applied(Contribution claim) {
    return new Contribution(
        claim.setter(),
        claim.unit(),
        claim.supports(),
        Optional.of("r-000000000001"),
        claim.place());
  }

  private static Initial built(List<Contribution> claims, Contribution visible) {
    var setter = visible.setter();
    return new Initial(
        setter.content(),
        Optional.of(
            new State(
                STONE,
                claims.stream().map(ClaimCompositionTest::applied).toList(),
                new Result(setter.content(), setter.owner(), List.of()),
                Optional.empty(),
                Optional.empty())));
  }

  private static ClaimComposition compose(Yields.Pair... pairs) {
    return new ClaimComposition("minecraft:overworld", List.of(pairs), Map.of());
  }

  @Test
  void replaysWinningAssemblyMergesAfterAYieldInEitherComposition() {
    var blue = List.of(overlay("blue.b", "false", "false"), overlay("blue.c", "true", "false"));
    var declared =
        new ClaimComposition(
            "minecraft:overworld", List.of(AB), Map.of("test:tile", List.of("east")));
    var empty = new Initial(AIR, Optional.empty());
    var design = List.of(A, blue.getFirst(), blue.getLast());
    var intended = declared.compare(P, 0, "amber", Set.of("amber.a"), design, empty).row();
    assertEquals(List.of("blue.c"), intended.intended().orElseThrow().coOwners());
    assertEquals(A.setter().owner(), intended.after().orElseThrow().result().owner());
    var inferred =
        new ClaimComposition("minecraft:overworld", List.of(AB), SharedCells.merges(intended));
    assertEquals(intended, inferred.compare(P, 0, "amber", Set.of("amber.a"), design, empty).row());

    var winner = intended.intended().orElseThrow();
    var before =
        new State(
            AIR,
            blue.stream().map(ClaimCompositionTest::applied).toList(),
            winner,
            Optional.empty(),
            Optional.empty());
    var initial = new Initial(winner.content(), Optional.of(before));
    var built = declared.compare(P, 0, "amber", Set.of("amber.a"), List.of(A), initial).row();
    assertEquals(A.setter().owner(), built.intended().orElseThrow().owner());
    assertEquals(winner, built.after().orElseThrow().result());
    var replay =
        new ClaimComposition("minecraft:overworld", List.of(AB), SharedCells.merges(built));
    assertEquals(
        built, replay.compare(P, 0, "amber", Set.of("amber.a"), List.of(A), initial).row());

    // Amber repeats its applied contribution. Blue's overlays still win even after Blue removes
    // its design. Check both the original design and the one with only Amber remaining.
    var unchanged =
        new State(
            AIR,
            design.stream().map(ClaimCompositionTest::applied).toList(),
            winner,
            Optional.empty(),
            Optional.empty());
    var repeated = new Initial(winner.content(), Optional.of(unchanged));
    for (var finished : List.of(design, List.of(A))) {
      var row = declared.compare(P, 0, "amber", Set.of("amber.a"), finished, repeated).row();
      assertEquals(row.before(), row.after());
      var reader =
          new ClaimComposition("minecraft:overworld", List.of(AB), SharedCells.merges(row));
      var checked = reader.compare(P, 0, "amber", Set.of("amber.a"), finished, repeated);
      assertFalse(checked.blocked());
      assertEquals(winner, checked.row().after().orElseThrow().result());
      assertEquals(row, checked.row());
    }
  }

  @Test
  void replaysBothOverlayResultsWithTheUnionOfTheirProperties() {
    var design =
        List.of(
            overlay("amber.a", "false", "false"),
            overlay("amber.b", "true", "false"),
            overlay("blue.c", "false", "true"));
    var selected = Set.of("amber.a", "amber.b");
    var initial = new Initial(AIR, Optional.empty());
    var declared =
        new ClaimComposition(
            "minecraft:overworld", List.of(), Map.of("test:tile", List.of("east", "north")));
    var row = declared.compare(P, 0, "amber", selected, design, initial).row();
    assertEquals("true", row.intended().orElseThrow().content().properties().get("north"));
    assertEquals("false", row.after().orElseThrow().result().content().properties().get("north"));
    var inferred = new ClaimComposition("minecraft:overworld", List.of(), SharedCells.merges(row));
    assertEquals(row, inferred.compare(P, 0, "amber", selected, design, initial).row());
  }

  /// Use the same overlay role in both compositions, with a foreign setter only in the design.
  private static Contribution overlay(String name, String east, String north) {
    var role = new PlanCell.Role("test:cover", "overlay", false);
    var content = new Content.Plain("test:tile", Map.of("east", east, "north", north));
    var setter =
        new Composition.Setter(
            name, content, Optional.of(new PlanCell.Owner(name, role)), Standing.STRUCTURE);
    return new Contribution(setter, List.of(P), List.of(), Optional.empty(), Optional.empty());
  }

  @Test
  void validatesAndFreezesTheSelectionBeforeComparingAnyPositions() {
    var names = new TreeSet<>(Set.of("amber.a"));
    var selection = new ClaimComposition.Selection("amber", names);
    names.add("blue.b");
    assertEquals(Set.of("amber.a"), selection.names());
    assertThrows(
        IllegalArgumentException.class, () -> new ClaimComposition.Selection("amber", names));
    assertThrows(
        IllegalArgumentException.class, () -> new ClaimComposition.Selection("amber", Set.of("a")));
  }

  @Test
  void blocksEveryOrderUntilAllDirectPairsArePresent() {
    for (var order :
        List.of(
            List.of(A, B, C),
            List.of(A, C, B),
            List.of(B, A, C),
            List.of(B, C, A),
            List.of(C, A, B),
            List.of(C, B, A))) {
      String acting = order.getFirst().setter().name();
      String assembly = acting.substring(0, acting.indexOf('.'));
      var conflict =
          compose(AB, BC)
              .compare(P, 0, assembly, Set.of(acting), order, new Initial(STONE, Optional.empty()));
      assertTrue(conflict.blocked());
      assertTrue(conflict.row().after().isEmpty());
      assertTrue(conflict.row().intended().isEmpty());
      var issue = conflict.issues().getFirst();
      assertEquals("AE4401", issue.code());
      assertTrue(issue.message().contains("amber.a, blue.b, cyan.c"));
      assertTrue(
          issue.message().contains("yields amber { to = [cyan] } or yields cyan { to = [amber] }"));
      var settled =
          compose(BC, AC, AB)
              .compare(P, 0, assembly, Set.of(acting), order, new Initial(STONE, Optional.empty()));
      assertFalse(settled.blocked());
      assertEquals(C.setter().owner(), settled.row().intended().orElseThrow().owner());
      assertEquals(
          order.getFirst().setter().owner(), settled.row().after().orElseThrow().result().owner());
      assertEquals(
          List.of("amber.a", "blue.b"),
          settled.issues().stream().map(ClaimComposition.Issue::element).toList());
      assertTrue(
          settled.issues().stream()
              .allMatch(i -> i.code().equals("AE4402") && i.message().contains("cyan.c")));
    }
  }

  @Test
  void reportsAllMissingPairsAndBlocksAppliedConflictsAfterTheForeignDesignDisappears() {
    var missing =
        compose()
            .compare(
                P,
                0,
                "amber",
                Set.of("amber.a"),
                List.of(C, B, A),
                new Initial(STONE, Optional.empty()));
    String text = missing.issues().getFirst().message();
    for (String line :
        List.of(
            "yields amber { to = [blue] }",
            "yields blue { to = [amber] }",
            "yields amber { to = [cyan] }",
            "yields cyan { to = [amber] }",
            "yields blue { to = [cyan] }",
            "yields cyan { to = [blue] }")) {
      assertTrue(text.contains(line));
    }
    var previous = built(List.of(B), B);
    var blocked = compose().compare(P, 0, "amber", Set.of("amber.a"), List.of(A), previous);
    assertTrue(blocked.blocked());
    assertEquals(previous.state(), blocked.row().after());
    assertEquals(A.setter().owner(), blocked.row().intended().orElseThrow().owner());
    assertFalse(blocked.writes());
  }

  @Test
  void aYieldCannotHideLocalConflictsInEitherBuildOrder() {
    var d = dab("amber.d", block("granite"), 8);
    var separate =
        new Contribution(
            d.setter(),
            d.unit(),
            d.supports(),
            d.source(),
            Optional.of(new Place.Position("amber/other.ae", 8, 5)));
    var claims = compose(AB);
    var initial = new Initial(STONE, Optional.empty());
    var first =
        claims.compare(
            P, 0, "amber", Set.of("amber.a", "amber.d"), List.of(A, separate, B), initial);
    var blueFirst =
        claims.compare(P, 0, "blue", Set.of("blue.b"), List.of(B, separate, A), initial);
    var afterBlue =
        claims.compare(
            P,
            0,
            "amber",
            Set.of("amber.a", "amber.d"),
            List.of(B, A, separate),
            built(List.of(B), B));
    for (var comparison : List.of(first, blueFirst, afterBlue)) {
      assertTrue(comparison.blocked());
      assertEquals(comparison.row().before(), comparison.row().after());
      assertTrue(comparison.row().intended().isEmpty());
      assertEquals(
          List.of("amber.a", "amber.d"),
          comparison.issues().stream().map(ClaimComposition.Issue::element).toList());
      assertTrue(
          comparison.issues().stream()
              .allMatch(
                  issue -> issue.code().equals("AE3004") && issue.message().contains("structure")));
    }
  }

  @Test
  void lowerEnvelopesCannotBlockAResolvedStructureConflict() {
    var d = dab("amber.d", block("granite"), 8);
    var first =
        new Contribution(
            new Composition.Setter(
                "amber.a", A.setter().content(), A.setter().owner(), Standing.ENVELOPE),
            A.unit(),
            A.supports(),
            A.source(),
            A.place());
    var second =
        new Contribution(
            new Composition.Setter(
                "amber.d", d.setter().content(), d.setter().owner(), Standing.ENVELOPE),
            d.unit(),
            d.supports(),
            d.source(),
            Optional.of(new Place.Position("amber/other.ae", 8, 5)));
    var comparison =
        compose(BC)
            .compare(
                P,
                0,
                "cyan",
                Set.of("cyan.c"),
                List.of(first, second, B, C),
                built(List.of(first, second, B), B));
    assertFalse(comparison.blocked());
    assertEquals(
        List.of("AE4402"), comparison.issues().stream().map(ClaimComposition.Issue::code).toList());
    assertEquals("blue.b", comparison.issues().getFirst().element());
    assertEquals(C.setter().owner(), comparison.row().intended().orElseThrow().owner());
    assertEquals(C.setter().owner(), comparison.row().after().orElseThrow().result().owner());
  }

  @Test
  void namesTheStandingOfEachLocalContender() {
    for (var standing : List.of(Standing.FIRM_EARTH, Standing.ENVELOPE)) {
      var d = dab("amber.d", block("granite"), 1);
      var local =
          List.of(A, d).stream()
              .map(claim ->
                  new Contribution(
                      new Composition.Setter(
                          claim.setter().name(),
                          claim.setter().content(),
                          claim.setter().owner(),
                          standing),
                      claim.unit(),
                      claim.supports(),
                      claim.source(),
                      Optional.empty()))
              .toList();
      var conflict =
          compose()
              .compare(
                  P,
                  0,
                  "amber",
                  Set.of("amber.a", "amber.d"),
                  local,
                  new Initial(STONE, Optional.empty()));
      String cause = standing == Standing.FIRM_EARTH ? "earth" : "envelope";
      assertEquals(2, conflict.issues().size());
      assertTrue(
          conflict.issues().stream().allMatch(issue -> issue.message().endsWith(cause + ".")));
    }
  }

  @Test
  void usesRecordedPlacesWhenTheDesignOrderChangesOrDisappears() {
    var d = dab("amber.d", block("granite"), 8);
    var previous = built(List.of(A, d, B), B);
    var reversed = List.of(dab("amber.a", block("dirt"), 8), dab("amber.d", block("granite"), 1));
    var restored = compose(AB).compare(P, 0, "blue", Set.of("blue.b"), reversed, previous);
    assertEquals(A.setter().owner(), restored.row().intended().orElseThrow().owner());
    assertEquals(d.setter().owner(), restored.row().after().orElseThrow().result().owner());
    var deleted = compose().compare(P, 0, "blue", Set.of("blue.b"), List.of(), previous);
    assertEquals(restored.row().after(), deleted.row().after());
    assertTrue(deleted.row().intended().isEmpty());
    for (var place :
        List.of(
            Optional.<Place.Position>empty(),
            A.place(),
            Optional.of(new Place.Position("amber/other.ae", 8, 5)))) {
      var tied = new Contribution(d.setter(), d.unit(), d.supports(), d.source(), place);
      var conflict =
          compose(AB)
              .compare(
                  P,
                  0,
                  "amber",
                  Set.of("amber.a", "amber.d"),
                  List.of(A, tied),
                  new Initial(STONE, Optional.empty()));
      assertEquals("AE3004", conflict.issues().getFirst().code());
      assertTrue(conflict.blocked());
    }
  }

  @Test
  void confirmsLeavesWhenOnlyDistanceChanged() {
    var held = new Content.Plain("minecraft:oak_leaves", Map.of("distance", "1"));
    var intended = new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7"));
    var comparison =
        compose()
            .compare(
                P,
                0,
                "amber",
                Set.of("amber.a"),
                List.of(dab("amber.a", intended, 1)),
                new Initial(held, Optional.empty()));
    assertFalse(comparison.writes());
    assertEquals(intended, comparison.built());
    assertEquals(held, comparison.row().after().orElseThrow().original());
  }

  @Test
  void olderSharedWritesKeepTheirExactContentsAndOwnership() {
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = block("dirt");
    var leaves = new Content.Plain("minecraft:oak_leaves", Map.of("distance", "7"));
    var near = new Content.Plain("minecraft:oak_leaves", Map.of("distance", "1"));
    for (var pair : List.of(List.of(grass, dirt), List.of(leaves, near))) {
      var from = pair.getFirst();
      var to = pair.getLast();
      var claim = dab("amber.a", to, 1);
      var comparison =
          compose()
              .compare(
                  P,
                  0,
                  "amber",
                  Set.of("amber.a"),
                  List.of(claim),
                  new Initial(from, Optional.empty()));
      var owner = claim.setter().owner();
      assertFalse(comparison.writes());
      assertTrue(SharedCells.matchesCell(comparison, new WriteCell(P, from, to, owner, List.of())));
      assertFalse(
          SharedCells.matchesCell(
              comparison, new WriteCell(P, from, to, Optional.empty(), List.of())));
      assertFalse(
          SharedCells.matchesCell(
              comparison, new WriteCell(P, from, to, owner, List.of("blue.b"))));
      assertFalse(
          SharedCells.matchesCell(comparison, new WriteCell(P, from, STONE, owner, List.of())));
    }
  }

  @Test
  void anOlderWriteCanObserveItsTargetAsTheOriginal() throws ClaimDesign.Refusal {
    var grass = new Content.Plain("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = block("dirt");
    var comparison =
        compose()
            .compare(
                P, 0, "amber", Set.of("amber.a"), List.of(A), new Initial(grass, Optional.empty()));
    var writes = new TreeMap<Position, Cell>();
    writes.put(P, new Cell(Coordinates.toSync(P), dirt, dirt));
    var observed = ClaimPreflight.withObservedOriginals(List.of(comparison.row()), writes);
    assertEquals(dirt, observed.getFirst().after().orElseThrow().original());
    ClaimReplay.checkWrites("plan", observed, writes);
    assertTrue(writes.isEmpty());
    writes.put(P, new Cell(Coordinates.toSync(P), grass, dirt));
    assertThrows(
        ClaimDesign.Refusal.class, () -> ClaimReplay.checkWrites("plan", observed, writes));

    // Grass grew back after the apply. Its inverse still restores the observed dirt.
    var inverse =
        new StoredReceipt(
            "r-000000000002",
            new StoredReceipt.Kind.Rollback("r-000000000001", List.of()),
            "p-0123456789abcdef",
            "sandbox",
            new StoredReceipt.Request.Sent(
                "p-0123456789abcdef:r-000000000002", 1, 610, Fingerprint.of(new byte[0]).text()),
            new StoredReceipt.Status.Prepared(),
            Optional.empty());
    var reversed = ClaimPreflight.resolve(observed, "r-000000000001").getFirst().reversed();
    writes.put(P, new Cell(Coordinates.toSync(P), grass, dirt));
    ClaimReplay.checkProposal("receipt", inverse, List.of(reversed), writes);
    assertTrue(writes.isEmpty());
    writes.put(P, new Cell(Coordinates.toSync(P), grass, grass));
    assertThrows(
        ClaimDesign.Refusal.class,
        () -> ClaimReplay.checkProposal("receipt", inverse, List.of(reversed), writes));
  }

  @Test
  void confirmsEqualHandoverAndRestoresTheOriginalAfterTheLastRelease() {
    var equal = dab("amber.a", GOLD, 1);
    var first = built(List.of(equal), equal);
    var handover = compose(AB).compare(P, 0, "blue", Set.of("blue.b"), List.of(B, equal), first);
    assertFalse(handover.writes());
    assertEquals(B.setter().owner(), handover.row().after().orElseThrow().result().owner());
    assertEquals(STONE, handover.row().after().orElseThrow().original());
    assertEquals(applied(equal), handover.row().after().orElseThrow().claims().getFirst());
    var second = built(List.of(equal, B), B);
    var release = compose(AB).compare(P, 0, "blue", Set.of("blue.b"), List.of(equal), second);
    assertEquals(first.state(), release.row().after());
    assertFalse(release.writes());
    var last = compose().compare(P, 0, "amber", Set.of("amber.a"), List.of(), first);
    assertTrue(last.writes());
    assertTrue(last.row().after().isEmpty());
    var reverse =
        compose(AB)
            .compare(P, 0, "amber", Set.of("amber.a"), List.of(equal, B), built(List.of(B), B));
    assertFalse(reverse.writes());
    assertEquals(B.setter().owner(), reverse.row().after().orElseThrow().result().owner());
  }

  @Test
  void retainsHiddenClearsAndIgnoresYieldsOutsideAConflict() {
    var clear =
        new Contribution(
            new Composition.Setter("amber.a", AIR, Optional.empty(), Standing.AIR),
            List.of(P),
            List.of(),
            Optional.empty(),
            A.place());
    var reverse = new Yields.Pair("blue", "amber");
    var before = built(List.of(B), B);
    var hidden =
        compose(reverse).compare(P, 0, "amber", Set.of("amber.a"), List.of(B, clear), before);
    assertTrue(hidden.issues().isEmpty());
    assertFalse(hidden.writes());
    assertEquals(2, hidden.row().after().orElseThrow().claims().size());
    var exposed =
        compose(reverse)
            .compare(P, 0, "blue", Set.of("blue.b"), List.of(clear), built(List.of(clear, B), B));
    assertEquals(AIR, exposed.row().after().orElseThrow().result().content());
    assertTrue(exposed.row().after().orElseThrow().result().owner().isEmpty());
    assertTrue(exposed.writes());
  }

  @Test
  void keepsOrdinaryNameTiesAndOnlyRelevantRules() {
    var soil =
        new Contribution(
            new Composition.Setter(
                "amber.a", A.setter().content(), A.setter().owner(), Standing.YIELDING_EARTH),
            A.unit(),
            A.supports(),
            A.source(),
            A.place());
    var other =
        new Contribution(
            new Composition.Setter(
                "blue.b", B.setter().content(), B.setter().owner(), Standing.YIELDING_EARTH),
            B.unit(),
            B.supports(),
            B.source(),
            B.place());
    var row =
        compose(AB, BC, AC)
            .compare(
                P, 0, "blue", Set.of("blue.b"), List.of(other, soil), built(List.of(soil), soil));
    assertTrue(row.issues().isEmpty());
    assertEquals(soil.setter().owner(), row.row().intended().orElseThrow().owner());
    assertEquals(soil.setter().owner(), row.row().after().orElseThrow().result().owner());
    assertEquals(List.of(new ClaimEvidence.Yield("amber", "blue")), row.row().yields());
    assertFalse(row.writes());
    var unchanged =
        compose(AB)
            .compare(
                P,
                0,
                "amber",
                Set.of("amber.a"),
                List.of(soil, other),
                built(List.of(soil, other), soil));
    assertEquals(unchanged.row().before(), unchanged.row().after());
  }

  @Test
  void mergesForeignOverlaysAndKeepsSharesInNameOrder() {
    String block = "test:strip";
    var left = overlay(A, new Content.Plain(block, Map.of("left", "true", "right", "false")));
    var right = overlay(B, new Content.Plain(block, Map.of("left", "false", "right", "true")));
    var claims =
        new ClaimComposition(
            "minecraft:overworld", List.of(AB), Map.of(block, List.of("left", "right")));
    var merged =
        claims.compare(
            P, 0, "blue", Set.of("blue.b"), List.of(right, left), built(List.of(left), left));
    assertTrue(merged.issues().isEmpty());
    var result = merged.row().after().orElseThrow().result();
    assertEquals(merged.row().intended().orElseThrow(), result);
    assertEquals(left.setter().owner(), result.owner());
    assertEquals(List.of("blue.b"), result.coOwners());
    assertEquals(Map.of("left", "true", "right", "true"), result.content().properties());
  }

  private static Contribution overlay(Contribution claim, Content content) {
    String name = claim.setter().name();
    var owner = new PlanCell.Owner(name, new PlanCell.Role("test:strip", "overlay", false));
    var setter = new Composition.Setter(name, content, Optional.of(owner), Standing.STRUCTURE);
    return new Contribution(setter, claim.unit(), claim.supports(), claim.source(), claim.place());
  }

  @Test
  void checksBuiltSupportsForNewAndSurvivingDependents() {
    var pin = dab("blue.c", block("torch"), 1);
    var dependent =
        new Contribution(pin.setter(), List.of(R), List.of(P), Optional.empty(), pin.place());
    var claims = compose();
    var support =
        claims.compare(P, 0, "blue", Set.of(), List.of(A), new Initial(AIR, Optional.empty()));
    var row =
        claims
            .compare(
                R,
                0,
                "blue",
                Set.of("blue.c"),
                List.of(dependent),
                new Initial(AIR, Optional.empty()))
            .row();
    ClaimComposition.SupportRule rule =
        (claim, at, content) -> at.equals(P) && content.equals(A.setter().content());
    var missing =
        claims.missingSupports(
            row, at -> AIR, rule, Map.of(P, support.row().intended().orElseThrow()));
    assertEquals("AE4409", missing.getFirst().code());
    assertTrue(missing.getFirst().message().contains("Apply amber"));
    assertTrue(missing.getFirst().message().contains("[1, 1, 1]"));
    assertTrue(claims.missingSupports(row, at -> A.setter().content(), rule, Map.of()).isEmpty());
    for (var unsuitable : List.of(AIR, GOLD)) {
      var design = new Result(unsuitable, A.setter().owner(), List.of());
      var invalid = claims.missingSupports(row, at -> AIR, rule, Map.of(P, design));
      assertTrue(invalid.getFirst().message().contains("remove blue.c"));
      assertFalse(invalid.getFirst().message().contains("Apply amber"));
    }
    var surviving =
        claims
            .compare(R, 0, "amber", Set.of(), List.of(), built(List.of(dependent), dependent))
            .row();
    var lost = claims.missingSupports(surviving, at -> AIR, rule, Map.of());
    assertTrue(lost.getFirst().message().contains("remove blue.c"));
  }
}
