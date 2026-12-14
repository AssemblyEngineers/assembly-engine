package org.assemblyengine.extension.api;

/// The spatial class a role declares. The constants are in the order contributions to one cell are
/// ranked in, lowest first.
public enum SpatialClass {
  /// Ground: the only class whose parts declare a firmness.
  EARTH,
  /// The space a structure keeps around itself.
  ENVELOPE,
  /// The bulk of a structure.
  BODY,
  /// A structure's surface.
  SURFACE,
  /// Something laid over a surface.
  OVERLAY,
  /// An edge of a structure.
  EDGE,
  /// A fixture set on a structure.
  FIXTURE;

  /// The class as the plan manifest writes it, such as `body`.
  ///
  /// @return the class's name in lower case
  public String text() {
    return switch (this) {
      case EARTH -> "earth";
      case ENVELOPE -> "envelope";
      case BODY -> "body";
      case SURFACE -> "surface";
      case OVERLAY -> "overlay";
      case EDGE -> "edge";
      case FIXTURE -> "fixture";
    };
  }
}
