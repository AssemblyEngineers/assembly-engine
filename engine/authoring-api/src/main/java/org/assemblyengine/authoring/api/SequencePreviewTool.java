package org.assemblyengine.authoring.api;

/// A tool that previews a sequence and accepts explicit heights together. Declare a
/// [SequenceGesture] and return a [SequencePreviewSession] from each opening. The engine advertises
/// both capabilities with one flag and rejects any other session at opening.
///
/// @since 0.2.19
public interface SequencePreviewTool extends Tool {}
