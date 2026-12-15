package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.Objects;

/// Exact bytes to create or replace a file in the selected solver's component store.
///
/// @param name the store identity, including the owning element when present
/// @param data the file contents from the buffer's position to its limit, up to 64 MiB
public record StoreFile(StoreName name, ByteBuffer data) {
  static final int MAX_FILES = 1_024;
  static final long MAX_TOTAL_BYTES = 268_435_456;

  private static final int MAX_FILE_BYTES = 67_108_864;

  /// Copies the buffer's remaining bytes without changing its position.
  ///
  /// @throws IllegalArgumentException when the file is over 64 MiB
  /// @throws NullPointerException when a component is null
  public StoreFile {
    Objects.requireNonNull(name, "a store file needs its name");
    Objects.requireNonNull(data, "a store file needs its bytes");
    if (data.remaining() > MAX_FILE_BYTES) {
      throw new IllegalArgumentException("invalid solver store");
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

  int size() {
    return data.remaining();
  }
}
