package org.assemblyengine.engine.render.asset;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/// Decides whether the game reads a model file: each value it reads from the model, from its
/// `display`, from its overrides and from its elements has its shape. The elements keep the value
/// rules of [ModelElementReader]. The model's `textures` entries are texts that are a reference or
/// a resource location, its `gui_light` is `front` or `side`, and its `parent` and its overrides
/// name resource locations.
///
/// Each of these is a value the game 1.20.1 refuses when it reads the file, whether or not the
/// asset steps reach the value. The game draws a `parent` it refuses as the missing model; a
/// selected model it refuses gives the cell no assets.
final class ModelFile {
  private static final int TRANSFORM_NUMBERS = 3;
  private static final String REFERENCE = "#";
  private static final Set<String> GUI_LIGHTS = Set.of("front", "side");
  // The members of `display` the game reads; it ignores any other.
  private static final List<String> CONTEXTS =
      List.of(
          "thirdperson_righthand",
          "thirdperson_lefthand",
          "firstperson_righthand",
          "firstperson_lefthand",
          "head",
          "gui",
          "ground",
          "fixed");
  private static final List<String> TRANSFORMS = List.of("rotation", "translation", "scale");

  private ModelFile() {}

  /// Whether the game reads this accepted model file, so it is not the missing model.
  static boolean readable(AssetJson.Obj model) {
    return model
            .member("parent")
            .map(parent ->
                parent instanceof AssetJson.Str(String name) && ResourceId.isLocation(name))
            .orElse(true)
        && model.member("textures").map(ModelFile::textures).orElse(true)
        && model.member("ambientocclusion").map(value -> text(value).isPresent()).orElse(true)
        && model
            .member("gui_light")
            .map(light -> light instanceof AssetJson.Str(String name) && GUI_LIGHTS.contains(name))
            .orElse(true)
        && model.member("display").map(ModelFile::display).orElse(true)
        && model.member("overrides").map(ModelFile::overrides).orElse(true)
        && model
            .member("elements")
            .map(elements ->
                elements instanceof AssetJson.Arr array && ModelElementReader.readable(array))
            .orElse(true);
  }

  /// Whether `textures` is an object whose every entry has text that is not empty and starts with
  /// `#` or is a resource location, as `BlockModel.Deserializer.getTextureMap` reads each entry.
  private static boolean textures(AssetJson value) {
    return value instanceof AssetJson.Obj object
        && object.members().values().stream()
            .map(ModelFile::entryText)
            .allMatch(text ->
                text.filter(
                        t -> !t.isEmpty() && (t.startsWith(REFERENCE) || ResourceId.isLocation(t)))
                    .isPresent());
  }

  /// The text of a texture entry: the text of a string, a number or a boolean, and of an array of
  /// exactly one item the text of that item, as `JsonArray.getAsString` reads it.
  private static Optional<String> entryText(AssetJson value) {
    return value instanceof AssetJson.Arr(List<AssetJson> items) && items.size() == 1
        ? entryText(items.getFirst())
        : text(value);
  }

  /// The text the game reads a value as where it wants a string: a string's characters, a number as
  /// the file writes it, and `true` or `false`. Any other value has none.
  private static Optional<String> text(AssetJson value) {
    return switch (value) {
      case AssetJson.Str(String chars) -> Optional.of(chars);
      case AssetJson.Num(String lexeme) -> Optional.of(lexeme);
      case AssetJson.Bool(boolean truth) -> Optional.of(Boolean.toString(truth));
      case AssetJson.Obj _, AssetJson.Arr _, AssetJson.Null _ -> Optional.empty();
    };
  }

  /// Whether `display` is an object whose members the game reads are each `null`, which it keeps as
  /// a `null` transform, or an object whose `rotation`, `translation` and `scale` are three numbers
  /// each.
  private static boolean display(AssetJson value) {
    return value instanceof AssetJson.Obj display
        && CONTEXTS.stream()
            .flatMap(context -> display.member(context).stream())
            .allMatch(transform ->
                transform instanceof AssetJson.Null
                    || (transform instanceof AssetJson.Obj object
                        && TRANSFORMS.stream()
                            .allMatch(name ->
                                !object.members().containsKey(name)
                                    || ModelElementReader.numbers(object, name, TRANSFORM_NUMBERS)
                                        .isPresent())));
  }

  /// Whether `overrides` is an array of objects, each with a `model` whose text is a resource
  /// location and a `predicate` of numbers named by resource locations.
  private static boolean overrides(AssetJson value) {
    return value instanceof AssetJson.Arr(List<AssetJson> items)
        && items.stream()
            .allMatch(item ->
                item instanceof AssetJson.Obj override
                    && override
                        .member("model")
                        .flatMap(ModelFile::text)
                        .filter(ResourceId::isLocation)
                        .isPresent()
                    && override.member("predicate").filter(ModelFile::predicate).isPresent());
  }

  /// Whether an override's `predicate` is an object whose every member is named by a resource
  /// location and has a number, as `ItemOverride.Deserializer.getPredicates` reads it.
  private static boolean predicate(AssetJson value) {
    return value instanceof AssetJson.Obj predicate
        && predicate.members().entrySet().stream()
            .allMatch(member ->
                ResourceId.isLocation(member.getKey())
                    && member.getValue() instanceof AssetJson.Num);
  }
}
