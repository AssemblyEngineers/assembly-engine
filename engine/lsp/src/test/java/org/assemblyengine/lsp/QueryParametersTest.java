package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorQuery.Declaration;
import org.assemblyengine.lsp.SourcePositions.Position;
import org.junit.jupiter.api.Test;

/// Tests validation of editor and cell request parameters.
class QueryParametersTest {
  @Test
  void printAcceptsUnknownTargetMembersButKeepsKnownFormsDistinct() {
    String element = "{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4}}";
    String extendedElement =
        "{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4,\"future\":true},\"future\":1}";
    assertTrue(printTarget(element).isPresent());
    assertTrue(printTarget("{\"group\":\"g\"}").isPresent());
    assertEquals(printTarget(element), printTarget(extendedElement));
    assertEquals(printTarget("{\"group\":\"g\"}"), printTarget("{\"group\":\"g\",\"future\":1}"));
    assertTrue(printTarget("{\"group\":\"g\",\"start\":null}").isEmpty());
    assertTrue(
        printTarget("{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4},\"group\":null}")
            .isEmpty());
  }

  private static Optional<QueryParameters.PrintRequest> printTarget(String target) {
    return QueryParameters.print(
        value("{\"target\":" + target + ",\"member\":\"x\",\"value\":null}"));
  }

  @Test
  void batchPrintNeedsOnlyAGroupAndANonemptyMapOfNonNullValues() {
    String group = "{\"target\":{\"group\":\"g\"},";
    String element = "{\"target\":{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":0}},";
    assertTrue(QueryParameters.print(value(group + "\"members\":{\"x\":1,\"y\":2}}")).isPresent());
    assertTrue(QueryParameters.print(value(group + "\"members\":{}}")).isEmpty());
    assertTrue(QueryParameters.print(value(group + "\"members\":{\"x\":null}}")).isEmpty());
    assertTrue(
        QueryParameters.print(value(group + "\"members\":{\"x\":1},\"member\":\"x\"}")).isEmpty());
    assertTrue(QueryParameters.print(value(element + "\"members\":{\"x\":1}}")).isEmpty());
  }

  @Test
  void validatesMembersAndSettingsParameters() {
    var identity = value("{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4},\"extra\":1}");
    assertEquals(
        new QueryParameters.Members("a.ae", new Position(0, 4), Optional.empty()),
        QueryParameters.members(identity).orElseThrow());
    assertTrue(QueryParameters.members(value("{\"path\":\"a.ae\"}")).isEmpty());
    assertTrue(
        QueryParameters.members(
                value(
                    "{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":0},\"snapshot\":null}"))
            .isEmpty());
    assertEquals(
        new QueryParameters.Settings(Optional.of("abc"), false, false),
        QueryParameters.settings(value("{\"snapshot\":\"abc\"}")).orElseThrow());
    assertEquals(
        new QueryParameters.Settings(Optional.empty(), true, false),
        QueryParameters.settings(value("{\"effective\":true}")).orElseThrow());
    assertEquals(
        new QueryParameters.Settings(Optional.of("abc"), false, false),
        QueryParameters.settings(value("{\"effective\":false,\"snapshot\":\"abc\"}"))
            .orElseThrow());
    assertTrue(QueryParameters.settings(value("{\"group\":\"x\"}")).isEmpty());
    assertTrue(QueryParameters.settings(value("{\"snapshot\":null}")).isEmpty());
    assertTrue(QueryParameters.settings(value("{\"effective\":\"true\"}")).isEmpty());
    assertTrue(QueryParameters.settings(value("{\"effective\":null}")).isEmpty());
    assertTrue(QueryParameters.settings(value("[]")).isEmpty());
  }

  @Test
  void settingsProtectionsAreAnIndependentBooleanOptIn() {
    assertEquals(
        new QueryParameters.Settings(Optional.of("abc"), true, true),
        QueryParameters.settings(
                value("{\"snapshot\":\"abc\",\"effective\":true,\"protections\":true}"))
            .orElseThrow());
    assertEquals(
        new QueryParameters.Settings(Optional.empty(), false, false),
        QueryParameters.settings(value("{\"protections\":false}")).orElseThrow());

    for (String invalid : List.of("null", "1", "\"true\"", "[]", "{}")) {
      assertTrue(QueryParameters.settings(value("{\"protections\":" + invalid + "}")).isEmpty());
    }
    assertTrue(
        QueryParameters.settings(value("{\"protections\":true,\"unknown\":false}")).isEmpty());
  }

  @Test
  void snapshotSelectorsDistinguishOmissionStringsAndInvalidValues() {
    String target = "\"target\":{\"group\":\"g\"},\"member\":\"x\",\"value\":null";
    assertEquals(
        Optional.empty(),
        QueryParameters.print(value("{" + target + "}")).orElseThrow().snapshot());
    assertEquals(
        Optional.of(""),
        QueryParameters.print(value("{" + target + ",\"snapshot\":\"\"}"))
            .orElseThrow()
            .snapshot());
    for (String invalid : List.of("null", "false", "1", "[]", "{}")) {
      String selector = "\"snapshot\":" + invalid;
      assertTrue(QueryParameters.print(value("{" + target + "," + selector + "}")).isEmpty());
      assertTrue(QueryParameters.settings(value("{" + selector + "}")).isEmpty());
    }
  }

  @Test
  void readsLocationsAndReferenceContext() {
    JsonValue params =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"position\":{\"line\":2,\"character\":3},\"context\":{\"includeDeclaration\":true},\"extra\":1}");

    var located = new QueryParameters.Located("file:///a.ae", new Position(2, 3));
    assertEquals(located, QueryParameters.located(params).orElseThrow());
    assertEquals(
        new QueryParameters.References(located, Declaration.INCLUDE),
        QueryParameters.references(params).orElseThrow());
  }

  @Test
  void refusesMissingOrInvalidPositionsAndOptions() {
    JsonValue negative =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"position\":{\"line\":-1,\"character\":0}}");
    JsonValue missing =
        value("{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"position\":{\"line\":0}}");
    JsonValue options =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"options\":{\"tabSize\":2,\"insertSpaces\":true}}");

    assertTrue(QueryParameters.located(negative).isEmpty());
    assertTrue(QueryParameters.located(missing).isEmpty());
    assertTrue(QueryParameters.references(missing).isEmpty());
    assertEquals("file:///a.ae", QueryParameters.formatting(options).orElseThrow());
  }

  @Test
  void requiresTheSnapshotAndElementIdentity() {
    JsonValue params =
        value("{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4},\"snapshot\":\"abc\"}");
    JsonValue missing = value("{\"path\":\"a.ae\",\"start\":{\"line\":0,\"character\":4}}");

    assertEquals(
        new QueryParameters.ElementCells("a.ae", new Position(0, 4), "abc"),
        QueryParameters.elementCells(params).orElseThrow());
    assertTrue(QueryParameters.elementCells(missing).isEmpty());
  }

  private static JsonValue value(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }
}
