package org.assemblyengine.engine.editor;

import java.util.List;
import org.assemblyengine.engine.core.Cause;

/// What a selector of a stored snapshot or registry dump names, judged by the same rules as `ae
/// plan`, without compiling anything.
public sealed interface StoredResolution {
  /// The selector names exactly one stored file, and its reader accepts it.
  ///
  /// @param digest the file's full digest, which names it unambiguously from now on
  /// @param path the file's path relative to the site directory
  record Resolved(String digest, String path) implements StoredResolution {}

  /// The selector cannot be used.
  ///
  /// @param cause `unknown` when no file has the prefix, `ambiguous` when several do, or the cause
  ///   its reader refused the one file with
  /// @param candidates the digests of the stored files of that kind that start with the prefix, in
  ///   code point order, so that a client can show the choice without making it
  record Rejected(Cause cause, List<String> candidates) implements StoredResolution {
    public Rejected {
      candidates = List.copyOf(candidates);
    }
  }
}
