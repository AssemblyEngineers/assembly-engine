package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.parallel.Isolated;

/// Pins the error body and the codes of the sync protocol: each refusal code with its status, the
/// codes each route answers with, the answer to a body that is not canonical JSON, and that a
/// refusal's message holds nothing of the body it refuses.
@Isolated
class RefusalTest {
  // The codes of the RefusalCode schema in the order the contract lists them, with the status of
  // the response that lists each.
  private static final Map<String, Integer> CODES =
      Map.ofEntries(
          Map.entry("unauthorized", 401),
          Map.entry("invalid_json", 400),
          Map.entry("invalid_members", 400),
          Map.entry("transaction_unknown", 404),
          Map.entry("inverse_unavailable", 409),
          Map.entry("transaction_active", 409),
          Map.entry("key_used", 409),
          Map.entry("body_too_large", 413),
          Map.entry("too_many_cells", 422),
          Map.entry("too_many_chunks", 422),
          Map.entry("unknown_dimension", 422),
          Map.entry("request_expired", 422),
          Map.entry("invalid_cells", 422),
          Map.entry("protected", 422),
          Map.entry("scratch_region", 422),
          Map.entry("chunk_unavailable", 422),
          Map.entry("stale_version", 409),
          Map.entry("no_scratch_box", 422),
          Map.entry("outside_scratch_box", 422),
          Map.entry("not_fidelity", 422),
          Map.entry("not_awaiting_cleanup", 409),
          Map.entry("fault", 500));

  private static final List<String> ANYWHERE =
      List.of("unauthorized", "invalid_json", "invalid_members", "fault");
  private static final List<String> CREATE_ONLY =
      List.of(
          "transaction_active",
          "key_used",
          "body_too_large",
          "too_many_cells",
          "request_expired",
          "invalid_cells",
          "protected",
          "scratch_region",
          "no_scratch_box",
          "outside_scratch_box",
          "chunk_unavailable");

  @Test
  void everyCodeIsNamedAsTheContractNamesItWithItsStatus() {
    var names = new ArrayList<String>();
    for (RefusalCode code : RefusalCode.values()) {
      names.add(Node.wireName(code));
      assertEquals(CODES.get(Node.wireName(code)), code.status(), code.name());
    }

    assertEquals(CODES.keySet(), Set.copyOf(names));
    assertEquals(CODES.size(), names.size());
  }

  @Test
  void everyFailureCodeIsNamedAsTheContractNamesIt() {
    var names = new ArrayList<String>();
    for (FailureCode code : FailureCode.values()) {
      names.add(Node.wireName(code));
    }

    assertEquals(
        List.of(
            "expectation_failed",
            "no_safe_position",
            "chunk_unavailable",
            "neighbor_unavailable",
            "support_removed",
            "durability_stalled",
            "stopped",
            "fault"),
        names);
  }

  @Test
  void everyChunkStatusIsNamedAsTheContractNamesIt() {
    var names = new ArrayList<String>();
    for (ChunkStatus status : ChunkStatus.values()) {
      names.add(Node.wireName(status));
    }

    assertEquals(List.of("ungenerated", "unreadable", "unsafe"), names);
  }

  // The code of a refusal is one the response of its route lists.
  @TestFactory
  Stream<DynamicTest> aRouteAnswersWithTheCodesItsResponsesList() {
    return Stream.of(Route.values())
        .map(route ->
            dynamicTest(
                route.name(),
                () -> {
                  for (String code : CODES.keySet()) {
                    boolean listed = listed(route, code);
                    String body = Bodies.REFUSAL.replace("protected", code);

                    Parsed<Refusal> parsed = Refusal.read(Bodies.bytes(body), route);

                    assertEquals(listed, parsed instanceof Parsed.Accepted, route + " and " + code);
                  }
                }));
  }

  private static boolean listed(Route route, String code) {
    return switch (route) {
      case INFO, REGISTRY -> ANYWHERE.contains(code);
      case SNAPSHOT ->
          ANYWHERE.contains(code)
              || code.equals("too_many_chunks")
              || code.equals("unknown_dimension");
      case SNAPSHOT_STREAM ->
          ANYWHERE.contains(code)
              || code.equals("body_too_large")
              || code.equals("too_many_chunks")
              || code.equals("unknown_dimension");
      case PUT_PROTECTIONS ->
          ANYWHERE.contains(code)
              || code.equals("body_too_large")
              || code.equals("transaction_active")
              || code.equals("stale_version")
              || code.equals("unknown_dimension");
      case CREATE_TRANSACTION ->
          ANYWHERE.contains(code)
              || CREATE_ONLY.contains(code)
              || code.equals("too_many_chunks")
              || code.equals("unknown_dimension");
      case GET_TRANSACTION ->
          ANYWHERE.contains(code)
              || code.equals("transaction_unknown")
              || code.equals("inverse_unavailable");
      case RESTORE_TRANSACTION ->
          ANYWHERE.contains(code)
              || code.equals("transaction_unknown")
              || code.equals("not_fidelity")
              || code.equals("not_awaiting_cleanup");
    };
  }

