package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.junit.jupiter.api.Test;

/// A restored kind must give the solver exactly the same geometric roles as a new capture.
class PeerPlaceCheckpointTest {
  private static final PeerPlace PLACE =
      new PeerPlace(
          names("path", "pad", "point"),
          1,
          2,
          3,
          names("span", "list"),
          names("list"),
          names("anchor", "supports"));

  private static List<Name> names(String... words) {
    return java.util.Arrays.stream(words).map(Name::new).toList();
  }

  /// The fixture kind also has a number that cannot participate in a place.
  private static EditorResult.Metadata metadata(boolean declared) {
    var members = new LinkedHashMap<String, String>();
    members.put("path", "POSITIONS");
    members.put("pad", "BOX");
    members.put("point", "INTEGERS");
    members.put("span", "INTEGER");
    members.put("list", "INTEGERS");
    members.put("anchor", "ELEMENT");
    members.put("supports", "ELEMENTS");
    members.put("scale", "NUMBER");
    var kind =
        new EditorResult.Kind(
            "fixture.near",
            "trace",
            members,
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of("point", "span", "list", "anchor", "supports"),
            Map.of(),
            Map.of(),
            Optional.of(Set.of()),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of(),
            declared ? Optional.of(PLACE) : Optional.empty());
    return new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
  }

  private static JsonObject encoded(boolean declared) {
    return (JsonObject) RestartMetadata.write(metadata(declared));
  }

  private static JsonObject kind(JsonObject metadata) {
    var kinds = (JsonArray) metadata.members().get("kinds");
    return (JsonObject) kinds.elements().getFirst();
  }

  private static JsonObject savedPlace() {
    return (JsonObject) kind(encoded(true)).members().get("peerPlace");
  }

  private static JsonObject change(JsonObject object, String key, JsonValue value) {
    var members = new LinkedHashMap<>(object.members());
    members.put(key, value);
    return new JsonObject(members);
  }

  private static void refuse(JsonValue place) {
    var original = encoded(true);
    var changed = change(kind(original), "peerPlace", place);
    var metadata = change(original, "kinds", new JsonArray(List.of(changed)));
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(metadata));
  }

  private static JsonValue json(String text) {
    var parsed = CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8));
    return ((ReadResult.Accepted) parsed).value();
  }

  @Test
  void restoredPathsMustStillFitTheirKindsAndScope() {
    var original = encoded(false);
    var tree =
        json(
            """
            ["copy_1", [["anchor","ELEMENT",["fixture.near","trace"],
                [["path","POSITIONS",null,[],false,false,false]],false,true,false]],[]]
            """);
    var marked = change(kind(original), "referencePlace", tree);
    var metadata = change(original, "kinds", new JsonArray(List.of(marked)));
    var restored = RestartMetadata.read(metadata);
    assertEquals(metadata, RestartMetadata.write(restored));
    assertEquals(
        "copy_1", restored.kinds().getFirst().referencePlace().orElseThrow().implementation());
    for (var malformed :
        List.of(
            "null",
            "[]",
            "[\"copy_1\",[],[]]",
            "[\"copy_1\",[[\"path\",\"BOX\",null,[],false,false,false]],[]]",
            "[\"copy_1\",[[\"anchor\",\"ELEMENT\",[\"fixture.other\",\"trace\"],[],false,true,false]],[]]",
            "[\"copy_1\",[[\"anchor\",\"ELEMENT\",[\"fixture.near\",\"missing\"],[],false,true,false]],[]]",
            "[\"copy_1\",[[\"path\",\"POSITIONS\",null,[],false,true,false]],[]]")) {
      var changed = change(marked, "referencePlace", json(malformed));
      var invalid = change(original, "kinds", new JsonArray(List.of(changed)));
      assertThrows(IllegalStateException.class, () -> RestartMetadata.read(invalid));
    }
  }

  @Test
  void everyRoleAndConstantSurvivesRestoration() {
    var original = metadata(true);
    var saved = RestartMetadata.write(original);
    assertEquals(original, RestartMetadata.read(saved));
    assertArrayEquals(
        CanonicalJson.write(saved),
        CanonicalJson.write(RestartMetadata.write(RestartMetadata.read(saved))));
    assertEquals(
        json(
            """
            {"geometry":[["path","POSITIONS"],["pad","BOX"],["point","INTEGERS"]],
             "reach":[1,2,3],"distances":[["span","INTEGER"],["list","INTEGERS"]],
             "omittedAsZero":["list"],"coveredReferences":[["anchor","ELEMENT"],["supports","ELEMENTS"]]}
            """),
        savedPlace());
  }

  @Test
  void missingDeclarationKeepsTheOriginalBytes() {
    var prior = encoded(false);
    assertFalse(kind(prior).members().containsKey("peerPlace"));
    var restored = RestartMetadata.read(prior);
    assertEquals(Optional.empty(), restored.kinds().getFirst().peerPlace());
    assertArrayEquals(
        CanonicalJson.write(prior), CanonicalJson.write(RestartMetadata.write(restored)));
    var without = new LinkedHashMap<>(kind(encoded(true)).members());
    without.remove("peerPlace");
    assertEquals(kind(prior), new JsonObject(without));
  }

  @Test
  void missingAndExtraFieldsAndInvalidTypesAreRefused() {
    var saved = savedPlace();
    refuse(JsonNull.NULL);
    refuse(new JsonInteger(1));
    refuse(change(saved, "unexpected", new JsonString("value")));
    for (String key : saved.members().keySet()) {
      var missing = new LinkedHashMap<>(saved.members());
      missing.remove(key);
      refuse(new JsonObject(missing));
      refuse(change(saved, key, JsonNull.NULL));
    }
    for (String invalid : List.of("[]", "[1,2]", "[1,2,3,4]", "[-1,2,3]", "[1,2,\"3\"]")) {
      refuse(change(saved, "reach", json(invalid)));
    }
  }

  @Test
  void retainedRolesMustMatchTheShapeAndRegistrationRules() {
    var saved = savedPlace();
    for (String invalid :
        List.of(
            "[]",
            "[[\"point\",\"POSITIONS\"]]",
            "[[\"path\",\"POSITIONS\",0]]",
            "[[\"missing\",\"BOX\"]]",
            "[[\"span\",\"INTEGER\"]]",
            "[[\"point\",\"INTEGERS\"],[\"point\",\"INTEGERS\"]]",
            "[[\"list\",\"INTEGERS\"]]",
            "[[\"Pad\",\"BOX\"]]")) {
      refuse(change(saved, "geometry", json(invalid)));
    }
    refuse(change(saved, "distances", json("[[\"scale\",\"NUMBER\"],[\"list\",\"INTEGERS\"]]")));
    refuse(change(saved, "omittedAsZero", json("[\"span\"]")));
    refuse(change(saved, "omittedAsZero", json("[\"list\",\"list\"]")));
    refuse(change(saved, "coveredReferences", json("[[\"anchor\",\"ELEMENTS\"]]")));
    refuse(change(saved, "coveredReferences", json("[[\"scale\",\"NUMBER\"]]")));
    refuse(change(saved, "coveredReferences", json("[[\"pad\",\"BOX\"]]")));
  }
}
