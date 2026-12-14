package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A solve that proposes a payload for one solved member and optional private store replacements.
///
/// @param member the solved member that owns the payload
/// @param data the payload bytes
/// @param summary what the solve says of itself
/// @param stops the places it stopped on, in the order `ae serve` reports them
/// @param storeFiles the files to create or replace in the selected solver's component store
public record Solution(
    Name member, ByteBuffer data, String summary, List<Stop> stops, List<StoreFile> storeFiles)
    implements Outcome {
  /// Copies the bytes and the lists and checks the parts. The bytes copied are those of the
  /// buffer's remaining, and the buffer given is left as it was.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when private store files repeat a name or exceed a limit
  public Solution {
    Objects.requireNonNull(member, "a solution needs its data file member");
    Objects.requireNonNull(data, "a solution needs its data");
    Objects.requireNonNull(summary, "a solution needs a summary");
    stops = List.copyOf(Objects.requireNonNull(stops, "a solution needs its stops"));
    Objects.requireNonNull(storeFiles, "a solution needs its store files");
    if (storeFiles.size() > StoreFile.MAX_FILES) {
      throw new IllegalArgumentException("invalid solver store");
    }
    storeFiles = List.copyOf(storeFiles);

    checkStoreFiles(storeFiles);

    var copy = ByteBuffer.allocate(data.remaining());
    copy.put(data.duplicate());
    data = copy.flip().asReadOnlyBuffer();
  }

  /// Proposes solved data without replacing any private store files.
  public Solution(Name member, ByteBuffer data, String summary, List<Stop> stops) {
    this(member, data, summary, stops, List.of());
  }

  /// Checks the output files independently of the captured store so a solution is valid on its own.
  private static void checkStoreFiles(List<StoreFile> files) {
    if (files.isEmpty()) return;

    var names = new LinkedHashSet<StoreName>();
    long bytes = 0;
    for (StoreFile file : files) {
      bytes += file.size();
      if (!names.add(file.name()) || bytes > StoreFile.MAX_TOTAL_BYTES) {
        throw new IllegalArgumentException("invalid solver store");
      }
    }
  }

  /// A read-only view of the data file's bytes, from the first, of its own position, so reading it
  /// changes nothing another reader sees.
  @Override
  public ByteBuffer data() {
    return data.duplicate();
  }
}
