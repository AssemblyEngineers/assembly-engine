package org.assemblyengine.lsp;

import static org.assemblyengine.lsp.MemberPresentationFixture.array;
import static org.assemblyengine.lsp.MemberPresentationFixture.object;
import static org.assemblyengine.lsp.MemberPresentationFixture.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Interprets actual LSP descriptors as the inspector would, without altering bound values.
final class MemberPresentationObservations {
  private MemberPresentationObservations() {}

  static JsonObject conditions(Map<String, JsonObject> replies) {
    var decisions = new LinkedHashMap<String, JsonValue>();
    JsonObject first = replies.values().iterator().next();
    JsonObject wire = conditionFacts(first);
    var declarations = declarations(first);
    for (var entry : replies.entrySet()) {
      assertEquals(declarations, declarations(entry.getValue()), entry.getKey());
      decisions.put(entry.getKey(), decisions(entry.getValue()));
    }
    return new JsonObject(Map.of("wire", wire, "decisions", new JsonObject(decisions)));
  }

  /// Drops only the element's written values and ranges, not any declaration or field facts.
  private static List<JsonObject> declarations(JsonObject reply) {
    return array(reply, "members").stream()
        .map(MemberPresentationFixture::object)
        .map(descriptor -> {
          var declaration = new LinkedHashMap<>(descriptor.members());
          declaration.remove("range");
          declaration.remove("value");
          return new JsonObject(declaration);
        })
        .toList();
  }

  private static JsonObject conditionFacts(JsonObject reply) {
    JsonObject rows = member(reply, "rows");
    return new JsonObject(
        Map.of(
            "floor", conditionsOf(member(reply, "floor")),
            "points", conditionsOf(member(reply, "points")),
            "trail", conditionsOf(member(reply, "trail")),
            "rows.rise", conditionsOf(field(rows, "rise")),
            "rows.area", conditionsOf(field(rows, "area"))));
  }

  private static JsonObject conditionsOf(JsonObject descriptor) {
    var facts = new LinkedHashMap<String, JsonValue>();
    for (String key : List.of("appliesWhen", "closedWhen")) {
      if (descriptor.members().containsKey(key)) {
        var condition = object(descriptor, key);
        assertEquals(2, condition.members().size(), "condition must have only member and words");
        text(condition, "member");
        array(condition, "words");
        facts.put(key, condition);
      }
    }
    return new JsonObject(facts);
  }

  private static JsonObject decisions(JsonObject reply) {
    List<JsonValue> members = array(reply, "members");
    var written = new LinkedHashMap<String, JsonValue>();
    for (JsonValue value : members) {
      JsonObject descriptor = object(value);
      written.put(text(descriptor, "name"), descriptor.members().get("value"));
    }
    var values = new ChoiceScope(members, written);
    JsonObject points = member(reply, "points");
    JsonObject trail = member(reply, "trail");

    return new JsonObject(
        Map.of(
            "profileWord", values.word("profile"),
            "flagWord", values.word("flag"),
            "profileApplies", values.applies(member(reply, "profile")),
            "floorApplies", values.applies(member(reply, "floor")),
            "pointsApplies", values.applies(points),
            "trailApplies", values.applies(trail),
            "pointsClosed", values.closed(points),
            "trailClosed", values.closed(trail),
            "rows", rowDecisions(member(reply, "rows"))));
  }

  private static JsonArray rowDecisions(JsonObject rows) {
    var rise = field(rows, "rise");
    List<JsonValue> declared = array(rows, "fields");
    return new JsonArray(
        array(rows, "value").stream()
            .<JsonValue>map(row -> {
              var values = new ChoiceScope(declared, object(row).members());
              return new JsonObject(
                  Map.of("edgeWord", values.word("edge"), "riseApplies", values.applies(rise)));
            })
            .toList());
  }

  /// Sees controllers in exactly one element or row, even when the controller itself is hidden.
  private record ChoiceScope(List<JsonValue> declarations, Map<String, JsonValue> written) {
    JsonValue word(String controller) {
      var value = written.getOrDefault(controller, JsonNull.NULL);
      var declaration = named(declarations, controller);
      assertEquals("CHOICE", text(declaration, "type"));
      return value instanceof JsonNull
          ? declaration.members().getOrDefault("default", JsonNull.NULL)
          : value;
    }

