package org.assemblyengine.authoring.api;

/// A gesture that collects two whole-cell corners and delivers them as a [BoxInput] when both have
/// been supplied.
public record BoxGesture() implements ToolGesture {}
