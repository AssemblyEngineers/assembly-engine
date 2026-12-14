package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.junit.jupiter.api.Test;

/// Pins how a query is checked against an operation's parameters: a missing, unknown or repeated
/// parameter, or one that fails its schema, is a 400 `invalid_members` that names each such
/// parameter once.
class QueryTest {
  private static boolean anything(String value) {
    return true;
  }

  private static boolean digits(String value) {
    return value.matches("[0-9]+");
  }

  private static Map<String, Predicate<String>> schema(String... names) {
    var schema = new LinkedHashMap<String, Predicate<String>>();
    for (String name : names) {
      schema.put(name, QueryTest::anything);
    }
    return schema;
  }

  private static Refusal refusalOf(Reply reply) {
    assertEquals(400, reply.status());
    return Fixtures.refusal(reply, Route.SNAPSHOT);
  }

  @Test
  void aQueryThatNamesEachParameterOnceAndMatchesIsAccepted() {
    Query query = Query.parse("a=1&b=2");

    assertTrue(query.mismatch(schema("a", "b")).isEmpty());
    assertEquals("2", query.value("b"));
  }

  @Test
  void aRepeatedParameterIsRefusedAndListedOnceWhateverItsValues() {
    // The second `a` carries the same value as the first and the third a different one: each
    // repetition is the fault, not the value.
    Query query = Query.parse("a=1&b=2&a=1&a=3");

    Refusal refusal = refusalOf(query.mismatch(schema("a", "b")).orElseThrow());

    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Parameter("a")), refusal.places());
    assertEquals("A parameter is named more than once.", refusal.message());
  }

  @Test
  void aMissingParameterIsRefusedAndNamedInTheOrderTheOperationListsIt() {
    Query query = Query.parse("b=2");

    Refusal refusal = refusalOf(query.mismatch(schema("a", "b", "c")).orElseThrow());

    assertEquals(RefusalCode.INVALID_MEMBERS, refusal.code());
    assertEquals(List.of(new Place.Parameter("a"), new Place.Parameter("c")), refusal.places());
    assertEquals("A required parameter is missing.", refusal.message());
  }

  @Test
  void anEmptyQueryMissesEveryParameter() {
    Refusal refusal = refusalOf(Query.parse("").mismatch(schema("a", "b")).orElseThrow());

    assertEquals(List.of(new Place.Parameter("a"), new Place.Parameter("b")), refusal.places());
  }

  @Test
  void aParameterThatFailsItsSchemaIsRefusedNotMissing() {
    var schema = schema("a");
    schema.put("n", QueryTest::digits);

    Refusal refusal = refusalOf(Query.parse("a=1&n=x").mismatch(schema).orElseThrow());

    assertEquals(List.of(new Place.Parameter("n")), refusal.places());
    assertEquals("A parameter does not match its schema.", refusal.message());
  }

  @Test
  void aRepeatedParameterPrecedesASchemaFailureInItsRepeatedValue() {
    var schema = schema("a");
    schema.put("a", QueryTest::digits);

    Refusal refusal = refusalOf(Query.parse("a=1&a=x").mismatch(schema).orElseThrow());

    assertEquals(List.of(new Place.Parameter("a")), refusal.places());
    assertEquals("A parameter is named more than once.", refusal.message());
  }

  @Test
  void anUnknownParameterIsRefusedAndNamed() {
    Refusal refusal = refusalOf(Query.parse("a=1&z=9").mismatch(schema("a")).orElseThrow());

    assertEquals(List.of(new Place.Parameter("z")), refusal.places());
    assertEquals("The operation takes no such parameter.", refusal.message());
  }

  @Test
  void namedFailuresPrecedeMissingParametersAndKeepTheFirstMessage() {
    var schema = schema("a", "b", "c");
    schema.put("a", QueryTest::digits);
    schema.put("b", QueryTest::digits);

    Refusal refusal = refusalOf(Query.parse("z=0&a=x&a=1&b=y").mismatch(schema).orElseThrow());

    assertEquals(
        List.of(
            new Place.Parameter("z"),
            new Place.Parameter("a"),
            new Place.Parameter("b"),
            new Place.Parameter("c")),
        refusal.places());
    assertEquals("The operation takes no such parameter.", refusal.message());
  }
}
