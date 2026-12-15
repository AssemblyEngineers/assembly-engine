package org.assemblyengine.authoring.api;

/// The result of a [Solver] callback. A [Solution] proposes solved data and optional store
/// replacements. A [Stopped] reports that the solver found no answer it could propose.
public sealed interface Outcome permits Solution, Stopped {}
