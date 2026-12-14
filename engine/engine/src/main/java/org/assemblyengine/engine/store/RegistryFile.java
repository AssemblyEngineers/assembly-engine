package org.assemblyengine.engine.store;

import java.util.LinkedHashSet;
import java.util.List;
import org.assemblyengine.engine.schema.Tree;

/// Checks a value against `schemas/registry-dump.schema.json`, which is the sync protocol's
/// `Registry`. The schema is all it checks, so a dump is refused exactly when it does not match.
final class RegistryFile {
  private static final List<String> MEMBERS = List.of("blocks", "game", "mods");
  private static final List<String> FAMILY_MEMBERS = List.of("mod", "states", "traits");
  private static final List<String> STATES_MEMBERS = List.of("default", "properties");
  private static final List<String> TRAITS_MEMBERS = List.of("block_entity");
  private static final List<String> RULE_MEMBERS = List.of("direction", "when");
  private static final List<String> FACE_RULE_MEMBERS = List.of("faces", "when");
  private static final List<String> DIRECTIONS =
      List.of("down", "up", "north", "south", "west", "east");
  private static final List<String> VERTICAL = List.of("down", "up");
  private static final String SUPPORT = "support";
  private static final String PARTNER = "partner";
  private static final String STURDY = "sturdy";
  private static final String REPLACEABLE = "replaceable";
  private static final String CONNECTION_EXCEPTION = "connection_exception";
  private static final int MIN_VALUES = 2;
  private static final List<String> BIOME_MEMBERS =
      List.of("colormap", "grass_modifier", "water_color");
  private static final List<String> BIOME_OPTIONAL = List.of("foliage_color", "grass_color");
  private static final List<String> COLORMAP_MEMBERS = List.of("x", "y");
  private static final long MAX_COLOR = 16_777_215;
  private static final long MAX_COLORMAP_AXIS = 255;

  private RegistryFile() {}

  /// Reads the game version, the mods and the blocks.
  static void read(Tree root) {
    root.object(MEMBERS, List.of("biomes"));
    root.member("game").nonEmptyString();
    Tree mods = root.member("mods");
    if (mods.entries().isEmpty()) {
      throw mods.mismatch("must hold at least one mod");
    }

    for (Tree version : mods.entries().values()) {
      version.nonEmptyString();
    }

    Tree blocks = root.member("blocks");
    if (blocks.entries().isEmpty()) {
      throw blocks.mismatch("must hold at least one block");
    }

    for (Tree block : blocks.resourceIdEntries().values()) {
      family(block);
    }

    root.optional("biomes").ifPresent(RegistryFile::biomes);
  }

  /// Reads the biomes of a dump stored since biomes were dumped: at least one, each with its
  /// colors, its grass modifier and its place in the colormaps.
  private static void biomes(Tree biomes) {
    if (biomes.entries().isEmpty()) {
      throw biomes.mismatch("must hold at least one biome");
    }

    for (Tree biome : biomes.resourceIdEntries().values()) {
      biome.object(BIOME_MEMBERS, BIOME_OPTIONAL);
      biome.member("water_color").integerBetween(0, MAX_COLOR);
      biome.member("grass_modifier").name();
      for (String color : BIOME_OPTIONAL) {
        biome.optional(color).ifPresent(value -> value.integerBetween(0, MAX_COLOR));
      }

      Tree colormap = biome.member("colormap").object(COLORMAP_MEMBERS, List.of());
      colormap.member("x").integerBetween(0, MAX_COLORMAP_AXIS);
      colormap.member("y").integerBetween(0, MAX_COLORMAP_AXIS);
    }
  }

  /// Reads one block: the mod that registers it, its states and its traits.
  private static void family(Tree family) {
    family.object(FAMILY_MEMBERS, List.of());
    family.member("mod").nonEmptyString();

    Tree states = family.member("states").object(STATES_MEMBERS, List.of());
    for (Tree values : states.member("properties").nameEntries().values()) {
      var seen = new LinkedHashSet<String>();
      for (Tree value : values.array(MIN_VALUES)) {
        if (!seen.add(value.name())) {
          throw value.mismatch("must not repeat an element");
        }
      }
    }

    for (Tree state : states.member("default").nameEntries().values()) {
      state.name();
    }

    Tree traits =
        family
            .member("traits")
            .object(
                TRAITS_MEMBERS,
                List.of(CONNECTION_EXCEPTION, PARTNER, REPLACEABLE, STURDY, SUPPORT));
    traits.member("block_entity").bool();
    rules(traits, SUPPORT, DIRECTIONS, "must be one of the six directions");
    rules(traits, PARTNER, VERTICAL, "must be up or down");
    faceRules(traits);
    trueFlag(traits, REPLACEABLE);
    trueFlag(traits, CONNECTION_EXCEPTION);
  }

  /// Reads a trait that the wire leaves out when false, which is true when present.
  private static void trueFlag(Tree traits, String name) {
    traits
        .optional(name)
        .ifPresent(flag -> {
          if (!flag.bool()) {
            throw flag.mismatch("must be true when present");
          }
        });
  }

  /// Reads the rules of a `sturdy` trait when the traits hold it.
  private static void faceRules(Tree traits) {
    traits
        .optional(STURDY)
        .ifPresent(sturdy -> {
          for (Tree rule : sturdy.array(1)) {
            rule.object(FACE_RULE_MEMBERS, List.of());
            var seen = new LinkedHashSet<String>();
            for (Tree face : rule.member("faces").array(1)) {
              if (!DIRECTIONS.contains(face.string())) {
                throw face.mismatch("must be one of the six directions");
              }

              if (!seen.add(face.string())) {
                throw face.mismatch("must not repeat an element");
              }
            }

            for (Tree value : rule.member("when").nameEntries().values()) {
              value.name();
            }
          }
        });
  }

  /// Reads the rules of a `support` or a `partner` trait when the traits hold it.
  private static void rules(Tree traits, String trait, List<String> directions, String reason) {
    traits
        .optional(trait)
        .ifPresent(rules -> {
          for (Tree rule : rules.array(1)) {
            rule.object(RULE_MEMBERS, List.of());
            Tree direction = rule.member("direction");
            if (!directions.contains(direction.string())) {
              throw direction.mismatch(reason);
            }

            for (Tree value : rule.member("when").nameEntries().values()) {
              value.name();
            }
          }
        });
  }
}
