package org.assemblyengine.world.physics;

import java.util.Map;
import org.assemblyengine.sync.protocol.Content;

/// The `physics` of a block pack family: the role its block has in the gravity and leaf rules. It
/// is beside the rules that read it, so the engine's registry, which builds it, and any other
/// reader of the rules share one type.
///
/// @param role the block's role
/// @param kept the properties a leaf's state holds at the values given when it never decays, empty
///   for a role other than `leaf` and for a leaf whose family keeps none
public record Physics(Role role, Map<String, String> kept) {
  /// A role of `families.json`.
  public enum Role {
    /// `falls`: the block falls when the cell below it is free.
    FALLS,
    /// `leaf`: the block decays far from a log.
    LEAF,
    /// `log`: a leaf's distance counts from the block.
    LOG
  }

  /// Copies the properties.
  public Physics {
    kept = Map.copyOf(kept);
  }

  /// Whether a leaf's content holds each property of `kept` at the value given, so it never decays
  /// A family that keeps none keeps no state.
  public boolean keeps(Content content) {
    return !kept.isEmpty()
        && kept.entrySet().stream()
            .allMatch(property ->
                property.getValue().equals(content.properties().get(property.getKey())));
  }
}
