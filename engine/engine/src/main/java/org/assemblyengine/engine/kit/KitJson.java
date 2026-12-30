package org.assemblyengine.engine.kit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.LongStream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.extension.api.space.BlockState;

/// A kit as `contracts/schemas/kit.schema.json` has it.
public final class KitJson {
  private KitJson() {}

  /// The kit with every list in the order of the file.
  public static JsonObject of(Kit kit) {
    var members =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "name", new JsonString(kit.name()),
                "version", new JsonInteger(kit.version()),
                "roles", array(kit.roles(), KitJson::role),
                "legend", array(kit.legend(), KitJson::letter),
                "braces", array(kit.braces(), KitJson::brace),
                "sections", array(kit.sections(), KitJson::section),
                "parts", array(kit.parts(), KitJson::part)));
    if (!kit.surfaces().isEmpty()) {
      members.put("surfaces", array(kit.surfaces(), KitJson::surface));
    }
    return new JsonObject(members);
  }

  /// Only the partial variants are written here. The role supplies the full block.
  private static JsonValue surface(Kit.Surface surface) {
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(surface.name()),
            "variants",
            array(
                surface.variants(),
                variant ->
                    new JsonObject(
                        Map.of(
                            "block",
                            block(variant.block()),
                            "height",
                            new JsonString(
                                variant.height().numerator()
                                    + "/"
                                    + variant.height().denominator()))))));
  }

  private static JsonValue role(Kit.Role role) {
    return new JsonObject(
        Map.of("name", new JsonString(role.name()), "block", block(role.block())));
  }

  private static JsonValue letter(Kit.Letter letter) {
    return new JsonObject(
        Map.of("letter", new JsonString(letter.letter()), "paint", new JsonString(letter.paint())));
  }

  /// A brace with its block for each of the four slopes.
  private static JsonValue brace(Kit.Brace brace) {
    return new JsonObject(
        Map.of(
            "name", new JsonString(brace.name()),
            "flat", block(brace.flat()),
            "gentle", block(brace.gentle()),
            "diagonal", block(brace.diagonal()),
            "steep", block(brace.steep())));
  }

  /// A section with its width and height beside its cells, a null for each empty one.
  private static JsonValue section(Kit.Section section) {
    return new JsonObject(
        Map.of(
            "name", new JsonString(section.name()),
            "bay", new JsonInteger(section.bay()),
            "at", integers(section.column(), section.row()),
            "width", new JsonInteger(section.width()),
            "height", new JsonInteger(section.height()),
            "cells",
                array(
                    section.cells(),
                    row ->
                        array(
                            row,
                            square ->
                                square
                                    .paint()
                                    .<JsonValue>map(JsonString::new)
                                    .orElse(JsonNull.NULL)))));
  }

  /// A part, with `else` only when it has one.
  private static JsonValue part(Kit.Part part) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("name", new JsonString(part.name()));
    members.put("cells", array(part.cells(), KitJson::cell));
    part.fallback().ifPresent(name -> members.put("else", new JsonString(name)));
    return new JsonObject(members);
  }

  /// A cell of a part, at its place forward, up and right.
  private static JsonValue cell(Kit.Cell cell) {
    return new JsonObject(
        Map.of(
            "at",
            integers(cell.forward(), cell.up(), cell.right()),
            "role",
            new JsonString(cell.role())));
  }

  /// A block as its id and the properties its text gives.
  public static JsonValue block(BlockState block) {
    var properties = new LinkedHashMap<String, JsonValue>();
    block.properties().forEach((name, value) -> properties.put(name, new JsonString(value)));
    return new JsonObject(
        Map.of("id", new JsonString(block.block()), "properties", new JsonObject(properties)));
  }

  private static JsonValue integers(long... values) {
    return new JsonArray(LongStream.of(values).<JsonValue>mapToObj(JsonInteger::new).toList());
  }

  private static <T> JsonValue array(List<T> items, Function<T, JsonValue> json) {
    return new JsonArray(items.stream().map(json).toList());
  }
}
