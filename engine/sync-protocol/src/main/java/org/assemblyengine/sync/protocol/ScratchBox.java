package org.assemblyengine.sync.protocol;

/// The box fidelity runs write, or the absence of one: the `scratch_box` of `Info`, which is a box
/// or null.
public sealed interface ScratchBox permits Box, ScratchBox.Absent {
  /// The server has no scratch box.
  enum Absent implements ScratchBox {
    /// The only absence.
    NONE
  }
}
