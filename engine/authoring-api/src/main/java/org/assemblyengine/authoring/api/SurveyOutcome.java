package org.assemblyengine.authoring.api;

/// The result of a [Surveyor] callback. A [SurveyProposal] proposes data files and new elements. A
/// [Stopped] reports that there is nothing to propose.
///
/// @since 0.2.5
public sealed interface SurveyOutcome permits SurveyProposal, Stopped {}
