package org.assemblyengine.sync.protocol;

import java.util.List;

/// The registry values the engine's and the sync core's tests build the same way: the traits of a
/// block that is nothing special, and a block of the `minecraft` mod.
public final class RegistryFixtures {
  private static final Registry.Traits PLAIN =
      new Registry.Traits(false, List.of(), List.of(), List.of(), false, false);
  private static final Registry.Traits BLOCK_ENTITY =
      new Registry.Traits(true, List.of(), List.of(), List.of(), false, false);

  private RegistryFixtures() {}

  /// The traits of a block with no block entity, no rules and no flags.
  public static Registry.Traits plain() {
    return PLAIN;
  }

  /// The traits of a block that has a block entity and is otherwise plain.
  public static Registry.Traits blockEntity() {
    return BLOCK_ENTITY;
  }

  /// A plain block of the `minecraft` mod with the given states.
  public static Registry.Family family(Registry.States states) {
    return family(states, PLAIN);
  }

  /// A block of the `minecraft` mod with the given states and traits.
  public static Registry.Family family(Registry.States states, Registry.Traits traits) {
    return new Registry.Family("minecraft", states, traits);
  }
}
