package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Pins the numeric and length bounds of the schemas of the sync protocol at both edges: the value
/// just inside is accepted and the value just outside is refused, with the member named. The
/// fixtures hold one value of each kind, so an off-by-one in a bound is invisible to them.
class BoundsTest {
  private static final String BLOCK = "minecraft:stone";
  private static final Position ORIGIN = new Position(0, 0, 0);

  @Test
  void chunkCoordinatesReachOneMillionEightHundredSeventyFiveThousandEitherWay() {
    assertDoesNotThrow(() -> new ChunkPos(1_875_000, -1_875_000));

    assertRefusedAt("/0", () -> new ChunkPos(1_875_001, 0));
    assertRefusedAt("/1", () -> new ChunkPos(0, -1_875_001));
  }

  @Test
  void aBoxHoldsOneToTwoThousandOneHundredTwelveChunksPerAxis() {
    assertDoesNotThrow(() -> new Snapshot.Area(0, 0, 1, 2112));

    assertRefusedAt("/count_x", () -> new Snapshot.Area(0, 0, 0, 1));
    assertRefusedAt("/count_z", () -> new Snapshot.Area(0, 0, 1, 2113));
  }

  @Test
  void aResourceLocationHoldsAtMostTwoHundredFiftySixCharacters() {
    String longest = "a:" + "b".repeat(254);
    String tooLong = "a:" + "b".repeat(255);

    assertDoesNotThrow(() -> new Box(longest, ORIGIN, ORIGIN));
    assertRefusedAt("/dimension", () -> new Box(tooLong, ORIGIN, ORIGIN));
  }

  @Test
  void aResourceLocationHasLowercaseNamespaceAndPath() {
    assertDoesNotThrow(() -> new Box("a.b-c_d:e_f.g-h/i", ORIGIN, ORIGIN));

    for (String bad : List.of("", "a", ":b", "a:", "A:b", "a:B", "a:b c", "a:b:c", "aé:b")) {
      assertRefusedAt("/dimension", () -> new Box(bad, ORIGIN, ORIGIN));
    }
  }

  @Test
  void aPropertyNameOrValueHoldsAtMostSixtyFourCharacters() {
    String longest = "a".repeat(64);
    String tooLong = "a".repeat(65);

    assertDoesNotThrow(() -> new Content.Plain(BLOCK, Map.of(longest, longest)));
    assertRefusedAt("/properties/" + tooLong, () -> new Content.Plain(BLOCK, Map.of(tooLong, "x")));
    assertRefusedAt("/properties/x", () -> new Content.Plain(BLOCK, Map.of("x", tooLong)));
  }

  @Test
  void aKeyHoldsOneToOneHundredTwentyEightOfTheAllowedCharacters() {
    String longest = "a".repeat(128);

    assertDoesNotThrow(() -> state(longest, 3, 3));
    assertDoesNotThrow(() -> state("Az09._:-", 3, 3));
    for (String bad : List.of("", "a".repeat(129), "a b", "a/b", "aé", "a\n")) {
      assertRefusedAt("/key", () -> state(bad, 3, 3));
    }
  }

  @Test
  void aTransactionCountsOneToTwoMillionCells() {
    assertDoesNotThrow(() -> state("a", 1, 0));
    assertDoesNotThrow(() -> state("a", 2_000_000, 2_000_000));

    assertRefusedAt("/cells", () -> state("a", 0, 0));
    assertRefusedAt("/cells", () -> state("a", 2_000_001, 0));
    assertRefusedAt("/written", () -> state("a", 3, 4));
    assertRefusedAt("/written", () -> state("a", 3, -1));
  }

  @Test
  void aRecordedRequestIsAFingerprint() {
    String digits = "0123456789abcdef".repeat(4);

    assertDoesNotThrow(() -> new TransactionState.Request.Recorded("sha256:" + digits));
    for (String bad :
        List.of(
            "", digits, "sha256:" + digits.toUpperCase(Locale.ROOT), "sha256:" + digits + "0")) {
      assertRefusedAt("/request", () -> new TransactionState.Request.Recorded(bad));
    }
  }

  @Test
  void aTickIsAnyNonNegativeInteger() {
    assertDoesNotThrow(() -> new Progress.Done(0));
    assertDoesNotThrow(() -> new Progress.Done(Long.MAX_VALUE));

    assertRefusedAt("/finished_tick", () -> new Progress.Done(-1));
  }

