package org.assemblyengine.engine.render.asset;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/// Selects the models a block state file chooses for the properties of a content.
///
/// A shape the selection does not describe, such as a selected value with no `model`, gives the
/// cell no assets, and so do a `when` of a form the game refuses, in any part, and an `x` or `y`
/// the game has no rotation for, in any variant.
final class Selection {
  private static final String PAIR_SEPARATOR = ",";
  private static final String VALUE_SEPARATOR = "\\|";
  private static final String NEGATION = "!";
  private static final String OR = "OR";
  private static final String AND = "AND";
  private static final int NO_LIMIT = -1;
  private static final int NO_TURN = 0;
  private static final int RIGHT_ANGLE = 90;

  /// A model a block state file selects and how it turns the model.
  ///
  /// @param model the model's resource
  /// @param orientation the `x`, `y` and `uvlock` of the selected object
  record Choice(ResourceId model, Orientation orientation) {}

  private Selection() {}

  /// The models the block state file selects, or nothing when it has not exactly one of `variants`
  /// and `multipart`, an object of any variant has an `x` or `y` that is not a right angle, it
  /// selects no model, or it selects a value that names none.
  static Optional<List<Choice>> select(AssetJson.Obj state, Map<String, String> properties) {
    Optional<AssetJson> variants = state.member("variants");
    Optional<AssetJson> multipart = state.member("multipart");
    if (variants.isPresent() == multipart.isPresent()) {
      return Optional.empty();
    }
    if (variants.isPresent()) {
      return variants.get() instanceof AssetJson.Obj object
              && object.members().values().stream().allMatch(Selection::rightAngles)
          ? fromVariants(object, properties).map(List::of)
          : Optional.empty();
    }
    return multipart.flatMap(parts ->
        parts instanceof AssetJson.Arr array ? fromMultipart(array, properties) : Optional.empty());
  }

  /// The model of the first member of `variants` in file order whose name the properties hold. It
  /// wins even when its value names no model, since the selection takes that member's value and not
  /// the next one that would work.
  private static Optional<Choice> fromVariants(
      AssetJson.Obj variants, Map<String, String> properties) {
    for (Map.Entry<String, AssetJson> variant : variants.members().entrySet()) {
      if (nameHeld(variant.getKey(), properties)) {
        return choice(variant.getValue());
      }
    }
    return Optional.empty();
  }

  /// The models of every part of `multipart` with no `when` or with one the properties meet, in
  /// file order, and nothing when a part is not an object, a `when` or an `apply` of any part is of
  /// a form the game refuses, a selected part names no model or no part is selected.
  private static Optional<List<Choice>> fromMultipart(
      AssetJson.Arr parts, Map<String, String> properties) {
    // The game reads every part whole before it selects any, so a part that would not be selected
    // still refuses the file.
    for (AssetJson item : parts.items()) {
      if (!(item instanceof AssetJson.Obj part)
          || part.member("when").filter(when -> !readable(when)).isPresent()
          || part.member("apply").filter(apply -> !rightAngles(apply)).isPresent()) {
        return Optional.empty();
      }
    }

    var choices = new ArrayList<Choice>();
    for (AssetJson item : parts.items()) {
      var part = (AssetJson.Obj) item;
      Optional<AssetJson> when = part.member("when");
      if (when.filter(condition -> !met((AssetJson.Obj) condition, properties)).isPresent()) {
        continue;
      }

      Optional<Choice> chosen = part.member("apply").flatMap(Selection::choice);
      if (chosen.isEmpty()) {
        return Optional.empty();
      }

      choices.add(chosen.get());
    }

    return choices.isEmpty() ? Optional.empty() : Optional.of(choices);
  }

  /// Whether a variant name is empty or is `name=value` pairs joined by `,`, each of which the
  /// properties hold.
  private static boolean nameHeld(String name, Map<String, String> properties) {
    if (name.isEmpty()) {
      return true;
    }
    for (String pair : name.split(PAIR_SEPARATOR, NO_LIMIT)) {
      int equals = pair.indexOf('=');
      if (equals < 0
          || !pair.substring(equals + 1).equals(properties.get(pair.substring(0, equals)))) {
        return false;
      }
    }
    return true;
  }

