package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Finding;

/// A published plan, including findings that may make it block apply. When the same plan id is
/// produced again, the original manifest stays in place. Rendering and inspection use the snapshot
/// in that manifest, which can differ from the snapshot selected for this compile.
///
/// @param planId the plan id
/// @param path the plan directory relative to the site
/// @param findings the plan's findings, including downgraded findings and warnings
/// @param publication the snapshot evidence returned by planning, empty for results constructed
///   without that evidence
public record Planned(
    String planId, String path, List<Finding> findings, Optional<Publication> publication) {
  /// Copies the findings.
  public Planned {
    findings = List.copyOf(findings);
    Objects.requireNonNull(publication);
  }

  /// Constructs a plan result without snapshot evidence.
  public Planned(String planId, String path, List<Finding> findings) {
    this(planId, path, findings, Optional.empty());
  }

  /// The two observations known when publication succeeds.
  ///
  /// @param requestedSnapshot the full digest resolved from the request's snapshot selector
  /// @param effectiveSnapshot the full digest in the published manifest's `info.snapshot`
  public record Publication(Fingerprint requestedSnapshot, Fingerprint effectiveSnapshot) {
    /// Requires both digests because partial evidence cannot explain reuse.
    public Publication {
      Objects.requireNonNull(requestedSnapshot);
      Objects.requireNonNull(effectiveSnapshot);
    }
  }
}
