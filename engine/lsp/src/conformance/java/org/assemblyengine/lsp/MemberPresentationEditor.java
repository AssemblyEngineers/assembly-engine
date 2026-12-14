package org.assemblyengine.lsp;

import static org.assemblyengine.lsp.MemberPresentationConformanceTest.success;
import static org.assemblyengine.lsp.MemberPresentationFixture.array;
import static org.assemblyengine.lsp.MemberPresentationFixture.object;
import static org.assemblyengine.lsp.MemberPresentationFixture.string;
import static org.assemblyengine.lsp.MemberPresentationFixture.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.EditorQuery;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.lsp.MemberPresentationConformanceTest.Design;

/// Requests the signature, prose and completion labels at the fixture's written source anchors.
record MemberPresentationEditor(EditorWorkspace workspace, EditorResult result, Design source) {
  private static final Pattern SIGNATURE = Pattern.compile("\\A```ae\\n([^\\n]+)\\n```\\n\\n");
  private static final Pattern END_OF_BODY = Pattern.compile("(?m)^}");
  private static final Pattern ROW_BRACES = Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"|[{}\\]]");

  JsonObject observe(JsonObject input) {
    var hover = new LinkedHashMap<String, JsonValue>();
    int element = source.element(text(input, "element"));
    for (JsonValue value : array(input, "hover")) {
      String target = string(value);
      hover.put(target, hover(target, element));
    }

    JsonObject completion = completion(object(input, "completion"), element);
    return new JsonObject(Map.of("hover", new JsonObject(hover), "completion", completion));
  }

  private JsonObject hover(String target, int block) {
    int offset = assignment(target, block).start();
    var contents = object(request("textDocument/hover", offset), "contents");
    assertEquals("markdown", text(contents, "kind"));
    String rendered = text(contents, "value");
    var signature = SIGNATURE.matcher(rendered);
    assertTrue(signature.find(), rendered);

    var observation = new LinkedHashMap<String, JsonValue>();
    observation.put("signature", new JsonString(signature.group(1)));
    String[] paragraphs = rendered.substring(signature.end()).split("\n\n", -1);
    if (paragraphs.length > 1 && !paragraphs[1].startsWith("See ")) {
      observation.put("markdown", new JsonString(paragraphs[1]));
    }
    return new JsonObject(observation);
  }

  private JsonObject completion(JsonObject input, int selected) {
    var bodies = new LinkedHashMap<String, JsonValue>();
    for (JsonValue name : array(input, "bodies")) {
      String element = string(name);
      int block = source.element(element);
      // The staged source provides a blank line just inside the block's closing brace.
      bodies.put(element, labels(endOfBody(block) - 1));
    }
    var observations = new LinkedHashMap<String, JsonValue>();
    observations.put("members", new JsonObject(bodies));

    for (JsonValue value : array(input, "choices")) {
      String name = string(value);
      // A choice is a word, and completion at its first character has no prefix to match.
      int word = assignment(name, selected).end();
      assertTrue(Character.isLowerCase(source.source().charAt(word)));
      observations.put(name, labels(word));
    }
    var record = object(input, "record");
    String member = text(record, "member");
    int block = source.element(text(record, "element"));
    var index = assertInstanceOf(JsonInteger.class, record.members().get("index"));
    int row = endOfRow(assignment(member, block).end(), Math.toIntExact(index.value()));
    observations.put(member, labels(row - 1));
    return new JsonObject(observations);
  }

  private JsonArray labels(int offset) {
    var completion = request("textDocument/completion", offset);
    assertEquals(JsonBoolean.FALSE, completion.members().get("isIncomplete"));
    var labels =
        array(completion, "items").stream()
            .map(MemberPresentationFixture::object)
            .map(item -> item.members().get("label"))
            .toList();
    return new JsonArray(labels);
  }

  private JsonObject request(String method, int offset) {
    var position = source.position(offset);
    var query =
        new EditorRequests.Query(
            source.path(), Optional.of(position), EditorQuery.Declaration.OMIT);
    return success(
        EditorRequests.answer(method, query, workspace, result, Initialize.Markup.MARKDOWN));
  }

  private MatchResult assignment(String target, int block) {
    int dot = target.indexOf('.');
    int limit = endOfBody(block);
    int start = block;
    if (dot >= 0) {
      start = findAssignment(target.substring(0, dot), start, limit).end();
    }
    return findAssignment(target.substring(dot + 1), start, limit);
  }

  private MatchResult findAssignment(String name, int start, int limit) {
    var pattern = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*");
    var match = pattern.matcher(source.source()).region(start, limit);
    assertTrue(match.find(), "no written assignment for " + name);
    return match.toMatchResult();
  }

  private int endOfBody(int block) {
    var terminal = END_OF_BODY.matcher(source.source());
    assertTrue(terminal.find(block), "no block body terminator");
    return terminal.start();
  }

  /// Finds the row terminator, not the brace of one of its box values.
  private int endOfRow(int start, int index) {
    assertEquals('[', source.source().charAt(start));
    var braces = ROW_BRACES.matcher(source.source());
    int depth = 0;
    int row = 0;
    for (boolean next = braces.find(start + 1); next; next = braces.find()) {
      switch (braces.group()) {
        case "{" -> depth++;
        case "}" -> {
          depth--;
          if (depth == 0 && row++ == index) return braces.start();
        }
        case "]" -> {
          if (depth == 0) throw new AssertionError("no record row " + index);
        }
        default -> {} // Quoted delimiters do not change nesting.
      }
    }
    throw new AssertionError("unterminated record list");
  }
}