  /// Whether a `when`, and every item of an `OR` or `AND` within it, is of a form the game reads:
  /// an object with a member, whose only member, when it is `OR` or `AND`, is an array. Every item
  /// is read, whether or not an earlier one decides the `when`.
  private static boolean readable(AssetJson when) {
    if (!(when instanceof AssetJson.Obj object) || object.members().isEmpty()) {
      return false;
    }
    Map.Entry<String, AssetJson> first = object.members().firstEntry();
    if (object.members().size() == 1 && (first.getKey().equals(OR) || first.getKey().equals(AND))) {
      return first.getValue() instanceof AssetJson.Arr items
          && items.items().stream().allMatch(Selection::readable);
    }
    return true;
  }

  /// Whether a `when` that [#readable] accepts is met: its only member is `OR` with an array of
  /// which one item is met, or `AND` with an array of which every item is met, or else each member
  /// is met.
  private static boolean met(AssetJson.Obj when, Map<String, String> properties) {
    if (when.members().size() == 1) {
      Map.Entry<String, AssetJson> only = when.members().firstEntry();
      if (only.getValue() instanceof AssetJson.Arr items) {
        if (only.getKey().equals(OR)) {
          return items.items().stream().anyMatch(item -> met((AssetJson.Obj) item, properties));
        }
        if (only.getKey().equals(AND)) {
          return items.items().stream().allMatch(item -> met((AssetJson.Obj) item, properties));
        }
      }
    }
    return when.members().entrySet().stream()
        .allMatch(member -> memberMet(member.getKey(), member.getValue(), properties));
  }

  /// Whether a member of a `when` is met: its value is a string of values joined by `|` and the
  /// properties give the name one of them, or the string starts with `!` and the properties give
  /// the name a value that is none of them.
  private static boolean memberMet(String name, AssetJson value, Map<String, String> properties) {
    String given = properties.get(name);
    if (given == null || !(value instanceof AssetJson.Str(String wanted))) {
      return false;
    }
    boolean negated = wanted.startsWith(NEGATION);
    String values = negated ? wanted.substring(NEGATION.length()) : wanted;
    boolean listed = List.of(values.split(VALUE_SEPARATOR, NO_LIMIT)).contains(given);
    return listed != negated;
  }

  /// Whether every object of a value of `variants` or of an `apply`, the value itself or an item of
  /// its array, has an `x` and a `y` that are multiples of 90 where they are integers, since the
  /// game reads every one of them and has no rotation for any other. A value of another shape is
  /// left to [#choice], which reads only the selected one.
  private static boolean rightAngles(AssetJson value) {
    List<AssetJson> objects = value instanceof AssetJson.Arr array ? array.items() : List.of(value);
    return objects.stream()
        .allMatch(item ->
            !(item instanceof AssetJson.Obj object)
                || (rightAngle(object.integer("x", NO_TURN))
                    && rightAngle(object.integer("y", NO_TURN))));
  }

  private static boolean rightAngle(OptionalInt turn) {
    return turn.isEmpty() || turn.getAsInt() % RIGHT_ANGLE == 0;
  }

  /// The model a selected value names: an array selects its first item, and an object names its
  /// `model`, turned by its `x`, `y` and `uvlock`.
  private static Optional<Choice> choice(AssetJson selected) {
    AssetJson value = selected;
    if (value instanceof AssetJson.Arr array) {
      if (array.items().isEmpty()) {
        return Optional.empty();
      }
      value = array.items().getFirst();
    }

    if (!(value instanceof AssetJson.Obj object)
        || !(object.members().get("model") instanceof AssetJson.Str(String model))) {
      return Optional.empty();
    }
    OptionalInt x = object.integer("x", NO_TURN);
    OptionalInt y = object.integer("y", NO_TURN);
    AssetJson uvlock = object.members().get("uvlock");
    if (x.isEmpty() || y.isEmpty() || (uvlock != null && !(uvlock instanceof AssetJson.Bool))) {
      return Optional.empty();
    }

    boolean locked = uvlock instanceof AssetJson.Bool(boolean flag) && flag;
    return Optional.of(
        new Choice(ResourceId.parse(model), new Orientation(x.getAsInt(), y.getAsInt(), locked)));
  }
}
