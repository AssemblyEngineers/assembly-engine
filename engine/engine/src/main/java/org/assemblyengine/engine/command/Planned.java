package org.assemblyengine.engine.command;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
/// @param unchanged the findings among `findings` that say an element with built cells wrote
///   nothing, which is how a finished element looks in every later plan
public record Planned(
    String planId,
    String path,
    List<Finding> findings,
    Optional<Publication> publication,
    Set<Finding> unchanged) {
  /// Copies the findings.
  public Planned {
    findings = List.copyOf(findings);
    Objects.requireNonNull(publication);
    unchanged = Collections.unmodifiableSet(new LinkedHashSet<>(unchanged));
  }

  /// Constructs a plan result in which no finding is known to be about a finished element.
  public Planned(
      String planId, String path, List<Finding> findings, Optional<Publication> publication) {
    this(planId, path, findings, publication, Set.of());
  }

  /// Constructs a plan result without snapshot evidence.
  public Planned(String planId, String path, List<Finding> findings) {
    this(planId, path, findings, Optional.empty());
  }

  /// The same result with the findings that are about finished elements.
  public Planned withUnchanged(Set<Finding> finished) {
    return new Planned(planId, path, findings, publication, finished);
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
