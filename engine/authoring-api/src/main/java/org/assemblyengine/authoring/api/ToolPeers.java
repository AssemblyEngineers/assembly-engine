package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// Read-only peers from the same binding as the session's picks. The view stays fixed even if
/// another compile binds during the edit. Neither question records a solve or guards a commit.
///
/// @since 0.2.18
public interface ToolPeers {
  /// Reads the elements of a kind registered by the tool's component, including library elements.
  /// As in [Problem#peers(Name)], the views expose members, defaults, inherited settings and own
  /// digests. They give no files, kits, referenced digests, features or facets.
  ///
  /// @param kind a kind registered by the tool's component
  /// @return an immutable list in code point name order, excluding the edited element
  /// @throws NullPointerException if the kind is null
  /// @throws IllegalArgumentException if the component does not register the kind
  List<Element> peers(Name kind);

  /// Filters [#peers(Name)] by contact as in [Problem#peersNear(Name,List)]. The engine expands the
  /// supplied boxes by the target's reach and each candidate's place by its own reach. Scratch uses
  /// the declared reach of the new kind. If the subject is unknown, every peer matches. An unknown
  /// candidate matches even an empty query.
  ///
  /// @param kind a kind registered by the tool's component
  /// @param boxes unexpanded boxes to search
  /// @return an immutable list of matches, once each in code point name order
  /// @throws NullPointerException if the kind, the list or an entry is null
  /// @throws IllegalArgumentException if the component does not register the kind
  List<Element> peersNear(Name kind, List<Box> boxes);
}
