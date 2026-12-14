package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Pins that scanning the body of a transaction request, which gives its cells one at a time and
/// holds none, accepts exactly what reading it does and refuses what it refuses with the same code,
/// names the same member when one member is broken, and gives the cells in the request's order.
class RequestScanTest {
  private static final int CASES = 2000;
  private static final long SEED = 7000;
  private static final int BYTE_VALUES = 256;
  private static final int BITS = 8;

  @Test
  void givesTheCellsInOrderAndTheRequestWithoutThem() {
    TransactionRequest request = readable(Bodies.REQUEST);
    var given = new ArrayList<Cell>();

    Parsed<TransactionRequest.Outline> scanned =
        TransactionRequest.scan(request.toBytes(), given::add);

    assertEquals(new Parsed.Accepted<>(request.walk(cell -> {})), scanned);
    assertEquals(request.units().stream().flatMap(List::stream).toList(), given);
    assertEquals(List.of(2, 1), request.walk(cell -> {}).unitSizes());
    assertEquals(3, request.walk(cell -> {}).cellCount());
  }

  // The cells and the outline of any request that is valid.
  @Test
  void givesTheCellsAndTheOutlineOfAnyRequest() {
    for (int i = 0; i < CASES; i++) {
      TransactionRequest request = new ModelGenerator(SEED + i).request();
      var given = new ArrayList<Cell>();

      Parsed<TransactionRequest.Outline> scanned =
          TransactionRequest.scan(request.toBytes(), given::add);

      assertEquals(new Parsed.Accepted<>(request.walk(cell -> {})), scanned, "case " + i);
      assertEquals(request.units().stream().flatMap(List::stream).toList(), given, "case " + i);
      assertEquals(
          new Parsed.Accepted<>(
              new TransactionRequest.Scanned<>(request.walk(cell -> {}), request.cellCount())),
          TransactionRequest.scan(request.toBytes(), 0L, (count, cell) -> count + 1),
          "case " + i);
    }
  }

  // A request with one member broken is refused as reading refuses it, at the
  // member that is broken.
  @TestFactory
  Stream<DynamicTest> refusesABrokenRequestAsReadingDoes() {
    return InvalidBodiesTest.requests().stream()
        .map(broken ->
            dynamicTest(
                broken.name(),
                () -> {
                  byte[] bytes = CanonicalJson.write(broken.body());

                  Parsed<TransactionRequest.Outline> scanned =
                      TransactionRequest.scan(bytes, cell -> {});

                  assertEquals(refusalOf(TransactionRequest.read(bytes)), refusalOf(scanned));
                  assertEquals(
                      refusalOf(scanned),
                      refusalOf(TransactionRequest.scan(bytes, 0, (count, cell) -> count + 1)));
                  assertEquals(
                      List.of(new Place.Member(broken.place())), refusalOf(scanned).places());
                }));
  }

  // When two members break, scanning refuses as reading does, with the same code. The
  // member each names is not pinned, because the two readers may find a different one first.
  @TestFactory
  Stream<DynamicTest> refusesARequestWithTwoBrokenMembersWithTheCodeReadingGives() {
    String text = Bodies.REQUEST;
    return Stream.of(
            twoBreaks(
                "no dimension and an extra member",
                Bodies.without(text, "/dimension"),
                "/zzz",
                "1"),
            twoBreaks(
                "dimension and key are numbers", Bodies.with(text, "/dimension", "5"), "/key", "5"),
            twoBreaks(
                "masks is a number and not_after_tick a string",
                Bodies.with(text, "/masks", "5"),
                "/not_after_tick",
                "\"x\""),
            twoBreaks(
                "units is a number and an extra member",
                Bodies.with(text, "/units", "5"),
                "/zzz",
                "1"),
            twoBreaks(
                "key is a number and an extra member", Bodies.with(text, "/key", "5"), "/zzz", "1"))
        .map(broken ->
            dynamicTest(
                broken.name(),
                () -> {
                  byte[] bytes = CanonicalJson.write(broken.body());

                  Parsed<TransactionRequest.Outline> scanned =
                      TransactionRequest.scan(bytes, cell -> {});

                  assertEquals(RefusalCode.INVALID_MEMBERS, refusalOf(scanned).code());
                  assertEquals(
                      refusalOf(TransactionRequest.read(bytes)).code(), refusalOf(scanned).code());
                }));
  }

