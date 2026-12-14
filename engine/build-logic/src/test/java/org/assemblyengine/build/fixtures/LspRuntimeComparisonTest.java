package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Exercises exact message comparison against omissions and changed values.
class LspRuntimeComparisonTest {
  @Test
  void acceptsEquivalentMemberOrder() {
    assertDoesNotThrow(
        () -> LspRuntimeComparison.requireEqual("{\"a\":1,\"b\":2}", "{\"b\":2,\"a\":1}"));
  }

  @Test
  void rejectsChangedOrMissingResults() {
    String expected =
        """
        {"id":2,"result":{"versions":{"floor.ae":3},"stale":false,
         "runs":[{"x":0,"y":0,"z":0,"length":2}]}}
        """;
    for (String actual :
        new String[] {
          expected.replace("\"length\":2", "\"length\":1"),
          expected.replace("\"floor.ae\":3", "\"floor.ae\":2"),
          expected.replace("\"stale\":false", "\"stale\":true"),
          expected.replace("\"runs\":[{\"x\":0,\"y\":0,\"z\":0,\"length\":2}]", "\"runs\":[]"),
          "{\"id\":2}",
          "{\"id\":2,\"result\":{},\"unexpected\":true}"
        }) {
      assertThrows(IOException.class, () -> LspRuntimeComparison.requireEqual(expected, actual));
    }
  }

  @Test
  void rejectsWrongDiagnosticsAndNonUniqueOrTrailingJson() {
    String expected =
        "{\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"diagnostics\":[{\"code\":\"AE1001\"}]}}";
    for (String actual :
        new String[] {
          expected.replace("AE1001", "AE1002"),
          expected.replace("[{\"code\":\"AE1001\"}]", "[]"),
          expected + " {}",
          "{\"id\":1,\"id\":2}"
        }) {
      assertThrows(IOException.class, () -> LspRuntimeComparison.requireEqual(expected, actual));
    }
  }

  @Test
  void allowsResponsesToReorderButKeepsNotificationsOrdered() {
    String first = "{\"id\":1,\"result\":{}}";
    String second = "{\"id\":2,\"result\":null}";
    String a = "{\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\"a\"}}";
    String b = "{\"method\":\"textDocument/publishDiagnostics\",\"params\":{\"uri\":\"b\"}}";
    var expected = List.of(first, a, second, b);
    assertDoesNotThrow(
        () -> LspRuntimeComparison.requireTurn(expected, List.of(second, a, first, b)));
    assertThrows(
        IOException.class,
        () -> LspRuntimeComparison.requireTurn(expected, List.of(first, b, second, a)));
    assertThrows(
        IOException.class,
        () -> LspRuntimeComparison.requireTurn(expected, List.of(first, a, first, b)));
    assertThrows(
        IOException.class,
        () -> LspRuntimeComparison.requireTurn(expected, List.of(first, a, second)));
  }
}
