package org.assemblyengine.authoring;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.engine.core.Finding;

/// How the worker's load of a site's authoring parts ended. A load either loads every part or none,
/// since a part may use another's exports and loading only some would leave a tool whose classes
/// break when it first runs.
public sealed interface PartsLoad {
  /// Every part was loaded and registered.
  ///
  /// @param catalog what the parts offer
  record Loaded(Catalog catalog) implements PartsLoad {
    /// Checks the catalog.
    public Loaded {
      Objects.requireNonNull(catalog, "a load needs its catalog");
    }
  }

  /// A part broke a rule, so no part ran any code and none is loaded.
  ///
  /// @param findings the finding of each part that broke a rule, ordered by code, then cause, then
  ///   place, then the component named, each in code point order
  record Refused(List<Finding> findings) implements PartsLoad {
    /// Copies the findings.
    public Refused {
      findings = List.copyOf(findings);
    }
  }

  /// A part's code threw while a class of it was loaded or initialized, while its entry was
  /// constructed or while it registered, so no part is loaded.
  ///
  /// @param thrown what it threw: what the constructor threw rather than the reflection's wrapper
  /// @param finding the AE8022 that names the component and its jar, and the type of what was
  ///   thrown but not its message, which an extension writes and which may quote anything
  record Threw(Throwable thrown, Finding finding) implements PartsLoad {
    /// Checks the throwable and the finding.
    public Threw {
      Objects.requireNonNull(thrown, "a failed load needs what was thrown");
      Objects.requireNonNull(finding, "a failed load needs the finding of its part");
    }
  }
}
