package org.assemblyengine.authoring;

import java.util.Objects;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.engine.editor.EditorResult;

/// A survey a loaded part registered, known by its component's id and its name.
///
/// @param component the id of the component whose part registered it
/// @param declaration the survey as the part declared it
/// @param presentation the checked facts of its settings, in the form a kind's members have
public record OfferedSurvey(
    String component, SurveyDeclaration declaration, EditorResult.Presentation presentation) {
  /// Checks the parts.
  public OfferedSurvey {
    Objects.requireNonNull(component, "a survey needs its component");
    Objects.requireNonNull(declaration, "a survey needs its declaration");
    Objects.requireNonNull(presentation, "a survey needs its presentation");
  }
}
