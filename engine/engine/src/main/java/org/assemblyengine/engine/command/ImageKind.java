package org.assemblyengine.engine.command;

import java.util.Optional;

/// Which content an image gives the cells of its scene and whether it tints the plan's cells. The
/// constants are in code point order of their text, the order of the entries of `renders.json`.
public enum ImageKind {
  /// The plan's cells as they will be, with no tint.
  AFTER("after"),
  /// The stored snapshot as it was, with no tint.
  BEFORE("before"),
  /// The plan's cells as they will be, each tinted by its kind.
  CHANGE("change");

  private final String text;

  ImageKind(String text) {
    this.text = text;
  }

  /// The image kind as the command line and `renders.json` write it.
  public String text() {
    return text;
  }

  /// The image kind a command line names, or nothing when it names none.
  public static Optional<ImageKind> parse(String text) {
    for (ImageKind kind : values()) {
      if (kind.text.equals(text)) {
        return Optional.of(kind);
      }
    }
    return Optional.empty();
  }
}
