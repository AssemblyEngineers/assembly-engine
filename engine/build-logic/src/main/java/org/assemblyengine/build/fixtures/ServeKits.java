package org.assemblyengine.build.fixtures;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.build.reference.Language;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// The serve model's answers to `ae/workspace/kit`, `ae/workspace/paint` and
/// `ae/workspace/section`, worked out from their params alone with the reader, the painter and the
/// section model of the kit fixtures. A section is answered as with no retained design.
///
/// A finding's message is the engine's explanation of it, so of the findings the model answers only
/// those whose message it has here.
final class ServeKits {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String MALFORMED =
      "` is not written as a block of a kit.\nWrite the block's id, then any properties in brackets"
          + " with no spaces, such as `minecraft:lantern[hanging=true]`.";

  private final Language language;
  private final boolean utf32;
  private final Set<String> facts;

  ServeKits(Language language, boolean utf32, Set<String> facts) {
    this.language = language;
    this.utf32 = utf32;
    this.facts = facts;
  }

  /// A result, or the error object of a refusal.
  record Answer(Optional<JsonNode> result, Optional<ObjectNode> error) {}

  /// The answer to one of the three requests, or empty when the model has none for its params.
  Optional<Answer> answer(String method, JsonNode params) {
    if (method.equals("ae/workspace/section")) return Optional.of(section(params));

    boolean paint = method.equals("ae/workspace/paint");
    if (!params.isObject()
        || params.size() != (paint ? 2 : 1)
        || !params.path("text").isString()
        || paint && !params.has("sections")) {
      return Optional.of(refused("Invalid params"));
    }

    Language.Reading reading =
        language.read("kit.aekit", params.path("text").asString().getBytes(StandardCharsets.UTF_8));
    return paint ? Optional.of(paint(reading, params.path("sections"))) : read(reading);
  }

  private Answer section(JsonNode params) {
    if (!params.isObject()
        || params.size() != 2
        || !params.path("text").isString()
        || !params.path("section").isString()) {
      return refused("Invalid params");
    }

    Language.Reading reading =
        language.read("kit.aekit", params.path("text").asString().getBytes(StandardCharsets.UTF_8));
    ObjectNode named = JSON.createObjectNode().set("section", params.path("section"));
    KitSectionReference.Answer answer =
        KitSectionReference.answer(reading, named, Optional.empty());
    if (answer instanceof KitSectionReference.Refused refused) {
      facts.add("section-refused " + refused.error().path("message").asString());
      return new Answer(Optional.empty(), Optional.of(refused.error()));
    }

    facts.add("section-shown");
    ObjectNode result = JSON.createObjectNode();
    result.putNull("snapshot");
    result.set("rows", ((KitSectionReference.Shown) answer).rows());
    return new Answer(Optional.of(result), Optional.empty());
  }

  private Optional<Answer> read(Language.Reading reading) {
    ObjectNode result = JSON.createObjectNode();
    ArrayNode findings = result.putArray("findings");
    if (KitPaintReference.readable(reading)) {
      facts.add("kit-read");
      result.set("kit", KitModel.of(reading.source()));
      return Optional.of(new Answer(Optional.of(result), Optional.empty()));
    }

    // A syntax finding has a message of the grammar, which the model does not give.
    if (!KitSyntax.findings(reading).isEmpty()) return Optional.empty();
    for (String line :
        KitReference.findings(reading.source(), Optional.empty(), Optional.empty())) {
      String[] parts = line.split(" ", 5);
      if (!parts[1].equals("malformed_block")) return Optional.empty();
      findings.add(finding(reading.source().text(), parts));
    }

    facts.add("kit-findings");
    result.putNull("kit");
    return Optional.of(new Answer(Optional.of(result), Optional.empty()));
  }

  /// A malformed block's finding, from its line of `findings.txt`. Its range is that of its string.
  private JsonNode finding(int[] text, String[] parts) {
    String[] place = parts[3].split(":", -1);
    int from = 0;
    for (int line = 1; line < Integer.parseInt(place[0]); from++) {
      if (text[from] == '\n') line++;
    }
    from += Integer.parseInt(place[1]) - 1;
    int to = from + 1;
    while (text[to] != '"') to++;

    ObjectNode finding = JSON.createObjectNode().put("code", parts[0]).put("cause", parts[1]);
    finding.put("name", parts[4]).put("message", "`" + parts[4] + MALFORMED);
    finding.set("range", range(text, from, to + 1));
    return finding;
  }

  private Answer paint(Language.Reading reading, JsonNode sections) {
    KitPaintReference.Answer answer = KitPaintReference.paint(reading, sections);
    if (answer instanceof KitPaintReference.Refused refused) {
      facts.add("paint-refused " + refused.message());
      return new Answer(Optional.empty(), Optional.of(refused.error()));
    }

    List<KitPaintReference.Change> changes = ((KitPaintReference.Painted) answer).edits();
    facts.add(changes.isEmpty() ? "paint-unchanged" : "paint-edits");
    ObjectNode result = JSON.createObjectNode();
    ArrayNode edits = result.putArray("edits");
    var texts = new ArrayList<String>();
    for (KitPaintReference.Change change : changes) {
      ObjectNode edit = edits.addObject();
      edit.set("range", range(reading.source().text(), change.start(), change.end()));
      edit.put("newText", change.newText());
      texts.add(change.newText());
    }
    if (texts.stream().anyMatch(written -> written.contains(" = "))) facts.add("paint-new-letter");
    return new Answer(Optional.of(result), Optional.empty());
  }

  private static Answer refused(String message) {
    ObjectNode error = JSON.createObjectNode().put("code", -32602).put("message", message);
    return new Answer(Optional.empty(), Optional.of(error));
  }

  private JsonNode range(int[] text, int from, int to) {
    ObjectNode range = JSON.createObjectNode();
    range.set("start", position(text, from));
    range.set("end", position(text, to));
    return range;
  }

  /// An LSP position of a code point index, in the negotiated encoding.
  private JsonNode position(int[] text, int index) {
    int line = 0;
    int start = 0;
    for (int i = 0; i < index; i++) {
      if (text[i] == '\n') {
        line++;
        start = i + 1;
      }
    }
    int character = utf32 ? index - start : new String(text, start, index - start).length();
    if (character != index - start) facts.add("position-utf16-differs");
    return JSON.createObjectNode().put("line", line).put("character", character);
  }
}
