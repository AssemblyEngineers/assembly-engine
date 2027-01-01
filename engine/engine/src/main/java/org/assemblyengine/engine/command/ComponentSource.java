package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;

/// Where `ae component add` takes components from: the signed index a distribution file names, or
/// jars on disk.
public sealed interface ComponentSource {
  /// Whether explicitly supplied components may replace their existing pins.
  boolean replace();

  /// A batch from one index, with an exact version only for a single requested id.
  ///
  /// @param ids the distinct ids requested
  /// @param version a version in the form the index writes, or empty for the highest the index
  ///   lists
  /// @param distribution the path of the distribution file as the command line wrote it
  /// @param replace allow the requested ids to change their pins
  record Index(List<String> ids, Optional<String> version, String distribution, boolean replace)
      implements ComponentSource {
    /// The original single-id request preserves existing pins.
    @SuppressWarnings("OptionalPosition")
    public Index(String id, Optional<String> version, String distribution) {
      this(List.of(id), version, distribution, false);
    }

    /// Keep the request immutable and unambiguous.
    public Index {
      ids = List.copyOf(ids);
      if (ids.isEmpty()
          || ids.stream().distinct().count() != ids.size()
          || (version.isPresent() && ids.size() != 1)) {
        throw new IllegalArgumentException("Give distinct ids and pin only a single id.");
      }
    }

    /// The first requested id.
    public String id() {
      return ids.getFirst();
    }
  }

  /// Jars on disk, added with no index and no signature.
  ///
  /// @param paths the path of each jar as the command line wrote it, in the order given
  /// @param replace allow the supplied jars to change their pins
  record Files(List<String> paths, boolean replace) implements ComponentSource {
    /// Preserve existing pins.
    public Files(List<String> paths) {
      this(paths, false);
    }

    /// Copies the paths.
    public Files {
      paths = List.copyOf(paths);
    }
  }
}
