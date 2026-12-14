package org.assemblyengine.authoring.api;

/// A completed gesture in absolute whole cells, ready for a tool session.
public sealed interface GestureInput permits BoxInput, SequenceInput {}
