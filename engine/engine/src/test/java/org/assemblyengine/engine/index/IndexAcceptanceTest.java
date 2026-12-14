package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;

/// Pins how an acceptance file is read from its JSON: the members it must have, and the order the
/// reader takes them in, since the first member that is wrong is the one a refusal names.
class IndexAcceptanceTest {
  private static final String RECEIPT = "r-000000000001";
  private static final String PRINT = "sha256:" + "0".repeat(64);
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String BAD = "\"X\"";

  /// The members of one record an acceptance holds, each as JSON text.
  private record Retired(
      String at,
      String coOwners,
      String element,
      String expected,
      String found,
      String role,
      String since) {
    static final Retired GOOD =
        new Retired(
            "[1,2,3]", "[\"b\"]", "\"a\"", STONE, STONE, "\"core:base\"", "\"" + RECEIPT + "\"");

    // The record as canonical JSON, which has the members in code point order of their names.
    String json() {
      return ("{\"at\":%s,\"co_owners\":%s,\"element\":%s,\"expected\":%s,\"found\":%s,"
              + "\"role\":%s,\"since\":%s}")
          .formatted(at, coOwners, element, expected, found, role, since);
    }
  }

  /// The members of an acceptance file, each as JSON text.
  private record Document(
      String after,
      String dimension,
      String receipt,
      String records,
      String snapshot,
      String tick) {
    static final Document GOOD =
        new Document(
            "\"" + PRINT + "\"",
            "\"minecraft:overworld\"",
            "\"" + RECEIPT + "\"",
            "[" + Retired.GOOD.json() + "]",
            "\"" + PRINT + "\"",
            "7");

    String json() {
      return ("{\"after\":%s,\"dimension\":%s,\"receipt\":%s,\"records\":%s,\"snapshot\":%s,"
              + "\"tick\":%s}")
          .formatted(after, dimension, receipt, records, snapshot, tick);
    }
  }

  private static JsonValue value(String json) {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);

