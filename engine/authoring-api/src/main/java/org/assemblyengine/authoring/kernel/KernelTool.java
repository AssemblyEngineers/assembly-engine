package org.assemblyengine.authoring.kernel;

import java.util.List;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A kernel-owned tool whose sessions edit declared spatial members without component callbacks.
public final class KernelTool implements Tool {
  private final List<Handle> handles;

  /// Captures the handles in declaration order.
  ///
  /// @param handles the controls named for the captured element's spatial members
  /// @throws NullPointerException when the handle list or an entry is null
  public KernelTool(List<Handle> handles) {
    this.handles = List.copyOf(handles);
  }

  @Override
  public Session begin(Element element) {
    if (!(element instanceof KernelElement captured)) {
      throw new IllegalArgumentException("a kernel tool needs captured member declarations");
    }
    return new KernelSession(handles, captured);
  }

  @Override
  public Session scratch(Name kind, Name element) {
    throw new KernelInputRefused();
  }
}
