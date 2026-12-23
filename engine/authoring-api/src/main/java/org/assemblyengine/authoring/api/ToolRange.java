package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// Declares a control that sends exact numeric endpoints to [Session#range]. A new session has no
/// accepted interval until the user supplies one successfully. When the numbers are stations along
/// something, a [State] can give the cells they lie on as a [RangeLine] of this name. A range needs
/// no line.
///
/// @param name the control name, unique among the tool's numeric inputs
public record ToolRange(Name name) {
  /// Declares the named input without an initial interval.
  ///
  /// @throws NullPointerException when the name is null
  public ToolRange {
    Objects.requireNonNull(name, "a numeric range needs a name");
  }
}
