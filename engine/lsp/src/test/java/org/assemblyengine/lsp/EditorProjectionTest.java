package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult.Source;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.junit.jupiter.api.Test;

/// Tests the fixed wire shapes of captured editor query results.
class EditorProjectionTest {
  @Test
  void projectsCompletionsAndHoverInUtf16() {
    var projection = projection(Encoding.UTF16);
    var items =
        List.of(
            new EditorQuery.Completion("width", EditorQuery.CompletionKind.MEMBER, "INTEGER"),
            new EditorQuery.Completion("cells", EditorQuery.CompletionKind.BLOCK, "kernel"));

    assertEquals(
        "{\"isIncomplete\":false,\"items\":[{\"detail\":\"kernel\",\"kind\":7,\"label\":\"cells\"},{\"detail\":\"INTEGER\",\"kind\":10,\"label\":\"width\"}]}",
        json(projection.completion(items)));
    var privateUse =
        new EditorQuery.Completion("\uE000", EditorQuery.CompletionKind.BLOCK, "kernel");
    var supplementary =
        new EditorQuery.Completion("\uD800\uDC00", EditorQuery.CompletionKind.BLOCK, "kernel");
    assertEquals(
        "{\"isIncomplete\":false,\"items\":[{\"detail\":\"kernel\",\"kind\":7,\"label\":\"\uE000\"},{\"detail\":\"kernel\",\"kind\":7,\"label\":\"\uD800\uDC00\"}]}",
        json(projection.completion(List.of(supplementary, privateUse, privateUse, supplementary))));
    var doc =
        new EditorQuery.HoverDoc(
            "name: STRING (required)",
            "Takes a `string` in quotes.",
            List.of(new EditorQuery.HoverSection("Members", List.of("`a` (INTEGER)"))),
            Optional.of("cells a {\n}"),
            List.of("A note."),
            List.of("contracts/language.ebnf"));
    var hover = new EditorQuery.Hover(doc, new EditorQuery.Range("a.ae", 2, 3));
    String range =
        "\"range\":{\"end\":{\"character\":1,\"line\":1},\"start\":{\"character\":0,\"line\":1}}";
    assertEquals(
        "{\"contents\":{\"kind\":\"plaintext\",\"value\":\"name: STRING (required)\\n\\nTakes a"
            + " string in quotes.\\n\\nMembers:\\n- a (INTEGER)\\n\\nExample:\\n    cells a {\\n  "
            + "  }\\n\\nA note.\\n\\nSee contracts/language.ebnf.\"},"
            + range
            + "}",
        json(projection.hover(hover, Initialize.Markup.PLAINTEXT)));
    assertEquals(
        "{\"contents\":{\"kind\":\"markdown\",\"value\":\"```ae\\nname: STRING (required)\\n```"
            + "\\n\\nTakes a `string` in quotes.\\n\\nMembers:\\n\\n- `a` (INTEGER)\\n\\nExample:"
            + "\\n\\n```ae\\ncells a {\\n}\\n```\\n\\n_A note._\\n\\nSee"
            + " `contracts/language.ebnf`.\"},"
            + range
            + "}",
        json(projection.hover(hover, Initialize.Markup.MARKDOWN)));
  }

  @Test
  void projectsTheWordOfAChoiceAsAnEnumMember() {
    var projection = projection(Encoding.UTF16);
    var word = new EditorQuery.Completion("tunnel", EditorQuery.CompletionKind.CHOICE, "CHOICE");

    assertEquals(
        "{\"isIncomplete\":false,\"items\":[{\"detail\":\"CHOICE\",\"kind\":20,\"label\":\"tunnel\"}]}",
        json(projection.completion(List.of(word))));
  }

  @Test
  void projectsLocationsSymbolsAndWholeDocumentFormatting() {
    var projection = projection(Encoding.UTF32);
    var range = new EditorQuery.Range("a.ae", 0, 1);

    assertEquals(
        "[{\"range\":{\"end\":{\"character\":1,\"line\":0},\"start\":{\"character\":0,\"line\":0}},\"uri\":\"file:///site/a.ae\"}]",
        json(projection.locations(List.of(range, range))));
    assertEquals(
        "[{\"kind\":19,\"location\":{\"range\":{\"end\":{\"character\":1,\"line\":0},\"start\":{\"character\":0,\"line\":0}},\"uri\":\"file:///site/a.ae\"},\"name\":\"a\"}]",
        json(projection.symbols(List.of(new EditorQuery.Symbol("a", range)))));
    assertEquals(
        "[{\"newText\":\"canonical\",\"range\":{\"end\":{\"character\":1,\"line\":1},\"start\":{\"character\":0,\"line\":0}}}]",
        json(projection.format("a.ae", "canonical")));
  }

  /// A name used on every row of a kit answers with as many locations, so each document is read,
  /// indexed and named once however many of them lie in it.
  @Test
  void aDocumentIsIndexedAndNamedOnceForAllItsLocations() {
    var source = new Source("ab\n".repeat(1000).getBytes(StandardCharsets.UTF_8));
    var reads = new AtomicInteger();
    var names = new AtomicInteger();
    var projection =
        new EditorProjection(
            path -> {
              reads.incrementAndGet();
              return Optional.of(source);
            },
            path -> {
              names.incrementAndGet();
              return "file:///site/" + path;
            },
            Encoding.UTF16);
    var ranges =
        IntStream.range(0, 2000)
            .mapToObj(i -> {
              int start = 3 * (i / 2);
              return new EditorQuery.Range(i % 2 == 0 ? "b.ae" : "a.ae", start, start + 1);
            })
            .toList();

    String locations = json(projection.locations(ranges));
    projection.rename(ranges, "c");

    assertTrue(
        locations.startsWith(
            "[{\"range\":{\"end\":{\"character\":1,\"line\":0},\"start\":{\"character\":0,\"line\":0}},\"uri\":\"file:///site/a.ae\"}"),
        locations.substring(0, 200));
    assertEquals(2, reads.get());
    assertEquals(2, names.get());
  }

  private static EditorProjection projection(Encoding encoding) {
    var source = new Source("😀\na".getBytes(StandardCharsets.UTF_8));
    return new EditorProjection(Map.of("a.ae", source), path -> "file:///site/" + path, encoding);
  }

  private static String json(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }
}