  private static TwoBreaks twoBreaks(String name, JsonValue once, String pointer, String value) {
    return new TwoBreaks(name, Bodies.with(once, pointer, value));
  }

  /// A request body with two members broken, and what the case is called.
  private record TwoBreaks(String name, JsonValue body) {}

  // Bytes that are not canonical are refused as such, even when a member that breaks the
  // schema comes before the byte that is not canonical.
  @Test
  void refusesBytesThatAreNotCanonicalBeforeAMemberThatBreaksTheSchema() {
    String broken = Bodies.REQUEST.replace("\"key\":\"site-a:apply:0001\"", "\"key\":1");
    for (String text :
        List.of(
            Bodies.REQUEST + "\n",
            " " + Bodies.REQUEST,
            Bodies.REQUEST.replace("\"dimension\"", "\"dimension\" "),
            Bodies.REQUEST.replace(
                "\"dimension\":\"minecraft:overworld\",\"key\":\"site-a:apply:0001\"",
                "\"key\":\"site-a:apply:0001\",\"dimension\":\"minecraft:overworld\""),
            Bodies.REQUEST.replace("\"not_after_tick\":100", "\"not_after_tick\":100.0"),
            Bodies.REQUEST.replace("\"not_after_tick\":100", "\"not_after_tick\":0100"),
            Bodies.REQUEST.substring(0, Bodies.REQUEST.length() - 2),
            broken + "\n",
            broken.replace("\"units\":[[", "\"units\":[ ["),
            broken.replace("\"at\":[3,64,2]", "\"at\":[3,64,02]"),
            broken.replace("{\"at\":[3,64,2]", "{\"zz\":0,\"at\":[3,64,2]"))) {
      byte[] bytes = Bodies.bytes(text);

      Parsed<TransactionRequest.Outline> scanned = TransactionRequest.scan(bytes, cell -> {});

      assertEquals(refusalOf(TransactionRequest.read(bytes)), refusalOf(scanned), text);
      assertEquals(
          RefusalCode.INVALID_JSON,
          assertInstanceOf(Parsed.Invalid.class, scanned).refusal().code());
    }
  }

  // After a random edit, scanning accepts exactly the bodies that reading
  // accepts, with the same outline, and refuses the others with the same code.
  @Test
  void answersEditedBodiesAsReadingDoes() {
    int refused = 0;
    for (int i = 0; i < CASES; i++) {
      var random = new SplittableRandom(SEED + i);
      byte[] edited = edit(new ModelGenerator(SEED + i).request().toBytes(), random);

      Parsed<TransactionRequest> read = TransactionRequest.read(edited);
      Parsed<TransactionRequest.Outline> scanned = TransactionRequest.scan(edited, cell -> {});

      if (read instanceof Parsed.Accepted<TransactionRequest> accepted) {
        assertEquals(
            new Parsed.Accepted<>(accepted.value().walk(cell -> {})), scanned, "case " + i);
      } else {
        refused++;
        assertEquals(refusalOf(read).code(), refusalOf(scanned).code(), "case " + i);
      }
    }

    assertTrue(refused > CASES / 4, "the edits should be refused often, " + refused + " were");
  }

  private static TransactionRequest readable(String text) {
    if (TransactionRequest.read(Bodies.bytes(text))
        instanceof Parsed.Accepted<TransactionRequest> read) {
      return read.value();
    }
    throw new AssertionError("the test body is not a request: " + text);
  }

  private static Refusal refusalOf(Parsed<?> parsed) {
    return assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
  }

  // One random edit: a flipped bit, a deleted byte, or an inserted byte.
  private static byte[] edit(byte[] bytes, SplittableRandom random) {
    int at = random.nextInt(bytes.length);
    byte[] edited = bytes.clone();

    switch (random.nextInt(3)) {
      case 0 -> edited[at] ^= (byte) (1 << random.nextInt(BITS));
      case 1 -> {
        edited = Arrays.copyOf(bytes, bytes.length - 1);
        System.arraycopy(bytes, at + 1, edited, at, bytes.length - at - 1);
      }
      default -> {
        edited = Arrays.copyOf(bytes, bytes.length + 1);
        System.arraycopy(bytes, at, edited, at + 1, bytes.length - at);
        edited[at] = (byte) random.nextInt(BYTE_VALUES);
      }
    }
    return edited;
  }
}
