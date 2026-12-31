package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.ChunkRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Contribution;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.Result;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Separate design and applied evidence for the first shared-claims fixture.
class ClaimEvidenceTest {
  private static final Position P = new Position(1, 1, 1);
  private static final Position Q = new Position(2, 1, 1);
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final String FIRST = "r-000000000001";
  private static final Composition.Setter A =
      new Composition.Setter(
          "amber.a",
          new Content.Plain("minecraft:dirt", Map.of()),
          Optional.of(
              new PlanCell.Owner("amber.a", new PlanCell.Role("test:soil", "earth", false))),
          Standing.YIELDING_EARTH);
  private static final Composition.Setter B =
      new Composition.Setter(
          "blue.b",
          new Content.Plain("minecraft:gold_block", Map.of()),
          Optional.of(new PlanCell.Owner("blue.b", new PlanCell.Role("test:body", "body", false))),
          Standing.STRUCTURE);

  private static Contribution claim(Composition.Setter setter) {
    String path = setter.name().substring(0, setter.name().indexOf('.')) + "/dabs.ae";
    return new Contribution(
        setter,
        List.of(P),
        List.of(),
        Optional.empty(),
        Optional.of(new Place.Position(path, 1, 5)));
  }

  private static Contribution applied(Composition.Setter setter, String receipt) {
    var design = claim(setter);
    return new Contribution(
        setter, design.unit(), design.supports(), Optional.of(receipt), design.place());
  }

  private static Result result(Composition.Setter setter) {
    return new Result(setter.content(), setter.owner(), List.of());
  }

  @Test
  void retainsTheFirstSourceWhenTheSecondAssemblyTakesTheCell() {
    var design = new ArrayList<>(List.of(claim(A), claim(B)));
    var proposed =
        new State(STONE, List.of(design.getFirst()), result(A), Optional.empty(), Optional.empty());
    var plan =
        new PlanRow(
            P,
            0,
            design,
            Optional.of(result(B)),
            List.of(),
            Optional.empty(),
            Optional.of(proposed));
    design.clear();
    assertEquals(2, plan.design().size());
    assertEquals(Optional.of(result(B)), plan.intended());
    assertEquals(result(A), plan.after().orElseThrow().result());
    var first =
        new State(STONE, List.of(applied(A, FIRST)), result(A), Optional.empty(), Optional.empty());
    var receipt = new HistoryRow(P, Optional.empty(), Optional.of(first));
    assertEquals(receipt.after().orElseThrow(), new ChunkRow(P, first).state());
    var second =
        new State(
            STONE,
            List.of(applied(A, FIRST), applied(B, "r-000000000002")),
            result(B),
            Optional.empty(),
            Optional.empty());
    assertEquals(Optional.of(FIRST), second.claims().getFirst().source());
    assertEquals(STONE, second.original());
  }

  @Test
  void rejectsDuplicateOrUnorderedClaimsAndIncompleteUnits() {
    var a = applied(A, FIRST);
    var b = claim(B);
    assertThrows(
        IllegalArgumentException.class,
        () -> new State(STONE, List.of(a, a), result(A), Optional.empty(), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new State(STONE, List.of(b, a), result(B), Optional.empty(), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Contribution(A, List.of(Q, P), List.of(), Optional.of(FIRST), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Contribution(A, List.of(P), List.of(Q, Q), Optional.of(FIRST), Optional.empty()));
    var state = new State(STONE, List.of(a), result(A), Optional.empty(), Optional.empty());
    assertThrows(IllegalArgumentException.class, () -> new ChunkRow(Q, state));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new PlanRow(
                P,
                0,
                List.of(a),
                Optional.of(result(A)),
                List.of(),
                Optional.empty(),
                Optional.of(state)));
  }

  @Test
  void requiresResolvedSourcesOutsideTheProposedAfterState() {
    var state = new State(STONE, List.of(claim(A)), result(A), Optional.empty(), Optional.empty());
    var held = Optional.of(state);
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlanRow(P, 0, List.of(), Optional.empty(), List.of(), held, held));
    assertThrows(IllegalArgumentException.class, () -> new HistoryRow(P, held, Optional.empty()));
    assertThrows(IllegalArgumentException.class, () -> new HistoryRow(P, Optional.empty(), held));
    assertThrows(IllegalArgumentException.class, () -> new ChunkRow(P, state));
    assertThrows(IllegalArgumentException.class, () -> applied(A, "unknown"));
  }

  @Test
  void rejectsRepeatedAndUnsortedYieldPairs() {
    var first = new ClaimEvidence.Yield("amber", "blue");
    var second = new ClaimEvidence.Yield("amber", "cyan");
    for (var yields : List.of(List.of(first, first), List.of(second, first))) {
      assertThrows(
          IllegalArgumentException.class,
          () ->
              new PlanRow(
                  P, 0, List.of(), Optional.empty(), yields, Optional.empty(), Optional.empty()));
    }
  }

  @Test
  void keepsARefreshBoundaryAfterReleaseAndRejectsInventedLegacyClaims() {
    var restored = new Result(STONE, Optional.empty(), List.of());
    var after = new State(STONE, List.of(), restored, Optional.empty(), Optional.of(FIRST));
    assertEquals(Optional.of(FIRST), new ChunkRow(P, after).state().refresh());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new State(
                STONE,
                List.of(applied(A, FIRST)),
                result(A),
                Optional.of(FIRST),
                Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new State(STONE, List.of(), result(A), Optional.empty(), Optional.of(FIRST)));
  }
}
