package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;

/// Where `ae component add` takes components from: the signed index a distribution file names, or
/// jars on disk.
public sealed interface ComponentSource {
  /// A component of the index, with the version to add when the command line names one.
  ///
  /// @param id a component id
  /// @param version a version in the form the index writes, or empty for the highest the index
  ///   lists
  /// @param distribution the path of the distribution file as the command line wrote it
  record Index(String id, Optional<String> version, String distribution)
      implements ComponentSource {}

  /// Jars on disk, added with no index and no signature.
  ///
  /// @param paths the path of each jar as the command line wrote it, in the order given
  record Files(List<String> paths) implements ComponentSource {
    /// Copies the paths.
    public Files {
      paths = List.copyOf(paths);
    }
  }
}
