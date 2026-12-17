package org.assemblyengine.engine.render.raster;

import org.assemblyengine.engine.command.ImageKind;

/// Accumulates the color of one ray. Each draw reuses the same tint storage for every pixel.
final class RayColor {
  // The overworld's sky at time of day 6000.
  static final int SKY = 0x78A7FF;
  static final int NO_SURFACE = -1;
  private static final int UNKNOWN = 0x00FFFF;
  private static final int WRITE_TINT = 0x33CC66;
  private static final int CONFIRM_TINT = 0xFF9100;
  private static final int CONFLICT_TINT = 0xE53935;
  private static final int TINT_PERCENT = 40;
  private static final int PERCENT = 100;

  private final boolean tinted;
  private final int[] passed;
  private int count;
  private boolean sawUnknown;

  RayColor(ImageKind image, int cellBudget) {
    tinted = image == ImageKind.CHANGE;
    passed = new int[cellBudget];
  }

  void reset() {
    count = 0;
    sawUnknown = false;
  }

  /// Unknown cells supply a fallback background. Empty plan cells tint whatever is behind them.
  void pass(int value) {
    if ((value & Scene.WHAT) == Scene.UNKNOWN) {
      sawUnknown = true;
    } else if (hasTint(value)) {
      passed[count++] = planTint(value);
    }
  }

  /// Drawn plan cells tint their surfaces. A ray that misses the surface passes through unchanged.
  int tintSurface(int value, int surface) {
    return surface >= 0 && hasTint(value) ? tint(surface, planTint(value)) : surface;
  }

  /// A hit takes precedence over the background, which is cyan if the ray saw any unknown cell.
  int finish(int surface) {
    int color = surface >= 0 ? surface : sawUnknown ? UNKNOWN : SKY;
    // Traversal saw the tints from near to far. Composite from the background toward the eye.
    for (int i = count - 1; i >= 0; i--) {
      color = tint(color, passed[i]);
    }
    return color;
  }

  private boolean hasTint(int value) {
    return tinted && (value & Scene.PLAN) != 0;
  }

  private static int planTint(int value) {
    return (value & Scene.CONFLICT) != 0
        ? CONFLICT_TINT
        : (value & Scene.CONFIRM) != 0 ? CONFIRM_TINT : WRITE_TINT;
  }

  /// The tint overlays 40 percent of each channel, rounded down.
  private static int tint(int drawn, int tint) {
    int red = mix((drawn >> 16) & 0xFF, (tint >> 16) & 0xFF);
    int green = mix((drawn >> 8) & 0xFF, (tint >> 8) & 0xFF);
    int blue = mix(drawn & 0xFF, tint & 0xFF);
    return (red << 16) | (green << 8) | blue;
  }

  private static int mix(int drawn, int tint) {
    return ((PERCENT - TINT_PERCENT) * drawn + TINT_PERCENT * tint) / PERCENT;
  }
}
