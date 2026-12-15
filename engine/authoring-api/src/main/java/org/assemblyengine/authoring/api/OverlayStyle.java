package org.assemblyengine.authoring.api;

/// The meaning of a preview mark. The client chooses its appearance.
public enum OverlayStyle {
  /// A reference that helps the user position or align input.
  GUIDE,
  /// Geometry the current edit proposes.
  PROPOSED,
  /// A location the tool wants the user to inspect before proceeding.
  WARNING
}
