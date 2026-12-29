package org.assemblyengine.authoring.api;

import java.util.List;

/// A session for a [SequencePreviewTool]. Both callbacks are required so a deliberate height cannot
/// fall through to the original gesture callback.
///
/// @since 0.2.19
public interface SequencePreviewSession extends Session {
  @Override
  SequencePreview preview(SequenceInput input, List<Integer> explicitHeights);

  @Override
  State gesture(SequenceInput input, List<Integer> explicitHeights);
}
