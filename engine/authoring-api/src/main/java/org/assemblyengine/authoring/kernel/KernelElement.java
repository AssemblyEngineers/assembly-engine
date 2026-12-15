package org.assemblyengine.authoring.kernel;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;

/// A captured element with the declarations needed by kernel-owned editing sessions.
public interface KernelElement extends Element {
  /// {@return the captured kind's immutable member declarations, including members with no supplied
  /// value}
  List<Member> members();
}
