package org.assemblyengine.authoring.api;

import java.nio.ByteBuffer;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// The data of one more solved member that a [Solution] answers for.
///
/// @param member a solved data file member of the target
/// @param data the raw payload bytes from the buffer's position to its limit
/// @since 0.2.6
public record SolvedMember(Name member, ByteBuffer data) {
  /// Copies the buffer's remaining bytes without advancing it.
  ///
  /// @throws NullPointerException when a component is null
  public SolvedMember {
    Objects.requireNonNull(member, "a solved member needs its name");
    Objects.requireNonNull(data, "a solved member needs its data");

    var copy = ByteBuffer.allocate(data.remaining());
    copy.put(data.duplicate());
    data = copy.flip().asReadOnlyBuffer();
  }

  /// {@return an independent read-only view of the copied payload at position zero}
  @Override
  public ByteBuffer data() {
    return data.duplicate();
  }
}
