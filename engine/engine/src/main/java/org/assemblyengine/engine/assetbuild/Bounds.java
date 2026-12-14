package org.assemblyengine.engine.assetbuild;

/// The limits of an asset archive build: what keeps the archive within what the renderer accepts,
/// and what keeps the work of a run bounded.
final class Bounds {
  /// The most bytes one entry of the archive may hold, 64 MiB.
  static final long ENTRY = 67_108_864;

  /// The most bytes the entries of the archive may hold together, 512 MiB.
  static final long TOTAL = 536_870_912;

  /// The most bytes a nested jar may inflate to, 256 MiB.
  static final long NESTED_JAR = 268_435_456;

  /// The deepest level a jar is read at: a jar of the mods folder is at level 1, a jar nested in it
  /// at level 2.
  static final int LAST_LEVEL = 8;

  private Bounds() {}
}
