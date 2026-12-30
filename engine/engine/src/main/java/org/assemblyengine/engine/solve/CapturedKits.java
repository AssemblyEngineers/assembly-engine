package org.assemblyengine.engine.solve;

import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.extension.api.kit.Kit;

/// The reading of captured kit files under one registry dump. The kits it gives share that dump, so
/// a solve or a tool call that holds one of these parses it no more than once, however many kit
/// members it reads.
@FunctionalInterface
public interface CapturedKits {
  /// The kit a captured data file holds, judged and turned under the dump, or empty for a file with
  /// a finding.
  ///
  /// @param path the data file's path among the captured data
  /// @param bytes the file's captured bytes
  /// @param turning is told the id of each block before the kit turns it, for a solve to record
  Optional<Kit> kit(String path, byte[] bytes, Consumer<String> turning);

  /// As for a kit read by a tool, with a separate observation for a solve that asks for a surface.
  default Optional<Kit> kit(
      String path, byte[] bytes, Consumer<String> turning, Runnable surfaceRead) {
    return kit(path, bytes, turning);
  }
}
