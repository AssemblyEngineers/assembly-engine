package org.assemblyengine.authoring.api;

/// A declaration of the shape a client collects for [Session#gesture(GestureInput)]. The completed
/// [GestureInput] carries the coordinates.
public sealed interface ToolGesture permits BoxGesture, SequenceGesture {}
