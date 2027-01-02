package org.assemblyengine.engine.command;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.Finding;

/// The review of a single shared comparison. Ordinary findings keep their command rendering.
public record SharedPlanReport(
    boolean refused,
    List<Finding> findings,
    JsonObject details,
    String text,
    Set<Finding> unchanged) {
  /// A preview computes the same comparison without installing files.
  public enum Mode {
    PREVIEW,
    PUBLISH
  }

  /// Preserve the exact findings in the order produced by the comparison.
  public SharedPlanReport {
    findings = List.copyOf(findings);
    unchanged = Collections.unmodifiableSet(new LinkedHashSet<>(unchanged));
  }

  /// Keep the diagnostics of the shared comparison and count only recorded, finished elements.
  public SharedPlanReport counted() {
    if (unchanged.isEmpty()) return this;
    var others = findings.stream().filter(finding -> !unchanged.contains(finding)).toList();
    return new SharedPlanReport(refused, others, details, text, unchanged);
  }
}
