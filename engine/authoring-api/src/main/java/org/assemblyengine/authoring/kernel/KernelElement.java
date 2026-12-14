package org.assemblyengine.authoring.kernel;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;

/// A captured element with the declarations needed by kernel-owned editing sessions.
public interface KernelElement extends Element {
  /// The captured kind's immutable member declarations.
  List<Member> members();
}
