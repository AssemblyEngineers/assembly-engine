package org.assemblyengine.engine.plan.core;

import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Nbt;

/// How the engine compares content, wherever it asks whether a cell holds what is wanted there: the
/// planner deciding which cells are in place, the cells of an edited design, the re-read of
/// `confirm` cells, the check, fidelity sampling, the live rollback and the index diff. A server's
/// answer is only checked as base64, and [Equality] takes a payload that does not parse to be a
/// broken invariant, so a payload that is not NBT equals no payload here.
public final class ContentEquality {
  private ContentEquality() {}

  /// Whether the two contents are equal under the masks of `equality`, a payload that is not NBT
  /// counting as none.
  public static boolean equal(Equality equality, Content a, Content b) {
    return equality.matches(formed(a), formed(b));
  }

  /// The content, without its payload when the payload is not NBT.
  private static Content formed(Content content) {
    boolean malformed =
        content.optionalPayload().filter(payload -> Nbt.parse(payload).isEmpty()).isPresent();

    return malformed ? new Content.Plain(content.block(), content.properties()) : content;
  }
}
