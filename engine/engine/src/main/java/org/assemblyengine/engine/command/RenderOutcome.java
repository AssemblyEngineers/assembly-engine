package org.assemblyengine.engine.command;

import java.util.List;
import org.assemblyengine.engine.core.Finding;

/// How `ae render` ended: the image written, the view failed, or the run refused. A failed view is
/// a recorded outcome and a refusal is a result, not an exception.
public sealed interface RenderOutcome
    permits RenderOutcome.Rendered, RenderOutcome.ViewFailed, RenderOutcome.Refused {
  /// The image was written.
  ///
  /// @param path the image file relative to the site, with `/` between names
  record Rendered(String path) implements RenderOutcome {}

  /// The view has no pose because the plan has no cells. Its entry in `renders.json` holds the
  /// finding and no image was written.
  ///
  /// @param finding why
  record ViewFailed(Finding finding) implements RenderOutcome {}

  /// The run refused and changed no file.
  ///
  /// @param findings what refused it, at least one
  record Refused(List<Finding> findings) implements RenderOutcome {
    /// Copies the findings and requires a reason for the refusal.
    public Refused {
      findings = List.copyOf(findings);

      if (findings.isEmpty()) {
        throw new IllegalArgumentException("a refusal has no findings");
      }
    }
  }
}
