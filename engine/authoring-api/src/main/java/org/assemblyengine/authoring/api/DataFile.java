package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.Objects;

/// A new data file that a [SurveyProposal] proposes.
///
/// The path is below `data/`, written as a data file member writes it, so `kits/stone.aekit` is the
/// file `data/kits/stone.aekit`. The engine judges it when the proposal is returned, and names it
/// when it refuses it.
///
/// @param path the file's path below `data/`
/// @param data the file contents from the buffer's position to its limit, up to 64 MiB
/// @since 0.2.5
public record DataFile(String path, ByteBuffer data) {
  /// Copies the buffer's remaining bytes without changing its position.
  ///
  /// @throws IllegalArgumentException when the file is over 64 MiB
  /// @throws NullPointerException when a component is null
  public DataFile {
    Objects.requireNonNull(path, "a data file needs its path");
    Objects.requireNonNull(data, "a data file needs its bytes");
    if (data.remaining() > StoreFile.MAX_FILE_BYTES) {
      throw new IllegalArgumentException("a data file holds at most 64 MiB");
    }

    var copy = ByteBuffer.allocate(data.remaining());
    copy.put(data.duplicate());
    data = copy.flip().asReadOnlyBuffer();
  }

  /// {@return an independent read-only view of the copied contents at position zero}
  @Override
  public ByteBuffer data() {
    return data.duplicate();
  }
}
