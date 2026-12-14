package org.assemblyengine.authoring.api;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// An interactive editing control for the elements of the kinds its declaration lists. It stays
/// loaded from one session to the next.
public interface Tool {
  /// Opens a session on an element a design file holds.
  Session begin(Element element);

  /// Opens a session on a new element of a kind and a name that no file holds.
  Session scratch(Name kind, Name element);
}
