package org.assemblyengine.authoring.api;

/// The complete input a client collects before calling a tool session.
public sealed interface ToolGesture permits BoxGesture, SequenceGesture {}
