package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Spliterator;
import org.junit.jupiter.api.Test;

/// Pins the value rules as the value types enforce them: a string with a lone surrogate and a value
/// nested deeper than 512 cannot be built, so the writer is never given a non-value.
class ValueRulesTest {
  private static final String LONE_HIGH = Character.toString((char) 0xD800);
  private static final String LONE_LOW = Character.toString((char) 0xDC00);

  @Test
  void loneSurrogateReportsTheFirstUnpairedUtf16Index() {
    assertEquals(OptionalInt.empty(), JsonString.loneSurrogate(""));
    assertEquals(OptionalInt.empty(), JsonString.loneSurrogate("valid 😀 text"));
    assertEquals(OptionalInt.of(0), JsonString.loneSurrogate(LONE_HIGH));
    assertEquals(OptionalInt.of(0), JsonString.loneSurrogate(LONE_LOW));
    assertEquals(OptionalInt.of(3), JsonString.loneSurrogate("a😀" + LONE_LOW + LONE_HIGH));
  }

  @Test
  void aStringCannotHoldALoneSurrogate() {
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_HIGH));
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_LOW));
    assertThrows(IllegalArgumentException.class, () -> new JsonString("a" + LONE_HIGH + "b"));
    // A low surrogate before a high one pairs neither.
    assertThrows(IllegalArgumentException.class, () -> new JsonString(LONE_LOW + LONE_HIGH));
    assertEquals(
        "the string holds a lone surrogate at index 1, which a JSON string cannot hold",
        assertThrows(IllegalArgumentException.class, () -> new JsonString("a" + LONE_HIGH))
            .getMessage());
  }

  @Test
  void aStringCanHoldASurrogatePairAndTheNoncharacters() {
    String pair = Character.toString(0x1F600);
    String noncharacters =
        Character.toString(0xFDD0) + Character.toString(0xFFFE) + Character.toString(0xFFFF);

    assertDoesNotThrow(() -> new JsonString(pair));
    assertDoesNotThrow(() -> new JsonString(noncharacters));
    assertDoesNotThrow(() -> new JsonString(Character.toString(0x10FFFF)));
  }

  @Test
  void anObjectKeyCannotHoldALoneSurrogate() {
    Map<String, JsonValue> members = Map.of(LONE_HIGH, JsonNull.NULL);

    assertThrows(IllegalArgumentException.class, () -> new JsonObject(members));
  }

  @Test
  void keysAreTheSameExactlyWhenTheyHaveTheSameCodePoints() {
    var object = new JsonObject(Map.of("é", JsonNull.NULL, "é", JsonNull.NULL));

    assertEquals(2, object.members().size());
  }

  @Test
  void aValueNestedFiveHundredTwelveDeepIsAValue() {
    assertEquals(512, nestedArrays(512).depth());
    assertEquals(512, nestedObjects(512).depth());
  }

  @Test
  void aValueNestedFiveHundredThirteenDeepIsRefused() {
    String message = "a value is nested 513 deep, more than 512";
    assertEquals(
        message,
        assertThrows(IllegalArgumentException.class, () -> nestedArrays(513)).getMessage());
    assertEquals(
        message,
        assertThrows(IllegalArgumentException.class, () -> nestedObjects(513)).getMessage());
  }

  @Test
  void sharedChildrenCountAtEachBoundaryWithoutExpandingTheirDescendants() {
    JsonValue child = JsonNull.NULL;
    for (int depth = 1; depth <= JsonValue.MAX_DEPTH; depth++) {
      child = new JsonArray(List.of(child, child));
      assertEquals(depth, child.depth());
    }
    JsonValue full = child;
    assertThrows(IllegalArgumentException.class, () -> new JsonObject(Map.of("child", full)));
  }

  @Test
  void directChildDepthsAgreeWithRecursiveTraversal() {
    for (int seed = 0; seed < 1000; seed++) {
      var value = new ValueGenerator(seed).container(6);
      assertEquals(recursiveDepth(value), value.depth(), "seed " + seed);
    }
  }

  private static int recursiveDepth(JsonValue value) {
    Collection<JsonValue> children;
    if (value instanceof JsonArray array) children = array.elements();
    else if (value instanceof JsonObject object) children = object.members().values();
    else return 0;
    int deepest = 0;
    for (var child : children) deepest = Math.max(deepest, recursiveDepth(child));
    return deepest + 1;
  }

  @Test
  void shortArraysKeepPrivateStorageAndRejectNullLookups() {
    var source = new ArrayList<JsonValue>();
    for (var next : List.of(JsonNull.NULL, JsonBoolean.TRUE, new JsonInteger(1))) {
      var array = new JsonArray(source);
      var values = array.elements();
      var untyped = values.toArray();
      var typed = values.toArray(JsonValue[]::new);
      if (!source.isEmpty()) {
        untyped[0] = JsonBoolean.FALSE;
        typed[0] = JsonBoolean.FALSE;
      }
      assertEquals(source, values);
      assertEquals(source.hashCode(), values.hashCode());
      assertThrows(NullPointerException.class, () -> values.contains(null));
      assertThrows(NullPointerException.class, () -> values.indexOf(null));
      assertThrows(NullPointerException.class, () -> values.lastIndexOf(null));
      assertThrows(UnsupportedOperationException.class, () -> values.add(JsonBoolean.TRUE));
      source.add(next);
      assertEquals(source.size() - 1, values.size());
    }
  }

  @Test
  void objectViewsKeepCodePointOrderInTheirSpliterators() {
    var object = new JsonObject(Map.of("😀", JsonBoolean.TRUE, "\uE000", JsonBoolean.FALSE));
    var members = object.members();
    assertTrue(members.keySet().spliterator().hasCharacteristics(Spliterator.ORDERED));
    assertTrue(members.values().spliterator().hasCharacteristics(Spliterator.ORDERED));
    assertEquals(List.of("\uE000", "😀"), members.keySet().parallelStream().toList());
    assertEquals(
        List.of(JsonBoolean.FALSE, JsonBoolean.TRUE), members.values().parallelStream().toList());
  }

  @Test
  void reusedContainersAreImmutableAndKeepTheirValueSemantics() {
    var child = new JsonArray(List.of(JsonNull.NULL));
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("z", child);
    members.put("a", JsonBoolean.TRUE);
    var object = new JsonObject(members);
    members.clear();

    assertEquals(List.of("a", "z"), List.copyOf(object.members().keySet()));
    assertThrows(
        UnsupportedOperationException.class, () -> child.elements().set(0, JsonBoolean.TRUE));
    assertThrows(UnsupportedOperationException.class, () -> object.members().put("b", child));
    var entry = object.members().entrySet().iterator().next();
    assertThrows(UnsupportedOperationException.class, () -> entry.setValue(child));
    assertThrows(UnsupportedOperationException.class, () -> object.members().keySet().remove("a"));
    assertThrows(
        UnsupportedOperationException.class, () -> object.members().values().remove(child));
    assertThrows(UnsupportedOperationException.class, () -> object.members().entrySet().clear());
    assertThrows(UnsupportedOperationException.class, () -> child.elements().subList(0, 1).clear());
    var iterator = child.elements().iterator();
    iterator.next();
    assertThrows(UnsupportedOperationException.class, iterator::remove);
    var keys = object.members().keySet().iterator();
    keys.next();
    assertThrows(UnsupportedOperationException.class, keys::remove);
    assertThrows(
        UnsupportedOperationException.class,
        () -> object.members().replaceAll((key, value) -> child));
    assertThrows(
        UnsupportedOperationException.class,
        () -> object.members().compute("a", (key, value) -> child));
    assertThrows(
        UnsupportedOperationException.class, () -> child.elements().replaceAll(value -> child));
    var copy = new JsonObject(object.members());
    assertEquals(object, copy);
    assertEquals(object.hashCode(), copy.hashCode());
    assertEquals(2, copy.depth());
    assertEquals(child, new JsonArray(child.elements()));
    var invalid = new ArrayList<JsonValue>();
    invalid.add(child);
    invalid.add(null);
    assertThrows(NullPointerException.class, () -> new JsonArray(invalid));
    members.put("a", null);
    assertThrows(NullPointerException.class, () -> new JsonObject(members));
  }

  @Test
  void depthCountsContainersAndIsZeroForScalars() {
    var inner = new JsonArray(List.of());
    var mixed =
        new JsonObject(
            Map.of("a", JsonNull.NULL, "b", new JsonArray(List.of(inner, JsonNull.NULL))));

    assertEquals(0, JsonNull.NULL.depth());
    assertEquals(0, new JsonInteger(7).depth());
    assertEquals(0, new JsonString("s").depth());
    assertEquals(1, inner.depth());
    assertEquals(1, new JsonObject(Map.of()).depth());
    assertEquals(3, mixed.depth());
  }

  @Test
  void anArrayKeepsTheElementsItWasBuiltFrom() {
    var elements = new ArrayList<JsonValue>(List.of(new JsonInteger(1)));
    var array = new JsonArray(elements);

    elements.add(new JsonInteger(2));

    assertEquals(List.of(new JsonInteger(1)), array.elements());
  }

  private static JsonValue nestedArrays(int depth) {
    JsonValue value = new JsonArray(List.of());
    for (int i = 1; i < depth; i++) {
      value = new JsonArray(List.of(value));
    }
    return value;
  }

  private static JsonValue nestedObjects(int depth) {
    JsonValue value = new JsonObject(Map.of());
    for (int i = 1; i < depth; i++) {
      value = new JsonObject(Map.of("k", value));
    }
    return value;
  }
}
