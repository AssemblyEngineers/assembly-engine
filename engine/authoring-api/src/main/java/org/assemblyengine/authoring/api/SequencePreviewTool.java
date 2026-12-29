package org.assemblyengine.authoring.api;

/// A tool that previews a sequence and accepts explicit heights together. Declare a
/// [SequenceGesture] and implement both [Session#preview] and [Session#gesture(SequenceInput,List)]
/// in each session. The engine advertises both capabilities with one flag.
///
/// @since 0.2.19
public interface SequencePreviewTool extends Tool {}
