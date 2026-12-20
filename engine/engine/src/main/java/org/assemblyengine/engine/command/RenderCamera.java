package org.assemblyengine.engine.command;

/// Where `ae render` moves its eye from a view's own pose, in whole numbers so that no floating
/// point value reaches the command line or the record. The default camera is the view's own pose.
///
/// @param orbit degrees clockwise seen from above, 0 to 359
/// @param tilt degrees the eye is raised, or lowered when negative, -90 to 90
/// @param distance the percent of the view's own distance from its target, 1 to 400
/// @param shiftX cells the target moves east, within the world's limit
/// @param shiftY cells the target moves up, within the world's limit
/// @param shiftZ cells the target moves south, within the world's limit
public record RenderCamera(int orbit, int tilt, int distance, int shiftX, int shiftY, int shiftZ) {
  /// The least and greatest cells a shift may move the target by on an axis.
  public static final int SHIFT_LIMIT = 30_000_000;

  /// The camera that keeps the view's own pose.
  public static final RenderCamera DEFAULT = new RenderCamera(0, 0, 100, 0, 0, 0);

  /// Refuses a value outside its range, which the caller checks first when the value comes from a
  /// user.
  public RenderCamera {
    require("orbit", orbit, 0, 359);
    require("tilt", tilt, -90, 90);
    require("distance", distance, 1, 400);
    require("shiftX", shiftX, -SHIFT_LIMIT, SHIFT_LIMIT);
    require("shiftY", shiftY, -SHIFT_LIMIT, SHIFT_LIMIT);
    require("shiftZ", shiftZ, -SHIFT_LIMIT, SHIFT_LIMIT);
  }

  /// Throws unless the value lies from `least` to `greatest`, both included.
  private static void require(String name, int value, int least, int greatest) {
    if (value < least || value > greatest) {
      throw new IllegalArgumentException(
          name + " must be from " + least + " to " + greatest + ": " + value);
    }
  }

  /// Whether this is the view's own pose, which is the same run as one with no camera.
  public boolean isDefault() {
    return equals(DEFAULT);
  }
}