    return assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes)).value();
  }

  private static String reasonOf(String json) {
    JsonValue value = value(json);

    return assertThrows(Abort.class, () -> IndexAcceptance.parse(tree(value))).refusal().reason();
  }

  private static Tree tree(JsonValue value) {
    return Tree.of(value, Cause.INVALID_MEMBERS, "", "index/accepted/a-000000000001.json");
  }

  private static String reasonOfRecord(Retired retired) {
    var document = Document.GOOD;

    return reasonOf(
        new Document(
                document.after(),
                document.dimension(),
                document.receipt(),
                "[" + retired.json() + "]",
                document.snapshot(),
                document.tick())
            .json());
  }

  @Test
  void readsTheMembersOfAnAcceptanceFileAndWritesThemBack() {
    var acceptance = IndexAcceptance.parse(tree(value(Document.GOOD.json())));

    var stone = new Content.Plain("minecraft:stone", Map.of());
    var retired =
        new IndexAcceptance.Accepted(
            new Position(1, 2, 3), List.of("b"), "a", stone, stone, "core:base", RECEIPT);

    assertEquals(
        new IndexAcceptance(PRINT, "minecraft:overworld", RECEIPT, List.of(retired), PRINT, 7),
        acceptance);
    assertArrayEquals(Document.GOOD.json().getBytes(StandardCharsets.UTF_8), acceptance.bytes());
  }

  @Test
  void keepsTheContextOfTheFirstRefusal() {
    Abort abort =
        assertThrows(
            Abort.class,
            () ->
                IndexAcceptance.parse(
                    Tree.of(
                        value(new Document(BAD, BAD, BAD, "[]", BAD, BAD).json()),
                        Cause.INVALID_MEMBERS,
                        "the acceptance file",
                        "index/accepted/a-000000000001.json")));

    Refusal refusal = abort.refusal();
    assertEquals(Cause.INVALID_MEMBERS, refusal.cause());
    assertEquals("the acceptance file /records must hold at least 1 elements", refusal.reason());
    assertEquals(Optional.of("index/accepted/a-000000000001.json"), refusal.file());
  }

  @Test
  void readsTheRecordsBeforeAnyOtherMemberThenTheOthersInTheOrderOfTheirNames() {
    String badRecords = "[" + Retired.GOOD.json().replace("\"a\"", BAD) + "]";
    String goodRecords = Document.GOOD.records();
    String after = BAD;
    String dimension = BAD;
    String receipt = BAD;
    String snapshot = BAD;
    String tick = BAD;

    assertEquals(
        "/records/0/element must be an element name",
        reasonOf(new Document(after, dimension, receipt, badRecords, snapshot, tick).json()));

    assertEquals(
        "/after must be a fingerprint",
        reasonOf(new Document(after, dimension, receipt, goodRecords, snapshot, tick).json()));

    after = Document.GOOD.after();

    assertEquals(
        "/dimension must be a resource location of at most 256 characters",
        reasonOf(new Document(after, dimension, receipt, goodRecords, snapshot, tick).json()));

    dimension = Document.GOOD.dimension();

    assertEquals(
        "/receipt must be a receipt id",
        reasonOf(new Document(after, dimension, receipt, goodRecords, snapshot, tick).json()));

    receipt = Document.GOOD.receipt();

    assertEquals(
        "/snapshot must be a fingerprint",
        reasonOf(new Document(after, dimension, receipt, goodRecords, snapshot, tick).json()));

    snapshot = Document.GOOD.snapshot();

    assertEquals(
        "/tick must be an integer",
        reasonOf(new Document(after, dimension, receipt, goodRecords, snapshot, tick).json()));
  }

  @Test
  void refusesAnAcceptanceThatRetiredNoRecord() {
    var document = Document.GOOD;
    var none =
        new Document(
            document.after(),
            document.dimension(),
            document.receipt(),
            "[]",
            document.snapshot(),
            document.tick());

    assertEquals("/records must hold at least 1 elements", reasonOf(none.json()));
  }

  @Test
  void readsARecordsCoOwnersThenItsCellThenItsElementThenWhatItExpectedAndFound() {
    var good = Retired.GOOD;
    var badCoOwners = new Retired("[1,2]", "[" + BAD + "]", BAD, "{}", "{}", BAD, BAD);
    var badAt = new Retired("[1,2]", good.coOwners(), BAD, "{}", "{}", BAD, BAD);
    var badElement = new Retired(good.at(), good.coOwners(), BAD, "{}", "{}", BAD, BAD);
    var badExpected = new Retired(good.at(), good.coOwners(), good.element(), "{}", "{}", BAD, BAD);
    var badFound = new Retired(good.at(), good.coOwners(), good.element(), STONE, "{}", BAD, BAD);
    var badRole =
        new Retired(good.at(), good.coOwners(), good.element(), STONE, STONE, BAD, "\"x\"");
    var badSince =
        new Retired(good.at(), good.coOwners(), good.element(), STONE, STONE, good.role(), BAD);

    assertEquals("/records/0/co_owners/0 must be an element name", reasonOfRecord(badCoOwners));
    assertEquals("/records/0/at must be a position of three integers", reasonOfRecord(badAt));
    assertEquals("/records/0/element must be an element name", reasonOfRecord(badElement));
    assertEquals("/records/0/expected must have the member block", reasonOfRecord(badExpected));
    assertEquals("/records/0/found must have the member block", reasonOfRecord(badFound));
    assertEquals(
        "/records/0/role must be a resource location of at most 256 characters",
        reasonOfRecord(badRole));
    assertEquals("/records/0/since must be a receipt id", reasonOfRecord(badSince));
  }

  @Test
  void checksTheMembersOfARecordBeforeReadingAnyOfThem() {
    var document = Document.GOOD;
    String extra = Retired.GOOD.json().replace("\"found\"", "\"extra\":1,\"found\"");
    var withExtra =
        new Document(
            document.after(),
            document.dimension(),
            document.receipt(),
            "[" + extra + "]",
            document.snapshot(),
            document.tick());

    assertEquals("/records/0/extra is not a member of its object", reasonOf(withExtra.json()));
  }
}
