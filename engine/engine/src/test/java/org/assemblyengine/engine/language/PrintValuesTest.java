package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.language.Kinds.Declared;
import org.assemblyengine.engine.language.Kinds.Field;
import org.junit.jupiter.api.Test;

/// Checks value acceptance before a workspace edit is constructed.
class PrintValuesTest {
  private static Optional<String> print(
      Kinds.Type type, org.assemblyengine.canonical.json.JsonValue value) {
    return spelling(Declared.required(type), value);
  }

  private static Optional<String> spelling(
      Declared declaration, org.assemblyengine.canonical.json.JsonValue value) {
    return PrintValues.spelling(declaration, value, "value.ae", Kinds.NONE, _ -> false);
  }

  @Test
  void numbersKeepTheirFormAndObeySyntaxAndBounds() {
    assertEquals(Optional.of("6.5"), print(Kinds.Type.NUMBER, new JsonString("6.500")));
    assertEquals(Optional.of("3/2"), print(Kinds.Type.NUMBER, new JsonString("6/4")));
    assertEquals(
        Optional.of("-9223372036854775808"),
        print(Kinds.Type.NUMBER, new JsonString("-9223372036854775808")));
    assertTrue(print(Kinds.Type.NUMBER, new JsonString("9223372036854775808")).isEmpty());
    assertTrue(print(Kinds.Type.NUMBER, new JsonString("1/0")).isEmpty());
    assertTrue(print(Kinds.Type.NUMBER, new JsonString("1." + "0".repeat(257))).isEmpty());
    assertTrue(print(Kinds.Type.NUMBER, new JsonString("1 } block other { member = 2")).isEmpty());
  }

  @Test
  void validatesNamesChoicesAndCollections() {
    assertEquals(Optional.of("target"), print(Kinds.Type.SLOT, new JsonString("target")));
    assertTrue(print(Kinds.Type.SLOT, new JsonString("Not a name")).isEmpty());
    assertTrue(print(Kinds.Type.SLOT, new JsonString("name\" other = 1")).isEmpty());
    assertTrue(print(Kinds.Type.RESOURCE_ID, new JsonString("minecraft:stone\\bad")).isEmpty());
    assertEquals(
        Optional.of("\"minecraft:stone\""),
        print(Kinds.Type.RESOURCE_ID, new JsonString("minecraft:stone")));
    assertTrue(print(Kinds.Type.DATA_FILE, new JsonString("../bad")).isEmpty());
    assertEquals(Optional.of("valid"), print(Kinds.Type.ELEMENT, new JsonString("valid")));
    assertEquals(
        Optional.of("-9223372036854775808"),
        print(Kinds.Type.INTEGER, new JsonInteger(Long.MIN_VALUE)));
    assertEquals(
        Optional.of("[[1, 2, 3]]"),
        print(
            Kinds.Type.POSITIONS,
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(new JsonInteger(1), new JsonInteger(2), new JsonInteger(3)))))));
    var choice =
        new Declared(Kinds.Type.CHOICE, false, List.of("plain", "ribbed"), List.of(), false);
    assertTrue(spelling(choice, new JsonString("other")).isEmpty());
    assertEquals(Optional.of("plain"), spelling(choice, new JsonString("plain")));
    assertEquals(
        Optional.of("[first, second]"),
        print(
            Kinds.Type.ELEMENTS,
            new JsonArray(List.of(new JsonString("first"), new JsonString("second")))));
    assertTrue(
        print(
                Kinds.Type.POSITIONS,
                new JsonArray(List.of(new JsonArray(List.of(new JsonInteger(1))))))
            .isEmpty());
  }

  @Test
  void blockPropertiesPrintAsABraceRecordOfBareWordsAndWholeNumbers() {
    assertEquals(
        Optional.of("{ facing = east hinge = right }"),
        print(Kinds.Type.PROPERTIES, properties("hinge", "right", "facing", "east")));
    assertEquals(Optional.of("{ age = 3 }"), print(Kinds.Type.PROPERTIES, properties("age", "3")));
    assertEquals(Optional.of("{ age = 0 }"), print(Kinds.Type.PROPERTIES, properties("age", "0")));
    assertTrue(print(Kinds.Type.PROPERTIES, properties("age", "03")).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, properties("age", "-1")).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, properties("facing", "North")).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, properties("facing", "")).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, properties("Facing", "north")).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, properties("facing", "a".repeat(65))).isEmpty());
    assertTrue(
        print(Kinds.Type.PROPERTIES, new JsonObject(Map.of("age", new JsonInteger(3)))).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, new JsonObject(Map.of())).isEmpty());
    assertTrue(print(Kinds.Type.PROPERTIES, new JsonString("facing = east")).isEmpty());
  }

  private static JsonObject properties(String... pairs) {
    var members =
        new java.util.LinkedHashMap<String, org.assemblyengine.canonical.json.JsonValue>();
    for (int i = 0; i < pairs.length; i += 2) members.put(pairs[i], new JsonString(pairs[i + 1]));
    return new JsonObject(members);
  }

  @Test
  void checksBoxAndRecordShapes() {
    var low = new JsonArray(List.of(new JsonInteger(0), new JsonInteger(1), new JsonInteger(2)));
    var high = new JsonArray(List.of(new JsonInteger(3), new JsonInteger(4), new JsonInteger(5)));
    assertTrue(print(Kinds.Type.BOX, new JsonObject(Map.of("min", low, "max", high))).isPresent());
    assertTrue(print(Kinds.Type.BOX, new JsonObject(Map.of("min", high, "max", low))).isEmpty());
    var fields =
        List.of(
            new Field("height", Kinds.Type.INTEGER, List.of()),
            new Field("style", Kinds.Type.CHOICE, List.of("plain")));
    var declaration = new Declared(Kinds.Type.RECORDS, false, List.of(), fields, false);
    var valid =
        new JsonObject(Map.of("height", new JsonInteger(3), "style", new JsonString("plain")));
    assertTrue(spelling(declaration, new JsonArray(List.of(valid))).isPresent());
    var missing = new JsonObject(Map.of("height", new JsonInteger(3)));
    assertTrue(spelling(declaration, new JsonArray(List.of(missing))).isEmpty());
    var badChoice =
        new JsonObject(Map.of("height", new JsonInteger(3), "style", new JsonString("other")));
    assertTrue(spelling(declaration, new JsonArray(List.of(badChoice))).isEmpty());
  }
}
