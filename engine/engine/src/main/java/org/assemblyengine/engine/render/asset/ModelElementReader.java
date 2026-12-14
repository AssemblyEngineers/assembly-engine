package org.assemblyengine.engine.render.asset;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SequencedMap;
import java.util.Set;
import java.util.function.Function;

/// Reads the `elements` array of a model into [ModelElement]s, resolving the texture of every face.
///
/// An element or a face that is not of the shape the model format gives it, such as a `from` that
/// is not three numbers, gives the cell no assets. So does a value of the right shape that the game
/// refuses: a face named for no direction, a `faces` object with no member, an `axis` other than
/// `x`, `y` or `z` in either case, an `angle` other than 0, 22.5, -22.5, 45 and -45, a face
/// `rotation` other than 0, 90, 180 and 270, and a corner coordinate below -16 or above 32.
final class ModelElementReader {
  private static final int CORNER_NUMBERS = 3;
  private static final int UV_NUMBERS = 4;
  private static final int NO_TURN = 0;
  private static final int NO_TINT = -1;
  private static final Set<Integer> FACE_TURNS = Set.of(0, 90, 180, 270);
  private static final BigDecimal LEAST_CORNER = new BigDecimal("-16");
  private static final BigDecimal GREATEST_CORNER = new BigDecimal("32");
  private static final Set<String> FACES = Set.of("down", "up", "north", "south", "west", "east");
  private static final Set<String> AXES = Set.of("x", "y", "z", "X", "Y", "Z");
  private static final List<BigDecimal> ANGLES =
      List.of(
          new BigDecimal("-45"),
          new BigDecimal("-22.5"),
          BigDecimal.ZERO,
          new BigDecimal("22.5"),
          new BigDecimal("45"));

  private ModelElementReader() {}

  /// The elements of the array, or nothing when one of them is unreadable or a face names a texture
  /// that `textures` does not resolve. `textures` maps a face's `texture` member to the texture
  /// resource it names, whose archive entry the face then draws.
  static Optional<List<ModelElement>> read(
      AssetJson.Arr array, Function<String, Optional<ResourceId>> textures) {
    var elements = new ArrayList<ModelElement>();
    for (AssetJson item : array.items()) {
      Optional<ModelElement> element = element(item, textures);
      if (element.isEmpty()) {
        return Optional.empty();
      }
      elements.add(element.get());
    }

    return Optional.of(elements);
  }

  /// Whether every element of the array has its shape and keeps the value rules named on the class,
  /// whatever its faces' textures name, as a model needs to be readable.
  static boolean readable(AssetJson.Arr array) {
    return read(array, reference -> Optional.of(ResourceId.parse(reference))).isPresent();
  }

  /// One element: its corners, its shade, its rotation and its faces, all of the shape the model
  /// format gives.
  private static Optional<ModelElement> element(
      AssetJson json, Function<String, Optional<ResourceId>> textures) {
    if (!(json instanceof AssetJson.Obj object)) {
      return Optional.empty();
    }
    Optional<List<AssetJson.Num>> from =
        numbers(object, "from", CORNER_NUMBERS).filter(ModelElementReader::bounded);
    Optional<List<AssetJson.Num>> to =
        numbers(object, "to", CORNER_NUMBERS).filter(ModelElementReader::bounded);
    AssetJson shade = object.members().get("shade");
    Optional<ModelElement.Rotation> rotation = rotation(object);
    Optional<SequencedMap<String, ModelElement.Face>> faces = faces(object, textures);

    if (from.isEmpty()
        || to.isEmpty()
        || (shade != null && !(shade instanceof AssetJson.Bool))
        || rotation.isEmpty()
        || faces.isEmpty()) {
      return Optional.empty();
    }

    // An element without `shade` is shaded, as the game reads it.
    boolean shaded = !(shade instanceof AssetJson.Bool(boolean value)) || value;
    return Optional.of(
        new ModelElement(
            from.get(), to.get(), shaded, rotation.get(), faces.get(), numbersInRange(object)));
  }

  /// Whether the numbers of a readable element that a scene tile bounds are each in range by their
  /// text: its `from` and `to`, its rotation's `origin` and the `uv` of each face that has one.
  private static boolean numbersInRange(AssetJson.Obj element) {
    var bounded = new ArrayList<AssetJson>();
    bounded.add(element.members().get("from"));
    bounded.add(element.members().get("to"));
    if (element.members().get("rotation") instanceof AssetJson.Obj rotation) {
      bounded.add(rotation.members().get("origin"));
    }

    if (element.members().get("faces") instanceof AssetJson.Obj faces) {
      for (AssetJson face : faces.members().values()) {
        if (face instanceof AssetJson.Obj object && object.members().containsKey("uv")) {
          bounded.add(object.members().get("uv"));
        }
      }
    }
    return bounded.stream().allMatch(ModelNumbers::inRange);
  }

