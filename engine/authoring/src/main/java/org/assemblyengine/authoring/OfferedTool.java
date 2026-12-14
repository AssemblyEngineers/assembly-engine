package org.assemblyengine.authoring;

import java.util.Objects;
import org.assemblyengine.authoring.api.ToolDeclaration;

/// A tool a loaded part registered, known by its component's id and its name.
///
/// @param component the id of the component whose part registered it
/// @param declaration the tool as the part declared it
public record OfferedTool(String component, ToolDeclaration declaration) {
  /// Checks the parts.
  public OfferedTool {
    Objects.requireNonNull(component, "a tool needs its component");
    Objects.requireNonNull(declaration, "a tool needs its declaration");
  }
}
