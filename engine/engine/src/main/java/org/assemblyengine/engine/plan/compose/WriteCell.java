package org.assemblyengine.engine.plan.compose;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;

/// A cell the plan writes, which its cell files hold as a `clear` cell when its planned content is
/// air and as a `write` cell otherwise.
///
/// @param at the cell
/// @param from the content the stored snapshot gives the cell
/// @param to the cell's planned content: the content the design sets it to, with each property a
///   connection rule predicts set as predicted
/// @param owner the element that owns the cell and the role it owns it under, empty for the air of
///   a clear or an `EARTH` part, which no element owns
/// @param coOwners the names of the elements that co-own the cell beside its owner, empty for a
///   cell no other element co-owns
public record WriteCell(
    Position at, Content from, Content to, Optional<Owner> owner, List<String> coOwners)
    implements PlanCell {
  /// Air: the block `minecraft:air` with no property and no payload.
  public static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  /// Copies the co-owners.
  public WriteCell {
    coOwners = List.copyOf(coOwners);
  }

  /// Whether the cell files hold the cell as a `clear` cell, which is exactly when its planned
  /// content is air.
  public boolean clears() {
    return to.equals(AIR);
  }
}