  /// Whether each coordinate of a corner is from -16 to 32 by its exact decimal text.
  private static boolean bounded(List<AssetJson.Num> corner) {
    return corner.stream()
        .allMatch(c -> c.compareTo(LEAST_CORNER) >= 0 && c.compareTo(GREATEST_CORNER) <= 0);
  }

  /// The element's `rotation`, none when it has no such member, and nothing when the member is not
  /// an origin, an axis and an angle with an optional `rescale`, or when the game has no turn for
  /// the axis or the angle. The angle is compared by value, so `-2.25e1` is `-22.5`.
  private static Optional<ModelElement.Rotation> rotation(AssetJson.Obj element) {
    if (!element.members().containsKey("rotation")) {
      return Optional.of(new ModelElement.None());
    }
    if (!(element.members().get("rotation") instanceof AssetJson.Obj object)) {
      return Optional.empty();
    }

    Optional<List<AssetJson.Num>> origin = numbers(object, "origin", CORNER_NUMBERS);
    AssetJson rescale = object.members().get("rescale");
    if (origin.isEmpty()
        || !(object.members().get("axis") instanceof AssetJson.Str(String axis))
        || !(object.members().get("angle") instanceof AssetJson.Num angle)
        || (rescale != null && !(rescale instanceof AssetJson.Bool))
        || !AXES.contains(axis)
        || ANGLES.stream().noneMatch(known -> angle.compareTo(known) == 0)) {
      return Optional.empty();
    }

    boolean rescaled = rescale instanceof AssetJson.Bool(boolean value) && value;
    return Optional.of(new ModelElement.About(origin.get(), axis, angle, rescaled));
  }

  /// The element's faces in file order, and nothing when it has no `faces` object, the object has
  /// no member, or a face is unreadable or named for no direction.
  private static Optional<SequencedMap<String, ModelElement.Face>> faces(
      AssetJson.Obj element, Function<String, Optional<ResourceId>> textures) {
    if (!(element.members().get("faces") instanceof AssetJson.Obj object)
        || object.members().isEmpty()) {
      return Optional.empty();
    }

    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (var entry : object.members().entrySet()) {
      Optional<ModelElement.Face> face = face(entry.getValue(), textures);
      if (face.isEmpty() || !FACES.contains(entry.getKey())) {
        return Optional.empty();
      }
      faces.put(entry.getKey(), face.get());
    }

    return Optional.of(faces);
  }

  /// One face, with its texture resolved and the members it leaves out given the values the record
  /// documents.
  private static Optional<ModelElement.Face> face(
      AssetJson json, Function<String, Optional<ResourceId>> textures) {
    if (!(json instanceof AssetJson.Obj object)
        || !(object.members().get("texture") instanceof AssetJson.Str(String reference))) {
      return Optional.empty();
    }

    Optional<ResourceId> texture = textures.apply(reference);
    Optional<List<AssetJson.Num>> uvNumbers =
        object.members().containsKey("uv")
            ? numbers(object, "uv", UV_NUMBERS)
            : Optional.of(List.of());
    AssetJson cullface = object.members().get("cullface");
    OptionalInt rotation = object.integer("rotation", NO_TURN);
    OptionalInt tintindex = object.integer("tintindex", NO_TINT);

    if (texture.isEmpty()
        || uvNumbers.isEmpty()
        || (cullface != null && !(cullface instanceof AssetJson.Str))
        || rotation.isEmpty()
        || !FACE_TURNS.contains(rotation.getAsInt())
        || tintindex.isEmpty()) {
      return Optional.empty();
    }

    String culled = cullface instanceof AssetJson.Str(String side) ? side : "";
    return Optional.of(
        new ModelElement.Face(
            texture.get().textureEntry(),
            texture.get().text(),
            uvNumbers.get(),
            culled,
            rotation.getAsInt(),
            tintindex.getAsInt()));
  }

  /// The numbers of the member of this name when it is an array of exactly `count` numbers, or
  /// nothing for any other value or none.
  static Optional<List<AssetJson.Num>> numbers(AssetJson.Obj object, String name, int count) {
    if (!(object.members().get(name) instanceof AssetJson.Arr array)
        || array.items().size() != count) {
      return Optional.empty();
    }

    var numbers = new ArrayList<AssetJson.Num>();
    for (AssetJson item : array.items()) {
      if (!(item instanceof AssetJson.Num value)) {
        return Optional.empty();
      }
      numbers.add(value);
    }

    return Optional.of(numbers);
  }
}
