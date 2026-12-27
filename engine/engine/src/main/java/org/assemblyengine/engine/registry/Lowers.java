package org.assemblyengine.engine.registry;

import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.PartLowerer;

/// What lowers each element of a kind: a lowerer, which gives forms, or for a part kind a part
/// lowerer, which gives parts at offsets.
public sealed interface Lowers {
  /// The lowerer of a kind that is not a part kind.
  ///
  /// @param lowerer the lowerer
  /// @param requiresEmptyForms whether any form breaks the kind's declaration
  record Forms(Lowerer lowerer, boolean requiresEmptyForms) implements Lowers {
    /// An ordinary lowerer.
    public Forms(Lowerer lowerer) {
      this(lowerer, false);
    }
  }

  /// What a kind declared data-only has in place of a lowerer: no code to call, since its elements
  /// set no cell.
  record DataOnly() implements Lowers {}

  /// The part lowerer of a part kind.
  ///
  /// @param lowerer the part lowerer
  record Parts(PartLowerer lowerer) implements Lowers {
    /// The member of a part element that names its host.
    public static final String HOST = "on";

    /// The member of a part element that names its slot.
    public static final String SLOT = "slot";
  }
}
