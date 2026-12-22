package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Registry;

/// Turns the directional properties of a part's block by quarter turns, so a part stamped facing
/// another way keeps its shape: a stair's `facing`, a log's `axis`, a sign's `rotation` and the
/// four sides of a fence.
///
/// Only a property the block declares in a form the turn understands is turned. A block with a
/// directional property that is not so declared cannot be turned, and the turn says so.
final class BlockRotation {
  /// The names of the properties that are directional whatever their values.
  private static final Set<String> DIRECTIONAL =
      Set.of("facing", "axis", "rotation", "north", "east", "south", "west");

  /// The horizontal directions, in the order a quarter turn takes each to the next.
  private static final List<String> HORIZONTAL = List.of("north", "east", "south", "west");

  /// The values a declared `facing` may hold.
  private static final Set<String> FACINGS = Set.of("north", "east", "south", "west", "up", "down");

  /// The values a declared `axis` may hold.
  private static final Set<String> AXES = Set.of("x", "y", "z");

  /// The values of a declared `rotation`: the integers 0 to 15, written in decimal.
  private static final Set<String> ROTATIONS = rotations();

  private BlockRotation() {}

  /// A part turned, and whether a directional property of its block could not be turned.
  ///
  /// @param undeclared whether the part turned by at least a quarter and its block has a
  ///   directional property that is not declared
  record Turned(Part part, boolean undeclared) {}

  /// A block turned, and whether a directional property of it could not be turned.
  ///
  /// @param undeclared whether the block turned by at least a quarter and has a directional
  ///   property that is not declared
  record TurnedBlock(BlockState block, boolean undeclared) {}

  /// The part with its block turned as [#block] turns it, and `undeclared` also when it turns and
  /// the part has a payload text, which is never turned.
  static Turned turned(Part part, int turns, Registry registry) {
    boolean payload = turns != 0 && part.payload().isPresent();
    TurnedBlock content = block(part.content(), turns, registry);
    var turned =
        new Part(part.role(), part.tag(), content.block(), part.firmness(), part.payload());
    return new Turned(turned, payload || content.undeclared());
  }

  /// The block with each declared directional property turned, when the registry dump lists it, and
  /// `undeclared` when it turns and has a directional property that is not declared.
  static TurnedBlock block(BlockState content, int turns, Registry registry) {
    Registry.Family family = registry.blocks().get(content.block());
    if (family == null) {
      return new TurnedBlock(content, false);
    }

    var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    properties.putAll(content.properties());
    Map<String, List<String>> declared = family.states().properties();
    boolean undeclared = false;
    for (Map.Entry<String, List<String>> property : declared.entrySet()) {
      String name = property.getKey();
      if (!directional(name, property.getValue())) {
        continue;
      }

      if (!declared(name, property.getValue(), declared)) {
        undeclared |= turns != 0;
        continue;
      }
      // The four sides are turned together below.
      if (!HORIZONTAL.contains(name)) {
        value(name, content, family)
            .ifPresent(value -> properties.put(name, turn(name, value, turns)));
      }
    }

    if (sides(declared)) {
      turnSides(properties, content, family, turns);
    }

    return new TurnedBlock(new BlockState(content.block(), properties), undeclared);
  }

  /// Gives each side the value of the side `turns` before it in the order of `HORIZONTAL`. A side
  /// whose value the part does not set stays unset where the default of the side it turns to says
  /// the same, since a property a part sets is taken as its lowerer's word.
  private static void turnSides(
      Map<String, String> properties, BlockState content, Registry.Family family, int turns) {
    for (int side = 0; side < HORIZONTAL.size(); side++) {
      String name = HORIZONTAL.get(side);
      String from = HORIZONTAL.get(Math.floorMod(side - turns, HORIZONTAL.size()));
      Optional<String> value = value(from, content, family);
      if (value.isEmpty()) {
        continue;
      }

      if (content.properties().containsKey(from)
          || !value.get().equals(family.states().defaults().get(name))) {
        properties.put(name, value.get());
      } else {
        properties.remove(name);
      }
    }
  }

  /// Whether a property of a block is directional: by its name, or by a value that is `x` or `z` or
  /// has a horizontal direction as a segment.
  private static boolean directional(String name, List<String> values) {
    if (DIRECTIONAL.contains(name)) {
      return true;
    }

    for (String value : values) {
      if (value.equals("x") || value.equals("z")) {
        return true;
      }
      for (String segment : value.split("_", -1)) {
        if (HORIZONTAL.contains(segment)) {
          return true;
        }
      }
    }

    return false;
  }

  /// Whether a directional property is declared. A `facing` holds only directions and either every
  /// horizontal one or none; an `axis` holds only `x`, `y` and `z` and either both `x` and `z` or
  /// neither; a `rotation` holds exactly the integers 0 to 15; a side holds when the block has all
  /// four sides with the same values. Any other directional property is not declared.
  private static boolean declared(
      String name, List<String> values, Map<String, List<String>> properties) {
    return switch (name) {
      case "facing" -> {
        long horizontal = HORIZONTAL.stream().filter(values::contains).count();
        yield FACINGS.containsAll(values) && (horizontal == 0 || horizontal == HORIZONTAL.size());
      }
      case "axis" -> AXES.containsAll(values) && values.contains("x") == values.contains("z");
      case "rotation" -> Set.copyOf(values).equals(ROTATIONS);
      case "north", "east", "south", "west" -> sides(properties);
      default -> false;
    };
  }

  /// Whether a block has each of the four sides as a property, all with the same values.
  private static boolean sides(Map<String, List<String>> properties) {
    Set<String> first = null;
    for (String side : HORIZONTAL) {
      List<String> values = properties.get(side);
      if (values == null || (first != null && !first.equals(Set.copyOf(values)))) {
        return false;
      }
      first = Set.copyOf(values);
    }

    return true;
  }

  /// The value of a property in a part: the one it sets, or else its block's default.
  private static Optional<String> value(
      String property, BlockState content, Registry.Family family) {
    String set = content.properties().get(property);
    return set != null
        ? Optional.of(set)
        : Optional.ofNullable(family.states().defaults().get(property));
  }

  /// A value of a declared `facing`, `axis` or `rotation` turned by quarter turns.
  private static String turn(String property, String value, int turns) {
    return switch (property) {
      case "facing" -> {
        int at = HORIZONTAL.indexOf(value);
        yield at < 0 ? value : HORIZONTAL.get((at + turns) % HORIZONTAL.size());
      }
      case "axis" ->
          turns % 2 == 0
              ? value
              : switch (value) {
                case "x" -> "z";
                case "z" -> "x";
                default -> value;
              };
      case "rotation" ->
          ROTATIONS.contains(value)
              ? Integer.toString((Integer.parseInt(value) + 4 * turns) % 16)
              : value;
      default -> throw new EngineFault("turned-property-is-declared", property);
    };
  }

  /// The values of a declared `rotation`.
  private static Set<String> rotations() {
    var rotations = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (int r = 0; r < 16; r++) {
      rotations.add(Integer.toString(r));
    }

    return Set.copyOf(rotations);
  }
}
