package org.assemblyengine.authoring.api;

/// A drawing instruction in cell coordinates that never describes a world write.
public sealed interface OverlayMark permits OverlayLine, OverlayOutline, OverlayColumn {}
