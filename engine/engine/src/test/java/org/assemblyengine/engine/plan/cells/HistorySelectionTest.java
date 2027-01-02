package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Exercise selection on checked projections, independently of the files that produced them.
class HistorySelectionTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String THIRD = "r-000000000003";
  private static final String FOURTH = "r-000000000004";
  private static final Fingerprint BODY = Fingerprint.of(new byte[0]);
  private static final Chunk P = new Chunk(DIMENSION, 0, 0);
  private static final Chunk Q = new Chunk(DIMENSION, 1, 0);
  private static final Chunk R = new Chunk(DIMENSION, 2, 0);
  private static final Chunk FAR = new Chunk(DIMENSION, 16, 0);

  @Test
  void selectsOnlyTheSameChunkInTheRecordedDimension() {
    var heads = new ArrayList<HistoryHead>();
    heads.add(apply(FIRST, P));
    heads.add(apply(SECOND, new Chunk("minecraft:the_nether", 0, 0)));
    heads.add(apply(THIRD, new Chunk(DIMENSION, -1, 0)));
    for (int i = 0; i < 24; i++) {
      heads.add(apply("r-0000000000" + (10 + i), new Chunk(DIMENSION, 16 + i, 0)));
    }
    var edge = Chunk.of(DIMENSION, new Position(15, 1, 1));
    assertEquals(new HistorySelection(Set.of(FIRST), Set.of(P.path())), select(heads, edge));
    var negative = Chunk.of(DIMENSION, new Position(-1, 1, 1));
    assertEquals(Set.of(THIRD), select(heads, negative).ids());
  }

  @Test
  void followsHiddenUnitMembersAndSupportsFromEitherEnd() {
    var heads =
        List.of(apply(THIRD, R, Q), apply(SECOND, Q, P, FAR), apply(FIRST, P), apply(FOURTH, FAR));
    var expected =
        new HistorySelection(
            Set.of(FIRST, SECOND, THIRD, FOURTH), Set.of(P.path(), Q.path(), R.path(), FAR.path()));
    assertEquals(expected, select(heads, P));
    assertEquals(expected, select(heads, R));
    assertEquals(expected, select(heads, FAR));
  }

  @Test
  void anEmptyIndexOnlyChangeNeedsAnExplicitReasonToReadIt() {
    var empty = head(FIRST, HistoryHead.Kind.APPLY, true, List.of(), List.of());
    var heads = List.of(empty, apply(SECOND, P));
    assertEquals(Set.of(SECOND), select(heads, P).ids());
    var required = HistorySelection.select(heads, List.of(), List.of(), Set.of(), Set.of(FIRST));
    assertEquals(new HistorySelection(Set.of(FIRST), Set.of()), required);
  }

  @Test
  void followsBothAcceptancePointersAndReachesEarlierEvidence() {
    var first = IndexAcceptance.id(1);
    var second = IndexAcceptance.id(2);
    var heads =
        List.of(
            apply(FIRST, P),
            apply(SECOND, FAR),
            head(first, HistoryHead.Kind.ACCEPTANCE, true, List.of(P.path()), List.of()),
            head(second, HistoryHead.Kind.ACCEPTANCE, true, List.of(Q.path()), List.of()),
            apply(THIRD, Q));
    var acceptances = List.of(acceptance(SECOND), acceptance(SECOND));
    var expected =
        new HistorySelection(
            Set.of(FIRST, SECOND, THIRD, first, second), Set.of(P.path(), Q.path(), FAR.path()));
    for (var seed : List.of(P, FAR)) {
      assertEquals(
          expected, HistorySelection.select(heads, List.of(), acceptances, Set.of(seed), Set.of()));
    }
  }

  @Test
  void linksACompleteInverseAndTargetEvenWhenNeitherChunkSurvives() {
    var inverse = head(SECOND, HistoryHead.Kind.ROLLBACK, true, List.of(Q.path()), List.of());
    var heads = List.of(apply(FIRST, P), inverse, apply(THIRD, FAR));
    var receipts = List.of(inverse(SECOND, FIRST, new StoredReceipt.Status.Done(Optional.empty())));
    var expected = new HistorySelection(Set.of(FIRST, SECOND), Set.of(P.path(), Q.path()));
    for (var seed : List.of(P, Q)) {
      assertEquals(
          expected, HistorySelection.select(heads, receipts, List.of(), Set.of(seed), Set.of()));
    }
    assertEquals(
        Set.of(THIRD),
        HistorySelection.select(heads, receipts, List.of(), Set.of(FAR), Set.of()).ids());
  }

  @Test
  void anIncompleteInverseReachesTheWholeTargetAndItsReleaseHistoryWithoutASeed() {
    var inverse = head(THIRD, HistoryHead.Kind.ROLLBACK, false, List.of(P.path()), List.of());
    var target =
        head(SECOND, HistoryHead.Kind.APPLY, true, List.of(P.path(), Q.path()), List.of(P.path()));
    var heads = List.of(apply(FIRST, Q), target, inverse, apply(FOURTH, FAR));
    var receipts = List.of(inverse(THIRD, SECOND, new StoredReceipt.Status.Done(Optional.empty())));
    assertEquals(
        new HistorySelection(Set.of(FIRST, SECOND, THIRD), Set.of(P.path(), Q.path())),
        HistorySelection.select(heads, receipts, List.of(), Set.of(), Set.of()));
  }

  @Test
  void verifiesFailedProposalsAndTheTargetOfAFailedInverseWithoutHeads() {
    var failed = new StoredReceipt.Status.FailedUnanswered();
    var proposal =
        new StoredReceipt(
            THIRD,
            new StoredReceipt.Kind.Apply(List.of()),
            "plan",
            "server",
            new StoredReceipt.Request.Unsent(DIMENSION),
            failed,
            Optional.empty());
    var receipts = List.of(proposal, inverse(FOURTH, FIRST, failed));
    var heads = List.of(apply(FIRST, P), apply(SECOND, FAR));
    assertEquals(
        new HistorySelection(Set.of(FIRST, THIRD, FOURTH), Set.of(P.path())),
        HistorySelection.select(heads, receipts, List.of(), Set.of(), Set.of()));
  }

  private static HistorySelection select(List<HistoryHead> heads, Chunk seed) {
    return HistorySelection.select(heads, List.of(), List.of(), Set.of(seed), Set.of());
  }

  private static HistoryHead apply(String id, Chunk chunk, Chunk... dependencies) {
    return new HistoryHead(
        "hall",
        id,
        HistoryHead.Kind.APPLY,
        chunk.dimension(),
        true,
        List.of(chunk.path()),
        List.of(dependencies).stream().map(Chunk::path).toList(),
        Map.of(),
        BODY,
        Optional.of(BODY),
        Optional.empty());
  }

  private static HistoryHead head(
      String id,
      HistoryHead.Kind kind,
      boolean complete,
      List<String> chunks,
      List<String> dependencies) {
    return new HistoryHead(
        "hall",
        id,
        kind,
        DIMENSION,
        complete,
        chunks,
        dependencies,
        Map.of(),
        BODY,
        Optional.empty(),
        Optional.empty());
  }

  private static IndexAcceptance acceptance(String pointer) {
    return new IndexAcceptance(BODY.text(), DIMENSION, pointer, List.of(), BODY.text(), 1);
  }

  private static StoredReceipt inverse(String id, String target, StoredReceipt.Status status) {
    return new StoredReceipt(
        id,
        new StoredReceipt.Kind.Rollback(target, List.of()),
        "plan",
        "server",
        new StoredReceipt.Request.Sent("plan:" + id, 1, 1, BODY.text()),
        status,
        Optional.empty());
  }
}
