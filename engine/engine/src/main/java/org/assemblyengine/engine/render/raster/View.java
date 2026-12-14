package org.assemblyengine.engine.render.raster;

import java.util.Optional;

/// A look, the direction a pose looks from, and the view of the kernel that has it. `top` and `iso`
/// frame the plan's cells, and a view a `view` block declares frames its box and takes one of these
/// looks.
public enum View {
  /// Looks down from the south-east at the frame's center, with north-west at the top.
  ISO("iso"),
  /// Looks straight down, with north at the top.
  TOP("top");

  private final String text;

  View(String text) {
    this.text = text;
  }

  /// The look as the command line, `renders.json` and `views.json` write it.
  public String text() {
    return text;
  }

  /// The look a text names, or nothing when it names no look.
  public static Optional<View> parse(String text) {
    for (View view : values()) {
      if (view.text.equals(text)) {
        return Optional.of(view);
      }
    }

    return Optional.empty();
  }
}