    JsonBoolean applies(JsonObject descriptor) {
      return !descriptor.members().containsKey("appliesWhen")
              || matches(object(descriptor, "appliesWhen"))
          ? JsonBoolean.TRUE
          : JsonBoolean.FALSE;
    }

    JsonBoolean closed(JsonObject descriptor) {
      return descriptor.members().containsKey("closedWhen")
              && matches(object(descriptor, "closedWhen"))
          ? JsonBoolean.TRUE
          : JsonBoolean.FALSE;
    }

    private boolean matches(JsonObject condition) {
      JsonValue word = word(text(condition, "member"));
      return word instanceof JsonString && array(condition, "words").contains(word);
    }
  }

  static JsonObject footprints(Map<String, JsonObject> replies, JsonObject input) {
    var actual = new LinkedHashMap<String, JsonValue>();
    JsonObject written = replies.get("defaulted");
    JsonObject hill = replies.get("hill");
    assertNotNull(written, "no reply for the written pad");
    assertNotNull(hill, "no reply for the unwritten pad");
    JsonObject unwritten = member(hill, "pad");
    actual.put(
        "unwrittenPad",
        new JsonObject(
            Map.of(
                "value",
                unwritten.members().get("value"),
                "footprint",
                unwritten.members().get("footprint"))));
    for (JsonValue value : array(input, "observations")) {
      JsonObject observation = object(value);
      JsonObject member = member(written, text(observation, "member"));
      BoxSelection selected = box(member, observation);
      actual.put(text(observation, "id"), edit(selected, object(observation, "proposal")));
    }
    return new JsonObject(actual);
  }

  private static BoxSelection box(JsonObject member, JsonObject observation) {
    if (!observation.members().containsKey("field")) {
      return new BoxSelection(member, object(member, "value"));
    }
    String name = text(observation, "field");
    var index = assertInstanceOf(JsonInteger.class, observation.members().get("row"));
    var row = object(array(member, "value").get(Math.toIntExact(index.value())));
    return new BoxSelection(field(member, name), object(row, name));
  }

  private static JsonObject edit(BoxSelection selected, JsonObject proposal) {
    assertEquals("BOX", text(selected.descriptor(), "type"));
    var fact = selected.descriptor().members().get("footprint");
    boolean footprint = JsonBoolean.TRUE.equals(fact);
    JsonObject edited =
        footprint
            ? new JsonObject(
                Map.of(
                    "min",
                    keepY(selected.written(), proposal, "min"),
                    "max",
                    keepY(selected.written(), proposal, "max")))
            : proposal;

    JsonBoolean heightControls = footprint ? JsonBoolean.FALSE : JsonBoolean.TRUE;
    var result =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "shape",
                new JsonString(footprint ? "footprint" : "box"),
                "heightGrips",
                heightControls,
                "changeHeight",
                heightControls,
                "edited",
                edited));
    if (fact != null) {
      result.put("footprint", fact);
    }
    return new JsonObject(result);
  }

  private static JsonArray keepY(JsonObject written, JsonObject proposal, String corner) {
    List<JsonValue> horizontal = array(proposal, corner);
    List<JsonValue> original = array(written, corner);
    int x = 0;
    int y = 1;
    int z = 2;
    return new JsonArray(List.of(horizontal.get(x), original.get(y), horizontal.get(z)));
  }

  /// A projected box descriptor and its currently written corners.
  private record BoxSelection(JsonObject descriptor, JsonObject written) {}

  static JsonObject member(JsonObject reply, String name) {
    return named(array(reply, "members"), name);
  }

  private static JsonObject field(JsonObject member, String name) {
    return named(array(member, "fields"), name);
  }

  private static JsonObject named(List<JsonValue> declarations, String name) {
    var result =
        declarations.stream()
            .map(MemberPresentationFixture::object)
            .filter(declaration -> text(declaration, "name").equals(name))
            .findFirst()
            .orElse(null);
    assertNotNull(result, "missing declaration " + name);
    return result;
  }
}
