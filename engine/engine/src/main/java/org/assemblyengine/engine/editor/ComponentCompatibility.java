package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Finding;

/// The release checks on one world lock, without registration or a design compile.
public sealed interface ComponentCompatibility {
  /// The requested lock was absent or changed during the check.
  record Changed() implements ComponentCompatibility {}

  /// No verdict is possible, with a finding if the Engine could identify a bad input.
  record Unavailable(Optional<Finding> finding) implements ComponentCompatibility {}

  /// A release incompatibility prevents every part from starting.
  record Refused(List<Finding> findings) implements ComponentCompatibility {
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  /// A broken archive prevents its own parts and the parts that depend on it from starting.
  record Blocked(String id, Optional<String> requirement, Finding finding) {}

  /// The release checks passed. Only the listed components are individually blocked.
  record Compatible(List<Blocked> blocked) implements ComponentCompatibility {
    public Compatible {
      blocked = List.copyOf(blocked);
    }
  }
}
