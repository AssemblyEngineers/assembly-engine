package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A solve that proposes data for one solved member and optional component store replacements.
///
/// The engine checks the member and any stop subjects against the captured site. It also checks
/// store ownership, file and directory name collisions, and limits on the whole store after
/// replacing any previous file of the same name. Returning this result proposes the changes for
/// acceptance.
///
/// @param member the target's solved data file member
/// @param data the raw payload bytes from the buffer's position to its limit
/// @param summary a user-facing description of the result
/// @param stops the individual stops in report order, or an empty list if none apply
/// @param storeFiles the files to create or replace in the solver's component store. An owned file
///   must belong to the target element.
public record Solution(
    Name member, ByteBuffer data, String summary, List<Stop> stops, List<StoreFile> storeFiles)
    implements Outcome {
  /// Copies the buffer's remaining bytes without advancing it and copies both lists.
  ///
  /// @throws NullPointerException when a part is null or a list holds null
  /// @throws IllegalArgumentException when store file names repeat, more than 1,024 files are
  ///   proposed or their combined size exceeds 256 MiB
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
  ///
  /// @param member the target's solved data file member
  /// @param data the raw payload bytes from the buffer's position to its limit
  /// @param summary a user-facing description of the result
  /// @param stops the individual stops in report order, or an empty list if none apply
  /// @throws NullPointerException when an argument or a stop is null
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

  /// {@return an independent read-only view of the copied payload at position zero}
  @Override
  public ByteBuffer data() {
    return data.duplicate();
  }
}
