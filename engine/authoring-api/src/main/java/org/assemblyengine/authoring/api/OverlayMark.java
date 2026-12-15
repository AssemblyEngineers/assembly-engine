package org.assemblyengine.authoring.api;

/// An advisory mark in absolute whole-cell coordinates for a tool session's [State]. The engine
/// forwards marks in list order for display. Edits come from the session's [Proposal].
public sealed interface OverlayMark permits OverlayLine, OverlayOutline, OverlayColumn {}
