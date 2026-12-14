package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests validation of full-text synchronization parameters before state changes.
class SyncParametersTest {
  @Test
  void acceptsOpenAndFullReplacementWithUnknownMembers() {
    JsonValue open =
        value(
            "{\"textDocument\":{\"uri\":\"file:///site/a.ae\",\"languageId\":\"ae\",\"version\":-1,\"text\":\"one\",\"extra\":true}}");
    JsonValue change =
        value(
            "{\"textDocument\":{\"uri\":\"file:///site/a.ae\",\"version\":2},\"contentChanges\":[{\"text\":\"two\",\"extra\":true}]}");

    assertEquals(
        new SyncParameters.Text("file:///site/a.ae", -1, "one"),
        SyncParameters.open(open).orElseThrow());
    assertEquals(
        new SyncParameters.Text("file:///site/a.ae", 2, "two"),
        SyncParameters.change(change).orElseThrow());
  }

  @Test
  void refusesIncrementalMultipleAndOutOfRangeChanges() {
    JsonValue incremental =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\",\"version\":2},\"contentChanges\":[{\"range\":{},\"text\":\"x\"}]}");
    JsonValue multiple =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\",\"version\":2},\"contentChanges\":[{\"text\":\"x\"},{\"text\":\"y\"}]}");
    JsonValue tooLarge =
        value(
            "{\"textDocument\":{\"uri\":\"file:///a.ae\",\"version\":2147483648},\"contentChanges\":[{\"text\":\"x\"}]}");

    assertTrue(SyncParameters.change(incremental).isEmpty());
    assertTrue(SyncParameters.change(multiple).isEmpty());
    assertTrue(SyncParameters.change(tooLarge).isEmpty());
  }

  @Test
  void validatesOptionalSaveTextWithoutUsingIt() {
    JsonValue save = value("{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"text\":\"disk text\"}");
    JsonValue invalid = value("{\"textDocument\":{\"uri\":\"file:///a.ae\"},\"text\":7}");

    assertEquals("file:///a.ae", SyncParameters.save(save).orElseThrow());
    assertTrue(SyncParameters.save(invalid).isEmpty());
  }

  private static JsonValue value(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }
}
