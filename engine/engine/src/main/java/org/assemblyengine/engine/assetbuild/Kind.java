package org.assemblyengine.engine.assetbuild;

import java.util.Locale;

/// The kind of a source, in the order the sources are merged: later wins.
enum Kind {
  /// The client jar.
  CLIENT,
  /// A mod jar, or a jar nested in one.
  MOD,
  /// A resource pack.
  PACK;

  /// The kind as the manifest writes it.
  String text() {
    return name().toLowerCase(Locale.ROOT);
  }
}
