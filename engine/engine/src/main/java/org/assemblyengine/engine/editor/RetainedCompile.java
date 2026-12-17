package org.assemblyengine.engine.editor;

import java.util.Map;
import java.util.Optional;

/// The latest bound compile of an editor session, as a scene request reads it, or the fact that no
/// compile has bound. The session that holds the compile gives these as they are, and a request
/// copies them into its result.
public sealed interface RetainedCompile {
  /// No compile has bound in the session.
  RetainedCompile NONE = new None();

  /// No compile has bound.
  record None() implements RetainedCompile {}

  /// A compile that bound.
  ///
  /// @param identity the identity of the compile, 64 lowercase hexadecimal digits
  /// @param stale whether the compile stopped on findings or its inputs changed since
  /// @param versions the version of each open buffer the compile read, by path
  /// @param design what every element of the compile plans to set, worked out when a request first
  ///   asks for it, and empty when the compile did not lower its elements
  record Bound(
      String identity, boolean stale, Map<String, Integer> versions, Optional<LazyDesign> design)
      implements RetainedCompile {
    /// Copies the versions.
    public Bound {
      versions = Map.copyOf(versions);
    }
  }

  /// A bound compile whose lowering availability is unknown.
  ///
  /// @param identity the identity of the compile, 64 lowercase hexadecimal digits
  /// @param stale whether the compile stopped on findings or its inputs changed since
  /// @param versions the version of each open buffer the compile read, by path
  record Unknown(String identity, boolean stale, Map<String, Integer> versions)
      implements RetainedCompile {
    /// Copies the versions.
    public Unknown {
      versions = Map.copyOf(versions);
    }
  }
}
