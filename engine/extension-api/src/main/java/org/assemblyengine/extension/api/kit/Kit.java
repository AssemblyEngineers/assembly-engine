package org.assemblyengine.extension.api.kit;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// The kit a member declared with [org.assemblyengine.extension.api.Member#kitFile(Name)] names, as
/// [org.assemblyengine.extension.api.Element#kit(Name)] gives it. A lowerer and a solver of one
/// element get the same kit.
///
/// A kit has roles, braces, sections and parts, each with a name of its own, and a question for
/// each says whether it has one of a name. Asking for one that it does not have is an
/// [IllegalStateException], so a component asks first and stops with a message of its own.
///
/// A component that uses a kit declares extension API 0.5.24 or later.
public interface Kit {
  /// The name of the kit's `kit` entry.
  ///
  /// @return the name
  Name name();

  /// The names of the roles.
  ///
  /// @return an unmodifiable list of names, in the order of the file
  List<Name> roles();

  /// Names of roles with partial heights, in file order. Requires extension API 0.5.29.
  ///
  /// @return the names of the roles with declared partial heights
  default List<Name> surfaces() {
    return List.of();
  }

  /// The declared surface of a role. Requires extension API 0.5.29.
  ///
  /// @param role the name of a role with partial heights
  /// @return the full block and partial variants for the role
  /// @throws IllegalStateException when the kit has no surface of the name or there is no registry
  default Surface surface(Name role) {
    throw new IllegalStateException("the kit " + name().text() + " has no surface " + role.text());
  }

  /// The caller declares a role without partial heights to be a full block. Requires extension API
  /// 0.5.29.
  ///
  /// @param role the name of a role without partial heights
  /// @return a surface offering only the role's full block
  /// @throws IllegalStateException when the role is missing, has partial heights or there is no
  ///   registry for the engine's kit
  default Surface wholeSurface(Name role) {
    if (surfaces().contains(role)) {
      throw new IllegalStateException("the role " + role.text() + " has partial heights");
    }
    return new Surface(role(role), List.of());
  }

  /// The names of the braces.
  ///
  /// @return an unmodifiable list of names, in the order of the file
  List<Name> braces();

  /// The names of the sections.
  ///
  /// @return an unmodifiable list of names, in the order of the file
  List<Name> sections();

  /// The names of the parts.
  ///
  /// @return an unmodifiable list of names, in the order of the file
  List<Name> parts();

  /// Whether the kit has a role of the name.
  ///
  /// @param role the name
  /// @return true when it has one
  /// @throws NullPointerException when the name is null
  boolean hasRole(Name role);

  /// Whether a role has declared partial heights. Requires extension API 0.5.30.
  ///
  /// @param role the name
  /// @return true when the role has partial heights, false when it has none or is missing
  /// @throws NullPointerException when the name is null
  default boolean hasSurface(Name role) {
    return surfaces().contains(Objects.requireNonNull(role, "a surface needs a role"));
  }

  /// Whether the kit has a brace of the name.
  ///
  /// @param brace the name
  /// @return true when it has one
  /// @throws NullPointerException when the name is null
  boolean hasBrace(Name brace);

  /// Whether the kit has a section of the name.
  ///
  /// @param section the name
  /// @return true when it has one
  /// @throws NullPointerException when the name is null
  boolean hasSection(Name section);

  /// Whether the kit has a part of the name.
  ///
  /// @param part the name
  /// @return true when it has one
  /// @throws NullPointerException when the name is null
  boolean hasPart(Name part);

  /// The block of a role.
  ///
  /// @param role the role's name
  /// @return the block, as the file writes it
  /// @throws NullPointerException when the name is null
  /// @throws IllegalStateException when the kit has no role of the name
  BlockState role(Name role);

  /// The parts of a brace for a sweep's [Brace], with the blocks as the file writes them. The
  /// kernel picks one by the slope of each line and turns it the way the line climbs. The painter
  /// is asked for `flat`, `gentle`, `diagonal` and `steep`, in that order.
  ///
  /// @param brace the brace's name
  /// @param painter what gives each block its part
  /// @return the four parts
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalStateException when the kit has no brace of the name
  /// @throws IllegalArgumentException when the painter leaves one of the four out, since a brace
  ///   has a part for every slope
  Brace.Parts brace(Name brace, KitPainter painter);

  /// A section built at a station, for a sweep's profile or one of its keys. The cell the kit puts
  /// on the path has `across` and height 0, a cell `n` columns to its right has `across` `n`, and
  /// one `n` rows above it is `n` up. In each column, cells next to each other whose parts are
  /// equal are one [Section], from the lowest to the highest. The painter is asked column by column
  /// from the left, each from the bottom up.
  ///
  /// The blocks are turned from east to the heading, as a stamp turns them. A cell painted with a
  /// brace takes the block of the slope band that [Brace.Parts] gives the rise and the run, turned
  /// the way the slope climbs, which is against the heading when the rise is below 0.
  ///
  /// @param section the section's name
  /// @param heading the way the path runs at the station: north, east, south or west
  /// @param rise how far the leg the station is on rises over its run, below 0 when it falls
  /// @param run how far the leg runs, not below 0
  /// @param painter what gives each block its part
  /// @return the sections, in ascending order of `across` and then of height, none with a name. The
  ///   list is the caller's own, so it can add to it
  /// @throws NullPointerException when the name, the heading or the painter is null
  /// @throws IllegalArgumentException when the heading is up or down, or the run is below 0
  /// @throws IllegalStateException when the kit has no section of the name
  /// @throws LoweringRefusal when a block has a directional property that the turn does not know
  List<Section> section(Name section, Side heading, long rise, long run, KitPainter painter)
      throws LoweringRefusal;

  /// The cells of a part, by their offset from the origin of a
  /// [org.assemblyengine.extension.api.lowering.Form.Stamp] before any turn: `forward` is x, `up`
  /// is y and `right` is z. The stamp's turns, which [#turns(Side)] gives, turn the offsets and the
  /// blocks. The painter is asked in the order of the map's keys.
  ///
  /// @param part the part's name
  /// @param painter what gives each block its part
  /// @return an unmodifiable map, ordered by position
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalStateException when the kit has no part of the name
  Map<Position, Part> part(Name part, KitPainter painter);

  /// Whether a part has an `else` part, the one to use where it does not fit. Whether it fits is
  /// the component's to judge.
  ///
  /// @param part the part's name
  /// @return true when it has one
  /// @throws NullPointerException when the name is null
  /// @throws IllegalStateException when the kit has no part of the name
  boolean hasElse(Name part);

  /// The name of a part's `else` part.
  ///
  /// @param part the part's name
  /// @return the name of the `else` part
  /// @throws NullPointerException when the name is null
  /// @throws IllegalStateException when the kit has no part of the name, or the part has no `else`
  ///   part
  Name elsePart(Name part);

  /// The turns of a [org.assemblyengine.extension.api.lowering.Form.Stamp] for a path that runs a
  /// given way: 0 for east, 1 for south, 2 for west and 3 for north.
  ///
  /// @param heading the way the path runs
  /// @return the turns
  /// @throws NullPointerException when the heading is null
  /// @throws IllegalArgumentException when the heading is up or down
  static int turns(Side heading) {
    Objects.requireNonNull(heading, "a turn needs a heading");
    return switch (heading) {
      case EAST -> 0;
      case SOUTH -> 1;
      case WEST -> 2;
      case NORTH -> 3;
      case UP, DOWN ->
          throw new IllegalArgumentException(
              "a path runs north, east, south or west, not up or down");
    };
  }
}
