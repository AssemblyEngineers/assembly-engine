package org.assemblyengine.engine.render.scene;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.DesignCells;

/// The parts of their parameters the scene requests share: a box of whole numbers, which must lie
/// inside the world's limits with its minimum not past its maximum, and the identity of a compile.
final class SceneParams {
  // The most a coordinate of a box may be away from the origin.
  private static final long LIMIT = 30_000_000;
  private static final Pattern IDENTITY = Pattern.compile("[0-9a-f]{64}");
  private static final int AXES = 3;

  private SceneParams() {}

  /// A corner of a box.
  private record Corner(long x, long y, long z) {
    // Compared on both sides, since the absolute value of the least long is negative.
    boolean within(long limit) {
      return Math.min(x, Math.min(y, z)) >= -limit && Math.max(x, Math.max(y, z)) <= limit;
    }
  }

  /// A box of the right shape, whose corners are not yet checked against each other or the limits.
  record Box(Corner min, Corner max) {
    /// The region of the box, or nothing when a minimum is past its maximum or a coordinate is out
    /// of range.
    Optional<DesignCells.Region> region() {
      boolean ordered = min.x <= max.x && min.y <= max.y && min.z <= max.z;
      if (!ordered || !min.within(LIMIT) || !max.within(LIMIT)) {
        return Optional.empty();
      }

      return Optional.of(new DesignCells.Region(min.x, min.y, min.z, max.x, max.y, max.z));
    }
  }

  /// Whether a text is the identity of a compile, 64 lowercase hexadecimal digits.
  static boolean isIdentity(String text) {
    return IDENTITY.matcher(text).matches();
  }

  /// The box of a value that is an object of exactly `max` and `min`, each three whole numbers, or
  /// nothing for any other value.
  static Optional<Box> box(JsonValue value) {
    if (!(value instanceof JsonObject region) || region.members().size() != 2) {
      return Optional.empty();
    }

    Optional<Corner> min =
        Optional.ofNullable(region.members().get("min")).flatMap(SceneParams::corner);
    Optional<Corner> max =
        Optional.ofNullable(region.members().get("max")).flatMap(SceneParams::corner);
    return min.isEmpty() || max.isEmpty()
        ? Optional.empty()
        : Optional.of(new Box(min.get(), max.get()));
  }

  /// The corner an array of exactly three whole numbers gives, or nothing for any other value.
  private static Optional<Corner> corner(JsonValue value) {
    if (!(value instanceof JsonArray(List<JsonValue> numbers)) || numbers.size() != AXES) {
      return Optional.empty();
    }

    if (numbers.get(0) instanceof JsonInteger(long x)
        && numbers.get(1) instanceof JsonInteger(long y)
        && numbers.get(2) instanceof JsonInteger(long z)) {
      return Optional.of(new Corner(x, y, z));
    }

    return Optional.empty();
  }
}
