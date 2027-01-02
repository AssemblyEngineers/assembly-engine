package org.assemblyengine.engine.command;

import java.util.List;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.Finding;

/// The review of a single shared comparison. Ordinary findings keep their command rendering.
public record SharedPlanReport(
    boolean refused, List<Finding> findings, JsonObject details, String text) {
  /// A preview computes the same comparison without installing files.
  public enum Mode {
    PREVIEW,
    PUBLISH
  }

  /// Preserve the exact findings in the order produced by the comparison.
  public SharedPlanReport {
    findings = List.copyOf(findings);
  }
}