  @Test
  void aUnitHoldsOneToFourThousandNinetySixCells() {
    assertDoesNotThrow(() -> request(cells(4096)));

    assertRefusedAt("/units/0", () -> request(cells(4097)));
    assertRefusedAt("/units/0", () -> request(cells(0)));
  }

  @Test
  void aReportListsSixtyFourPlacesAndCountsTheRest() {
    assertDoesNotThrow(() -> report(64, 1_000_000));
    assertDoesNotThrow(() -> report(63, 0));

    assertRefusedAt("/unlisted", () -> report(63, 1));
    assertRefusedAt("/places", () -> report(65, 0));
    assertRefusedAt("/unlisted", () -> report(64, -1));
    assertRefusedAt("/message", () -> new Refusal(RefusalCode.FAULT, "", List.of(), 0));
  }

  @Test
  void aPayloadIsBase64WithPaddingOfAnyLength() {
    for (String good : List.of("AAAA", "AA==", "AAA=", "CgAACQAFSXRlbXMAAAAAAAA=", "az09+/AA")) {
      assertDoesNotThrow(() -> new Content.WithPayload(BLOCK, Map.of(), good), good);
    }
    for (String bad : List.of("", "AAA", "AAAAA", "A===", "====", "AA=A", "AA-A", "AA_A", "AA A")) {
      assertRefusedAt("/payload", () -> new Content.WithPayload(BLOCK, Map.of(), bad));
    }
  }

  @Test
  void aPayloadOfSeveralMegabytesIsChecked() {
    String huge = "AAAA".repeat(1_000_000);

    assertDoesNotThrow(() -> new Content.WithPayload(BLOCK, Map.of(), huge));
    assertRefusedAt("/payload", () -> new Content.WithPayload(BLOCK, Map.of(), huge + "A"));
  }

  @Test
  void aPositionHoldsAnySignedSixtyFourBitCoordinates() {
    var extreme = new Position(Long.MIN_VALUE, Long.MAX_VALUE, -1);
    Cell cell =
        new Cell(extreme, new Content.Plain(BLOCK, Map.of()), new Content.Plain(BLOCK, Map.of()));

    TransactionRequest request = request(List.of(cell));
    Parsed<TransactionRequest> read = TransactionRequest.read(request.toBytes());

    assertEquals(new Parsed.Accepted<>(request), read);
  }

  @Test
  void aHeightIsAMultipleOfSixteenFromSixteen() {
    assertDoesNotThrow(() -> new Info.Dimension("a:b", 0, 16));
    assertDoesNotThrow(() -> new Info.Dimension("a:b", -64, 384));

    for (long bad : new long[] {0, 8, 15, 17, 24, -16}) {
      assertRefusedAt("/height", () -> new Info.Dimension("a:b", 0, bad));
    }
  }

  // A mask's names are bounded only by the size of a body, so a check that looks for each predicted
  // name along the whole of `properties` holds the mod for a long time on one request.
  @Test
  @Timeout(5)
  void aMaskOfVeryManyNamesIsCheckedForAnOverlapInOnePass() {
    var owned = new ArrayList<String>();
    var worked = new ArrayList<String>();
    for (int i = 0; i < 200_000; i++) {
      owned.add("p" + i);
      worked.add("w" + i);
    }
    worked.add("p0");

    assertRefusedAt("/predicted/200000", () -> new Mask(owned, List.of(), List.of(), worked));
  }

  private static void assertRefusedAt(String pointer, Runnable construct) {
    Violation violation = assertThrows(Violation.class, construct::run);

    assertEquals(pointer, violation.pointer());
  }

  private static TransactionState state(String key, long cells, long written) {
    return new TransactionState(
        key, new TransactionState.Request.Unrecorded(), cells, written, new Progress.Queued());
  }

  private static Refusal report(int places, long unlisted) {
    var listed = new ArrayList<Place>();
    for (int i = 0; i < places; i++) {
      listed.add(new Place.AtCell(new Position(i, 0, 0)));
    }
    return new Refusal(RefusalCode.PROTECTED, "Cells lie in a protection.", listed, unlisted);
  }

  private static List<Cell> cells(int count) {
    var cells = new ArrayList<Cell>();
    for (int i = 0; i < count; i++) {
      cells.add(
          new Cell(
              new Position(i, 0, 0),
              new Content.Plain(BLOCK, Map.of()),
              new Content.Plain(BLOCK, Map.of())));
    }
    return cells;
  }

  private static TransactionRequest request(List<Cell> unit) {
    return new TransactionRequest("a", "minecraft:overworld", 0, Map.of(), List.of(unit));
  }
}
