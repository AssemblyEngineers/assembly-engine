package org.assemblyengine.engine.assetbuild;

import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;

/// The finding of an input the build cannot use. It names the input and is placed nowhere, since an
/// input may lie outside the site.
final class Findings {
  private Findings() {}

  /// The finding with this cause for the input of this name.
  static Finding of(Cause cause, String name) {
    return new Finding.Named(Code.ASSETS_BUILD, cause, Place.NONE, name);
  }
}
