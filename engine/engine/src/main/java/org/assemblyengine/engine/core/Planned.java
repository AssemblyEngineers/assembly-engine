package org.assemblyengine.engine.core;

import java.util.List;

/// A published plan, including findings that may make it block apply.
///
/// @param planId the plan id
/// @param path the plan directory relative to the site
/// @param findings the plan's findings, including downgraded findings and warnings
public record Planned(String planId, String path, List<Finding> findings) {
  /// Copies the findings.
  public Planned {
    findings = List.copyOf(findings);
  }
}
