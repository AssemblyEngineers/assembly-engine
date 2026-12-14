package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// The values and source locations retained after binding.
class BindingProjectionTest {
  @Test
  void numbersKeepTheirFormAndOptionalMembersStayAbsent() {
    var declared =
        Map.of(
            "whole", Kinds.Declared.required(Kinds.Type.NUMBER),
            "decimal", Kinds.Declared.required(Kinds.Type.NUMBER),
            "fraction", Kinds.Declared.required(Kinds.Type.NUMBER),
            "optional", new Kinds.Declared(Kinds.Type.NUMBER, true, List.of(), List.of(), false));
    var kinds =
        TestSites.declaredKinds(Map.of("example.test", Map.of("sample", declared)), Map.of());
    String site =
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.test\"] }";
    String design = "# 😀\nsample one { whole = -4 decimal = 1.2300 fraction = 2/12 }";
    var files =
        Map.of(
            "site.ae",
            site.getBytes(StandardCharsets.UTF_8),
            "design.ae",
            design.getBytes(StandardCharsets.UTF_8));

    var held =
        SiteCheck.inspect(files, kinds, _ -> true).elements().orElseThrow().getFirst().members();

    assertEquals(new JsonString("-4"), held.get("whole").value());
    assertEquals(new JsonString("1.23"), held.get("decimal").value());
    assertEquals(new JsonString("1/6"), held.get("fraction").value());
    assertEquals(new Place.Position("design.ae", 2, 35), held.get("decimal").start());
    assertFalse(held.containsKey("optional"));
    assertThrows(UnsupportedOperationException.class, () -> held.clear());
  }

  @Test
  void choiceValueUsesTheTextOfTheWord() {
    var choice = new Kinds.Declared(Kinds.Type.CHOICE, false, List.of("a_b"), List.of(), false);
    var kinds =
        TestSites.declaredKinds(
            Map.of("example.test", Map.of("sample", Map.of("mode", choice))), Map.of());
    String site =
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.test\"] }";
    String design = "sample one { mode = a_b }";
    var files =
        Map.of(
            "site.ae",
            site.getBytes(StandardCharsets.UTF_8),
            "design.ae",
            design.getBytes(StandardCharsets.UTF_8));

    var held =
        SiteCheck.inspect(files, kinds, _ -> true).elements().orElseThrow().getFirst().members();

    assertEquals(new JsonString("a_b"), held.get("mode").value());
  }

  @Test
  void everyOtherDeclaredShapeIsCaptured() {
    var kinds =
        TestSites.kinds(
            Map.of(
                "example.test",
                Map.of(
                    "sample",
                    Map.of(
                        "integer",
                        Kinds.Type.INTEGER,
                        "block",
                        Kinds.Type.RESOURCE_ID,
                        "target",
                        Kinds.Type.ELEMENT,
                        "targets",
                        Kinds.Type.ELEMENTS,
                        "file",
                        Kinds.Type.DATA_FILE,
                        "box",
                        Kinds.Type.BOX,
                        "points",
                        Kinds.Type.POSITIONS))));
    String site =
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"example.test\"] }";
    String design =
        "sample one { integer = -9223372036854775808 block = \"town:stone\" "
            + "target = one targets = [one, two] file = \"shape.json\" "
            + "box = { min = [0, 1, 2] max = [3, 4, 5] } points = [[1, 2, 3], [4, 5, 6]] }";
    var files =
        Map.of(
            "site.ae",
            site.getBytes(StandardCharsets.UTF_8),
            "design.ae",
            design.getBytes(StandardCharsets.UTF_8));

    var held =
        SiteCheck.inspect(files, kinds, _ -> true).elements().orElseThrow().getFirst().members();

    assertEquals(
        new org.assemblyengine.canonical.json.JsonInteger(Long.MIN_VALUE),
        held.get("integer").value());
    assertEquals(new JsonString("town:stone"), held.get("block").value());
    assertEquals(new JsonString("one"), held.get("target").value());
    assertEquals(
        new org.assemblyengine.canonical.json.JsonArray(
            List.of(new JsonString("one"), new JsonString("two"))),
        held.get("targets").value());
    assertEquals(new JsonString("shape.json"), held.get("file").value());
    var box = (org.assemblyengine.canonical.json.JsonObject) held.get("box").value();
    assertEquals(
        new org.assemblyengine.canonical.json.JsonArray(
            List.of(
                new org.assemblyengine.canonical.json.JsonInteger(3),
                new org.assemblyengine.canonical.json.JsonInteger(4),
                new org.assemblyengine.canonical.json.JsonInteger(5))),
        box.members().get("max"));
    var points = (org.assemblyengine.canonical.json.JsonArray) held.get("points").value();
    assertEquals(2, points.elements().size());
    assertThrows(UnsupportedOperationException.class, () -> points.elements().clear());
  }
}