  @Test
  void aRefusalIsWrittenAsCanonicalJson() {
    var refusal =
        new Refusal(
            RefusalCode.PROTECTED,
            "Cells lie in a protection.",
            List.of(new Place.AtCell(new Position(1, 64, 2))),
            0);

    assertArrayEquals(Bodies.bytes(Bodies.REFUSAL), refusal.toBytes());
  }

  @Test
  void aPlaceIsWrittenWithTheOneMemberThatNamesItsKind() {
    var refusal =
        new Refusal(
            RefusalCode.INVALID_MEMBERS,
            "A member does not match the schema.",
            List.of(
                new Place.AtCell(new Position(1, 2, 3)),
                new Place.InChunk(new ChunkPos(4, -5)),
                new Place.Member("/units/0"),
                new Place.Parameter("count_x")),
            0);

    String written = new String(refusal.toBytes(), StandardCharsets.UTF_8);

    assertTrue(
        written.contains(
            "\"places\":[{\"cell\":[1,2,3]},{\"chunk\":[4,-5]},{\"member\":\"/units/0\"},{\"parameter\":\"count_x\"}]"),
        written);
  }

  // A body that is not canonical JSON gets 400 invalid_json, with no place.
  @TestFactory
  Stream<DynamicTest> aBodyThatIsNotCanonicalJsonIsRefusedAsInvalidJson() {
    byte[] valid = Bodies.bytes(Bodies.REQUEST);
    List<Map.Entry<String, byte[]>> bodies =
        List.of(
            Map.entry("a final newline", Bodies.bytes(Bodies.REQUEST + "\n")),
            Map.entry("a leading space", Bodies.bytes(" " + Bodies.REQUEST)),
            Map.entry(
                "a byte order mark",
                concat(new byte[] {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF}, valid)),
            Map.entry("no bytes", new byte[0]),
            Map.entry("a second copy", concat(valid, valid)),
            Map.entry("a cut body", Arrays.copyOf(valid, valid.length / 2)),
            Map.entry(
                "a space after a colon",
                Bodies.bytes(Bodies.REQUEST.replace("\"key\":", "\"key\": "))),
            Map.entry(
                "members out of order", Bodies.bytes("{\"key\":\"a\",\"dimension\":\"a:b\"}")),
            Map.entry("a repeated key", Bodies.bytes("{\"key\":\"a\",\"key\":\"a\"}")),
            Map.entry("a fraction", Bodies.bytes(Bodies.REQUEST.replace("100", "100.0"))),
            Map.entry("an invalid UTF-8 byte", concat(new byte[] {(byte) 0xFF}, valid)));
    return bodies.stream()
        .map(body ->
            dynamicTest(
                body.getKey(),
                () -> {
                  Parsed<TransactionRequest> parsed = TransactionRequest.read(body.getValue());

                  Refusal refusal = assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
                  assertEquals(RefusalCode.INVALID_JSON, refusal.code());
                  assertEquals(List.of(), refusal.places());
                  assertEquals(0, refusal.unlisted());
                }));
  }

  // The message says which rule a member breaks and quotes nothing of the body, so a
  // coordinate in the body never reaches it. The place is where the member is.
  @Test
  void aMessageQuotesNothingOfTheBody() {
    String body =
        Bodies.REQUEST
            .replace("[1,64,2]", "[123456,-987654,5]")
            .replace("\"key\":\"site-a:apply:0001\"", "\"key\":\"secret key\"");

    Parsed<TransactionRequest> parsed = TransactionRequest.read(Bodies.bytes(body));

    Refusal refusal = assertInstanceOf(Parsed.Invalid.class, parsed).refusal();
    assertFalse(refusal.message().contains("123456"), refusal.message());
    assertFalse(refusal.message().contains("987654"), refusal.message());
    assertFalse(refusal.message().contains("secret"), refusal.message());
    assertEquals(List.of(new Place.Member("/key")), refusal.places());
  }

  // The names on the wire come from the constant's name in lowercase, which in some locales is not
  // ASCII for an I (Turkish). Locale.ROOT makes them the same everywhere.
  @Test
  void bytesDoNotDependOnTheDefaultLocale() {
    Locale saved = Locale.getDefault();
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"));
      var refusal =
          new Refusal(RefusalCode.INVALID_JSON, "The body is not canonical JSON.", List.of(), 0);

      String written = new String(refusal.toBytes(), StandardCharsets.UTF_8);

      assertTrue(written.startsWith("{\"code\":\"invalid_json\""), written);
    } finally {
      Locale.setDefault(saved);
    }
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] both = Arrays.copyOf(first, first.length + second.length);
    System.arraycopy(second, 0, both, first.length, second.length);
    return both;
  }
}
