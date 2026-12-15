package org.assemblyengine.authoring.api;

/// The coordinates submitted together to [Session#gesture(GestureInput)], in absolute whole cells
/// and collection order.
public sealed interface GestureInput permits BoxInput, SequenceInput {}
