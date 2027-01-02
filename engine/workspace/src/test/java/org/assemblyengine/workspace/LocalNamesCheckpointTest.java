package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.LocalNames;
import org.assemblyengine.engine.editor.EditorResult.NameUse;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// The scope and use of local names across the workspace checkpoint.
class LocalNamesCheckpointTest {
  private static final LocalNames REFERS = new LocalNames("guide", NameUse.REFERS);
  private static final LocalNames DEFINES = new LocalNames("guide", NameUse.DEFINES);
  private static final LocalNames OPEN = new LocalNames("role", NameUse.OPEN);

  @Test
  void preservesBlockWordsAndTheirParentFields() {
    var pulse = new Name("pulse");
    var word =
        new NestedBlock(
            new Name("sequence"),
            new Name("steps"),
            pulse,
            new Name("key"),
            true,
            Map.of(pulse, new Name("parent")));
    var fields =
        List.of(
            new EditorResult.Field("key", "NAME", false, List.of(), Optional.of(DEFINES)),
            new EditorResult.Field("parent", "NAME", true, List.of(), Optional.of(REFERS)));
    var kind =
        new EditorResult.Kind(
            "example.pulses",
            "sequence",
            Map.of("steps", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("steps", fields),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(word));
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
    assertEquals(metadata, RestartMetadata.read(RestartMetadata.write(metadata)));
  }

  @Test
  void preservesElementRequirementsAndOpenWarningsAcrossRestart() {
    var accepted = new EditorResult.NameRule(Optional.of(List.of("bell", "chime")), false);
    var existing = new EditorResult.NameRule(Optional.of(List.of()), false);
    var warning = new EditorResult.NameRule(Optional.empty(), true);
    var fields =
        List.of(
            new EditorResult.Field(
                "source", "ELEMENT", true, List.of(), Optional.empty(), existing),
            new EditorResult.Field("role", "NAME", false, List.of(), Optional.of(OPEN), warning));
    var kind =
        new EditorResult.Kind(
            "fixture.sounds",
            "song",
            Map.of("voices", "ELEMENTS", "from", "NAME", "steps", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("steps", fields),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of("from", OPEN),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of("voices", accepted, "from", warning));
    var metadata =
        new EditorResult.Metadata(List.of(kind), Map.of(), List.of())
            .withKitNames(Map.of("role", List.of("soft", "loud")));
    assertEquals(metadata, RestartMetadata.read(RestartMetadata.write(metadata)));
  }

  @Test
  void preservesAspectAlternativesAndClaimsAcrossRestart() {
    var first = new Aspect.Id("fixture.sounds", new Name("tunable"));
    var second = new Aspect.Id("fixture.sounds", new Name("pitched"));
    var rule = new EditorResult.NameRule(Optional.empty(), false, List.of(first, second));
    var source =
        new EditorResult.Field("source", "ELEMENT", true, List.of(), Optional.empty(), rule);
    var kind =
        new EditorResult.Kind(
            "fixture.sounds",
            "song",
            Map.of("voices", "ELEMENTS", "steps", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("steps", List.of(source)),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(),
            Map.of("voices", rule));
    var facts =
        new EditorResult.Aspects(
            Map.of(
                "fixture.sounds:tunable", List.of(),
                "fixture.sounds:pitched",
                    List.of(new EditorResult.Claim("fixture.sounds", "song"))),
            Map.of("fixture.sounds", List.of()));
    var metadata =
        new EditorResult.Metadata(
            List.of(kind), Map.of(), List.of(), List.of(), states(), Map.of(), Optional.of(facts));
    var encoded = (JsonObject) RestartMetadata.write(metadata);
    assertEquals(metadata, RestartMetadata.read(encoded));
    assertRefused(set(encoded, "aspects", null));
  }

  @Test
  void membersAndFieldsKeepTheirScopeAndUse() {
    var metadata = metadata();

    assertEquals(metadata, RestartMetadata.read(RestartMetadata.write(metadata)));
  }

  // A checkpoint written before the type existed holds no `names` entry, and a member of any other
  // type is still written without one, so its bytes read as they did.
  @Test
  void aMemberOfAnotherTypeIsWrittenWithoutNames() {
    var kind = kind(Map.of("count", "INTEGER"), Map.of(), Map.of());
    var metadata = new EditorResult.Metadata(List.of(kind), Map.of(), List.of());

    var encoded = RestartMetadata.write(metadata);

    assertFalse(
        new String(CanonicalJson.write(encoded), StandardCharsets.UTF_8).contains("\"names\""));
    assertEquals(metadata, RestartMetadata.read(encoded));
  }

  @Test
  void aNameWithoutItsScopeAndUseIsRefused() {
    assertRefused(member("main", UnaryOperator.identity(), "names", null));
    assertRefused(field("name", "names", null));
  }

  @Test
  void anotherTypeWithAScopeAndUseIsRefused() {
    JsonValue names = names("guide", "REFERS");

    assertRefused(member("guides", UnaryOperator.identity(), "names", names));
    assertRefused(field("rise", "names", names));
  }

  @Test
  void anUnknownUseOrAnExtraKeyIsRefused() {
    assertRefused(member("main", UnaryOperator.identity(), "names", names("guide", "BORROWS")));
    assertRefused(
        member(
            "main",
            UnaryOperator.identity(),
            "names",
            new JsonObject(
                Map.of(
                    "scope",
                    new JsonString("guide"),
                    "use",
                    new JsonString("REFERS"),
                    "extra",
                    new JsonString("x")))));
  }

  @Test
  void aGroupOfSettingsHoldsNoLocalName() {
    var group =
        new EditorResult.Group(
            "fixture",
            "city",
            Map.of("part", "INTEGER"),
            Set.of(),
            Map.of(),
            Map.of(),
            EditorResult.Presentation.EMPTY);
    var metadata =
        new EditorResult.Metadata(List.of(), Map.of(), List.of(), List.of(group), states());
    var root = (JsonObject) RestartMetadata.write(metadata);
    JsonObject changed =
        replace(
            root,
            "groups",
            groups ->
                first(
                    groups,
                    entry ->
                        replace(
                            entry,
                            "shape",
                            shape ->
                                first(
                                    shape,
                                    item -> {
                                      var members = new LinkedHashMap<>(item.members());
                                      members.put("type", new JsonString("NAME"));
                                      members.put("names", names("role", "OPEN"));
                                      return new JsonObject(members);
                                    }))));

    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(changed));
  }

  private static EditorResult.BlockStates states() {
    return EditorResult.BlockStates.NONE;
  }

  private static EditorResult.Metadata metadata() {
    var fields =
        List.of(
            new EditorResult.Field("name", "NAME", true, List.of(), Optional.of(DEFINES)),
            new EditorResult.Field("rise", "INTEGER", false, List.of()),
            new EditorResult.Field("part", "NAME", false, List.of(), Optional.of(OPEN)));
    var members = new LinkedHashMap<String, String>();
    members.put("main", "NAME");
    members.put("guides", "RECORDS");
    var kind = kind(members, Map.of("guides", fields), Map.of("main", REFERS));
    return new EditorResult.Metadata(List.of(kind), Map.of(), List.of());
  }

  private static EditorResult.Kind kind(
      Map<String, String> members,
      Map<String, List<EditorResult.Field>> fields,
      Map<String, LocalNames> names) {
    return new EditorResult.Kind(
        "fixture",
        "structure_type",
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of(),
        Map.of(),
        fields,
        Optional.empty(),
        Map.of(),
        EditorResult.Presentation.EMPTY,
        names);
  }

  private static JsonObject names(String scope, String use) {
    return new JsonObject(Map.of("scope", new JsonString(scope), "use", new JsonString(use)));
  }

  /// The written metadata with one entry of a member's shape replaced, or removed for null, after
  /// `also` has changed the member.
  private static JsonObject member(
      String member, UnaryOperator<JsonObject> also, String key, JsonValue value) {
    var root = (JsonObject) RestartMetadata.write(metadata());
    return replace(
        root,
        "kinds",
        kinds ->
            first(
                kinds,
                kind ->
                    replace(
                        kind,
                        "shape",
                        shape -> named(shape, member, item -> set(also.apply(item), key, value)))));
  }

  /// The written metadata with one entry of a record field replaced, or removed for null.
  private static JsonObject field(String field, String key, JsonValue value) {
    return member(
        "guides",
        item -> replace(item, "fields", fields -> named(fields, field, f -> set(f, key, value))),
        "choices",
        new JsonArray(List.of()));
  }

  private static JsonObject set(JsonObject object, String key, JsonValue value) {
    var members = new LinkedHashMap<>(object.members());
    if (value == null) {
      members.remove(key);
    } else {
      members.put(key, value);
    }
    return new JsonObject(members);
  }

  private static JsonObject replace(
      JsonObject object, String key, UnaryOperator<JsonArray> change) {
    return set(object, key, change.apply((JsonArray) object.members().get(key)));
  }

  private static JsonArray first(JsonArray array, UnaryOperator<JsonObject> change) {
    var elements = new ArrayList<>(array.elements());
    elements.set(0, change.apply((JsonObject) elements.getFirst()));
    return new JsonArray(elements);
  }

  private static JsonArray named(JsonArray array, String name, UnaryOperator<JsonObject> change) {
    return new JsonArray(
        array.elements().stream()
            .map(entry -> {
              var item = (JsonObject) entry;
              return item.members().get("name").equals(new JsonString(name))
                  ? change.apply(item)
                  : item;
            })
            .map(JsonValue.class::cast)
            .toList());
  }

  private static void assertRefused(JsonObject changed) {
    assertThrows(IllegalStateException.class, () -> RestartMetadata.read(changed));
  }
}
