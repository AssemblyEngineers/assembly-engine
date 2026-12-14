package org.assemblyengine.sync.core;

import java.util.List;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.ScratchBox;

/// What a test server guards: the protection list a [Harness] publishes before the test runs, and
/// the scratch box its configuration names.
///
/// @param protections the boxes to publish, none when the server holds no list
/// @param scratchBox the scratch box, or none
record Guards(List<Box> protections, ScratchBox scratchBox) {
  /// A server with no protection and no scratch box.
  static final Guards NONE = new Guards(List.of(), ScratchBox.Absent.NONE);

  /// Takes a copy of the protections.
  Guards {
    protections = List.copyOf(protections);
  }
}
