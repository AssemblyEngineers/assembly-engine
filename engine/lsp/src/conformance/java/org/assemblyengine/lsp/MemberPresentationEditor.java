package org.assemblyengine.lsp;

import static org.assemblyengine.lsp.MemberPresentationConformanceTest.success;
import static org.assemblyengine.lsp.MemberPresentationFixture.array;
import static org.assemblyengine.lsp.MemberPresentationFixture.object;
import static org.assemblyengine.lsp.MemberPresentationFixture.string;
import static org.assemblyengine.lsp.MemberPresentationFixture.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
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
    checkKindHelp(element);
    checkChoiceHelp(assignment("mode", element).start());
    checkBoundedMemberHelp(assignment("height", element).start());
    checkDefaults();
    return new JsonObject(Map.of("hover", new JsonObject(hover), "completion", completion));
  }

  void checkCompletions(JsonObject input, JsonObject expected) {
    input
        .members()
        .forEach((marked, labels) -> {
          int offset = marked.indexOf('|');
          String partial = marked.replace("|", "");
          var files = new LinkedHashMap<>(result.sources());
          files.put(
              source.path(), new EditorResult.Source(partial.getBytes(StandardCharsets.UTF_8)));
          var captured =
              new EditorResult(
                  result.findings(),
                  files,
                  result.registryInputs(),
                  result.inputs(),
                  result.metadata(),
                  Optional.empty(),
                  result.status());
          var completions = workspace.engine().editorCompletion(captured, source.path(), offset);
          var names = assertInstanceOf(JsonArray.class, labels).elements();
          assertEquals(
              names.stream().map(MemberPresentationFixture::string).toList(),
              completions.stream().map(EditorQuery.Completion::label).toList(),
              marked);

          var query =
              new EditorRequests.Query(
                  source.path(),
                  Optional.of(new Design(source.path(), partial).position(offset)),
                  EditorQuery.Declaration.OMIT);
          var reply =
              success(
                  EditorRequests.answer(
                      "textDocument/completion",
                      query,
                      workspace,
                      captured,
                      Initialize.Markup.PLAINTEXT));
          assertEquals(JsonBoolean.FALSE, reply.members().get("isIncomplete"));
          var items = array(reply, "items");
          assertEquals(names.size(), items.size(), marked);
          String previous = "";
          for (int index = 0; index < items.size(); index++) {
            var item = object(items.get(index));
            String label = string(names.get(index));
            assertEquals(label, text(item, "label"), marked);
            var facts = object(expected.members().get(label));
            var completion = completions.get(index);
            assertEquals(text(facts, "detail"), completion.detail());
            var data = object(facts, "data");
            checkFacts(completion, facts);
            assertEquals(facts.members().get("detail"), item.members().get("detail"));
            assertEquals(facts.members().get("kind"), item.members().get("kind"));
            assertEquals(facts.members().get("data"), item.members().get("data"), label);
            String sort = text(item, "sortText");
            assertTrue(previous.compareTo(sort) < 0, marked);
            previous = sort;
            assertFalse(item.members().containsKey("insertText"));
            if (data.members().isEmpty()) {
              assertFalse(item.members().containsKey("documentation"));
              continue;
            }
            String documentation = text(item, "documentation");
            if (facts.members().containsKey("guidance")) {
              String guidance = text(facts, "guidance");
              assertTrue(documentation.contains(guidance), documentation);
              assertFalse(documentation.contains(Long.toString(Long.MAX_VALUE)), documentation);
            }
            if (data.members().containsKey("description")) {
              assertTrue(documentation.contains(text(data, "description")), label);
            }
          }
        });
  }

  private void checkFacts(EditorQuery.Completion item, JsonObject expected) {
    var info = item.info().orElseThrow();
    var facts = object(expected, "data").members();
    var description =
        Optional.ofNullable(facts.get("description")).map(MemberPresentationFixture::string);
    assertEquals(description, info.description(), item.label());
    if (info instanceof EditorQuery.ChoiceInfo choice) {
      assertEquals(EditorQuery.CompletionKind.CHOICE, item.kind());
      assertEquals(JsonBoolean.TRUE.equals(facts.get("default")), choice.isDefault());
      return;
    }
    assertEquals(EditorQuery.CompletionKind.MEMBER, item.kind());
    var field = assertInstanceOf(EditorQuery.FieldInfo.class, info);
    assertEquals(JsonBoolean.TRUE.equals(facts.get("required")), field.required());
    assertEquals(
        Optional.ofNullable(facts.get("unit")).map(MemberPresentationFixture::string),
        field.unit());
    assertEquals(Optional.ofNullable(facts.get("minimum")), field.minimum());
    assertEquals(Optional.ofNullable(facts.get("maximum")), field.maximum());
    assertEquals(Optional.ofNullable(facts.get("default")), field.defaultValue());
    assertEquals(
        Optional.ofNullable(expected.members().get("guidance"))
            .map(MemberPresentationFixture::string),
        field.guidance());

    int offset = source.source().indexOf(item.label());
    if (offset < 0) return;
    String hover = hoverText(hoverAt(offset, Initialize.Markup.PLAINTEXT), "plaintext");
    assertTrue(hover.contains(item.label() + ": " + item.detail()), hover);
    description.ifPresent(text -> assertTrue(hover.contains(text), hover));
    field.unit().ifPresent(unit -> assertTrue(hover.contains(unit), hover));
    field.guidance().ifPresent(text -> assertTrue(hover.contains(text), hover));
  }

  private void checkDefaults() {
    int unset = source.element("unset");
    var fields = completionFacts(endOfBody(unset) - 1);
    assertEquals(new JsonInteger(3), fields.get("height").members().get("default"));
    assertEquals(new JsonString("3/2"), fields.get("grade").members().get("default"));
    assertEquals(new JsonString("1/2"), fields.get("grade").members().get("minimum"));
    assertEquals(new JsonString("5/2"), fields.get("grade").members().get("maximum"));
    var record = completionFacts(endOfRow(assignment("rows", unset).end(), 0) - 1);
    assertEquals(new JsonString("5/2"), record.get("slope").members().get("default"));
    assertEquals("Rise at the *row* origin 🧱.", text(record.get("rise"), "description"));
    var choices = completionFacts(assignment("rows.edge", source.element("written")).end());
    assertEquals(JsonBoolean.TRUE, choices.get("open").members().get("default"));
    assertEquals(Map.of(), choices.get("closed").members());
  }

  private Map<String, JsonObject> completionFacts(int offset) {
    var facts = new LinkedHashMap<String, JsonObject>();
    for (var value : array(request("textDocument/completion", offset), "items")) {
      var item = object(value);
      facts.put(text(item, "label"), object(item, "data"));
    }
    return facts;
  }

  private void checkKindHelp(int offset) {
    var plain = hoverAt(offset, Initialize.Markup.PLAINTEXT);
    var markdown = hoverAt(offset, Initialize.Markup.MARKDOWN);
    var range =
        new JsonObject(
            Map.of(
                "start", position(source.position(offset)),
                "end", position(source.position(offset + "profile".length()))));
    assertEquals(range, plain.members().get("range"));
    assertEquals(range, markdown.members().get("range"));

    String text = hoverText(plain, "plaintext");
    assertTrue(text.startsWith("profile <name> { ... }  (fixture.presentation)\n\nStyle\n"), text);
    assertInOrder(
        text,
        "Style",
        "mode (optional)",
        "change (Change): Use the proposed profile.",
        "hold (Hold): Keep the existing profile.",
        "• match",
        "Shape",
        "height (optional)",
        "Height above the row origin.",
        "Limits: 0 to 10 (blocks).",
        "Other members",
        "grade (optional)",
        "rows (required)",
        "material (optional)",
        "width (optional)");
    assertTrue(text.contains("Write one of these words without quotes."), text);
    assertFalse(text.contains("Example:"), text);
    assertFalse(text.contains("gives no description"), text);
    String markup = hoverText(markdown, "markdown");
    assertTrue(
        markup.startsWith("```ae\nprofile <name> { ... }  (fixture.presentation)\n```\n\nStyle\n"),
        markup);
    assertTrue(markup.contains("Keep the existing profile\\."), markup);
    assertTrue(markup.contains("Write a list of records in brackets"), markup);
  }

  private void checkChoiceHelp(int offset) {
    String plain = hoverText(hoverAt(offset, Initialize.Markup.PLAINTEXT), "plaintext");
    assertInOrder(
        plain,
        "mode: CHOICE (optional)",
        "Write a word without quotes.",
        "change (Change): Use the proposed profile.",
        "hold (Hold): Keep the existing profile.",
        "• match");
    String markup = hoverText(hoverAt(offset, Initialize.Markup.MARKDOWN), "markdown");
    assertTrue(markup.contains("hold \\(Hold\\)\\: Keep the existing profile\\."), markup);
  }

  private void checkBoundedMemberHelp(int offset) {
    var plain = hoverAt(offset, Initialize.Markup.PLAINTEXT);
    var markdown = hoverAt(offset, Initialize.Markup.MARKDOWN);
    String text = hoverText(plain, "plaintext");
    assertInOrder(
        text,
        "height: INTEGER (optional)",
        "Write an integer.",
        "Height above the row origin.",
        "Limits: 0 to 10 (blocks).");
    String markup = hoverText(markdown, "markdown");
    assertTrue(markup.contains("Limits\\: 0 to 10 \\(blocks\\)\\."), markup);
    var range =
        new JsonObject(
            Map.of(
                "start", position(source.position(offset)),
                "end", position(source.position(offset + "height".length()))));
    assertEquals(range, plain.members().get("range"));
    assertEquals(range, markdown.members().get("range"));
  }

  private static void assertInOrder(String text, String... fragments) {
    int next = 0;
    for (String fragment : fragments) {
      int found = text.indexOf(fragment, next);
      assertTrue(found >= 0, () -> "Missing or out of order: " + fragment + "\n" + text);
      next = found + fragment.length();
    }
  }

  private JsonObject hoverAt(int offset, Initialize.Markup markup) {
    return request("textDocument/hover", offset, markup);
  }

  private static String hoverText(JsonObject reply, String kind) {
    var contents = object(reply, "contents");
    assertEquals(kind, text(contents, "kind"));
    return text(contents, "value");
  }

  private static JsonObject position(SourcePositions.Position position) {
    return new JsonObject(
        Map.of(
            "line", new JsonInteger(position.line()),
            "character", new JsonInteger(position.character())));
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
    return request(method, offset, Initialize.Markup.MARKDOWN);
  }

  private JsonObject request(String method, int offset, Initialize.Markup markup) {
    var position = source.position(offset);
    var query =
        new EditorRequests.Query(
            source.path(), Optional.of(position), EditorQuery.Declaration.OMIT);
    return success(EditorRequests.answer(method, query, workspace, result, markup));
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
