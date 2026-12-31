package org.assemblyengine.authoring.api;

import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Opens interactive edits for the kinds listed in a [ToolDeclaration]. The engine can reuse the
/// tool across sessions. Keep each edit's pending state in its [Session].
public interface Tool {
  /// Opens an edit of an existing element. The engine has already checked the kind against the
  /// declaration. The captured element supports member and data file reads. Reads of features and
  /// facets require a plan and throw [IllegalStateException] in the tool.
  ///
  /// @param element the captured target with its current member values
  /// @return a non-null session initialized from the target
  Session begin(Element element);

  /// Opens an edit with the captured design available for peer questions.
  ///
  /// @param element the same captured target as [#begin(Element)]
  /// @param view the session's captured design
  /// @return a non-null session initialized from the target
  /// @since 0.2.18
  default Session begin(Element element, ToolView view) {
    return begin(element);
  }

  /// Opens an edit for a new element. The engine calls this with an accepted kind and a name unused
  /// in the captured assembly.
  ///
  /// @param kind the declared kind to create
  /// @param element the unused name to give the new element
  /// @return a non-null session initialized to propose the new element
  Session scratch(Name kind, Name element);

  /// Opens a new edit with the captured design available for peer questions.
  ///
  /// @param kind the declared kind to create
  /// @param element the unused name to give the new element
  /// @param view the session's captured design
  /// @return a non-null session initialized to propose the new element
  /// @since 0.2.18
  default Session scratch(Name kind, Name element, ToolView view) {
    return scratch(kind, element);
  }
}
