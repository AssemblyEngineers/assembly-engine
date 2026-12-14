package org.assemblyengine.lsp;

import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;

/// What a compile process tells the front that relays its client about its compiles and what it
/// accepted, so that a process taking its place can start where it ended. `ae lsp` has no front and
/// tells no one.
interface CompileReports {
  /// The reports of a session with no front.
  CompileReports NONE = new CompileReports() {};

  /// Whether each compile's inputs are read once more before it starts, for the identity its start
  /// reports. Only a front that ends a compile run past a limit asks for it.
  default boolean identifies() {
    return false;
  }

  /// A compile started.
  default void started(Workspace.Start start) {}

  /// A compile that started has returned, whether published or superseded.
  default void ended(int run) {}

  /// The compile with this number was handed to the client.
  default void compiled(int compile) {}

  /// A compile publishes the diagnostics of a path, which are some or none.
  default void published(String path, CompileChannel.Diagnostics diagnostics) {}

  /// Prepares a bound snapshot before publication.
  default void prepareBound(int compile, BoundSnapshot snapshot) {}

  /// The compile with this number bound, and its snapshot is retained.
  default void bound(int compile, BoundSnapshot snapshot) {}

  /// An open or a change of the document at this path was accepted, with this buffer.
  default void accepted(String path, OpenBuffers.Buffer buffer) {}

  /// The document at this path was closed.
  default void closed(String path) {}

  /// This context was accepted.
  default void context(EditorContext.Selection selection) {}

  /// The inputs are no longer of the blocked identity.
  default void unblocked() {}
}
