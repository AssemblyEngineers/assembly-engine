package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.kit.Surface;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// A kit that was read with no finding, as a component reads it. It gives the kit's blocks and asks
/// the component's painter for the part of each. A lowerer and a solver are given one of these over
/// the same kit and registry, so they get equal results.
public final class KitView implements org.assemblyengine.extension.api.kit.Kit {
  private static final int MAX_REFUSAL = 200;

  private final Kit kit;
  private final @Nullable Registry registry;
  private final Consumer<String> turning;
  private final Runnable surfaceRead;

  /// A view of a kit.
  ///
  /// @param registry the dump the site is compiled with, which says how a block turns, or null for
  ///   a site with none, where only a block that stays as written can be given
  /// @param turning is told the id of each block before the view turns it, and before it refuses
  ///   to, so that a solve can record what its result depends on
  public KitView(Kit kit, @Nullable Registry registry, Consumer<String> turning) {
    this(kit, registry, turning, () -> {});
  }

  /// The solve observes the kit reference and bytes only if a surface is requested.
  public KitView(
      Kit kit, @Nullable Registry registry, Consumer<String> turning, Runnable surfaceRead) {
    this.kit = Objects.requireNonNull(kit, "a view needs its kit");
    this.registry = registry;
    this.turning = Objects.requireNonNull(turning, "a view tells what it turns");
    this.surfaceRead = Objects.requireNonNull(surfaceRead);
  }

  @Override
  public Name name() {
    return new Name(kit.name());
  }

  @Override
  public List<Name> roles() {
    return names(kit.roles(), Kit.Role::name);
  }

  @Override
  public List<Name> surfaces() {
    return names(kit.surfaces(), Kit.Surface::name);
  }

  /// A solver depends on every candidate, including the ones its request misses.
  @Override
  public Surface surface(Name role) {
    surfaceRead.run();
    var written = entry("surface", role, kit.surfaces(), Kit.Surface::name);
    var variants =
        written.variants().stream()
            .map(variant -> new Surface.Variant(variant.height(), variant.block()))
            .toList();
    return observe(new Surface(role(role), variants));
  }

  @Override
  public Surface wholeSurface(Name role) {
    surfaceRead.run();
    return observe(org.assemblyengine.extension.api.kit.Kit.super.wholeSurface(role));
  }

  /// A solver can catch a refusal and finish. Its evidence must still include an absent registry.
  private Surface observe(Surface surface) {
    surface.variants().forEach(variant -> turning.accept(variant.block().block()));
    if (registry == null) throw new IllegalStateException("No stored block registry");
    return surface;
  }

  @Override
  public List<Name> braces() {
    return names(kit.braces(), Kit.Brace::name);
  }

  @Override
  public List<Name> sections() {
    return names(kit.sections(), Kit.Section::name);
  }

  @Override
  public List<Name> parts() {
    return names(kit.parts(), Kit.Part::name);
  }

  @Override
  public boolean hasRole(Name role) {
    return find(kit.roles(), Kit.Role::name, role).isPresent();
  }

  /// Either answer can change when the kit changes, even without a registry.
  @Override
  public boolean hasSurface(Name role) {
    surfaceRead.run();
    return find(kit.surfaces(), Kit.Surface::name, role).isPresent();
  }

  @Override
  public boolean hasBrace(Name brace) {
    return find(kit.braces(), Kit.Brace::name, brace).isPresent();
  }

  @Override
  public boolean hasSection(Name section) {
    return find(kit.sections(), Kit.Section::name, section).isPresent();
  }

  @Override
  public boolean hasPart(Name part) {
    return find(kit.parts(), Kit.Part::name, part).isPresent();
  }

  @Override
  public BlockState role(Name role) {
    return entry("role", role, kit.roles(), Kit.Role::name).block();
  }

  @Override
  public Brace.Parts brace(Name brace, KitPainter painter) {
    Objects.requireNonNull(painter, "a brace needs a painter");
    Kit.Brace found = entry("brace", brace, kit.braces(), Kit.Brace::name);
    return new Brace.Parts(
        everySlope(painter, brace, found.flat()),
        everySlope(painter, brace, found.gentle()),
        everySlope(painter, brace, found.diagonal()),
        everySlope(painter, brace, found.steep()));
  }

  @Override
  public List<Section> section(Name section, Side heading, long rise, long run, KitPainter painter)
      throws LoweringRefusal {
    Objects.requireNonNull(painter, "a section needs a painter");
    org.assemblyengine.extension.api.kit.Kit.turns(heading);
    if (run < 0) {
      throw new IllegalArgumentException("a slope's run is not below 0, not " + run);
    }

    Kit.Section found = entry("section", section, kit.sections(), Kit.Section::name);
    var station = new Station(section, heading, rise, run);
    var sections = new ArrayList<Section>();
    for (int column = 0; column < found.width(); column++) {
      // The bottom row comes first, so each column is built upward.
      for (int row = found.height() - 1; row >= 0; row--) {
        Optional<String> paint = found.cells().get(row).get(column).paint();
        if (paint.isEmpty()) {
          continue;
        }

        var name = new Name(paint.orElseThrow());
        Optional<Part> part = painted(painter, name, block(station, name));
        if (part.isPresent()) {
          add(sections, column - found.column(), found.row() - row, part.orElseThrow());
        }
      }
    }

    return sections;
  }

  @Override
  public Map<Position, Part> part(Name part, KitPainter painter) {
    Objects.requireNonNull(painter, "a part needs a painter");
    Kit.Part found = entry("part", part, kit.parts(), Kit.Part::name);
    var roles = new TreeMap<Position, Name>();
    for (Kit.Cell cell : found.cells()) {
      roles.put(new Position(cell.forward(), cell.up(), cell.right()), new Name(cell.role()));
    }

    var parts = new TreeMap<Position, Part>();
    for (var cell : roles.entrySet()) {
      Name role = cell.getValue();
      painted(painter, role, role(role)).ifPresent(painted -> parts.put(cell.getKey(), painted));
    }

    return Collections.unmodifiableSortedMap(parts);
  }

  @Override
  public boolean hasElse(Name part) {
    return entry("part", part, kit.parts(), Kit.Part::name).fallback().isPresent();
  }

  @Override
  public Name elsePart(Name part) {
    return entry("part", part, kit.parts(), Kit.Part::name)
        .fallback()
        .map(Name::new)
        .orElseThrow(() ->
            new IllegalStateException(
                "the part " + part.text() + " of the kit " + kit.name() + " has no else part"));
  }

  /// Where a section is built: the section, the way the path runs and the slope of its leg.
  private record Station(Name section, Side heading, long rise, long run) {}

  /// The block of a section's cell: a role's turned to the heading, or a brace's for the slope,
  /// turned the way the slope climbs.
  private BlockState block(Station station, Name paint) throws LoweringRefusal {
    Optional<Kit.Role> role = find(kit.roles(), Kit.Role::name, paint);
    if (role.isPresent()) {
      return turned(station.section(), role.orElseThrow().block(), station.heading());
    }

    // A kit with no finding declares every paint as a role or a brace.
    Kit.Brace brace = entry("brace", paint, kit.braces(), Kit.Brace::name);
    BlockState block =
        switch (SlopeBand.of(
            BigInteger.valueOf(station.rise()).abs(), BigInteger.valueOf(station.run()))) {
          case FLAT -> brace.flat();
          case GENTLE -> brace.gentle();
          case DIAGONAL -> brace.diagonal();
          case STEEP -> brace.steep();
        };
    Side climb = station.rise() < 0 ? reversed(station.heading()) : station.heading();
    return turned(station.section(), block, climb);
  }

  /// The block turned from east to a side, with the rule of a stamp. A block for east stays as the
  /// file writes it.
  private BlockState turned(Name section, BlockState block, Side side) throws LoweringRefusal {
    int turns = org.assemblyengine.extension.api.kit.Kit.turns(side);
    if (turns == 0) {
      return block;
    }
    turning.accept(block.block());
    if (registry == null) {
      throw new IllegalStateException("No stored block registry");
    }

    BlockRotation.TurnedBlock turned = BlockRotation.block(block, turns, registry);
    if (turned.undeclared()) {
      throw new LoweringRefusal(
          bounded(
              "cannot turn to "
                  + lower(side)
                  + " the block "
                  + block.block()
                  + " of the section "
                  + section.text()));
    }
    return turned.block();
  }

  /// Adds a cell above the last one, joining it to that section when the two are next to each other
  /// in one column and their parts are equal.
  private static void add(List<Section> sections, long across, long up, Part part) {
    if (!sections.isEmpty()) {
      Section last = sections.getLast();
      if (last.across() == across && last.toUp() == up - 1 && last.part().equals(part)) {
        sections.set(sections.size() - 1, Section.run(across, last.up(), up, part));
        return;
      }
    }

    sections.add(Section.run(across, up, up, part));
  }

  private static Optional<Part> painted(KitPainter painter, Name paint, BlockState block) {
    return Objects.requireNonNull(painter.paint(paint, block), "a painter gives a part or none");
  }

  /// The part of one slope band of a brace, which a painter may not leave out.
  private static Part everySlope(KitPainter painter, Name brace, BlockState block) {
    return painted(painter, brace, block)
        .orElseThrow(() ->
            new IllegalArgumentException(
                "a brace has a part for every slope, and the painter left out "
                    + block.block()
                    + " of "
                    + brace.text()));
  }

  /// The entry of a name, refusing a name the kit does not have with what was asked for.
  private <T> T entry(String kind, Name name, List<T> entries, Function<T, String> named) {
    return find(entries, named, name)
        .orElseThrow(() ->
            new IllegalStateException(
                "the kit " + kit.name() + " has no " + kind + " " + name.text()));
  }

  private static <T> Optional<T> find(List<T> entries, Function<T, String> named, Name name) {
    String text = Objects.requireNonNull(name, "a kit's entry has a name").text();
    return entries.stream().filter(entry -> named.apply(entry).equals(text)).findFirst();
  }

  private static <T> List<Name> names(List<T> entries, Function<T, String> named) {
    return entries.stream().map(entry -> new Name(named.apply(entry))).toList();
  }

  /// The side a falling path climbs toward, which is back the way it came.
  private static Side reversed(Side heading) {
    return switch (heading) {
      case NORTH -> Side.SOUTH;
      case EAST -> Side.WEST;
      case SOUTH -> Side.NORTH;
      case WEST -> Side.EAST;
      case UP, DOWN -> throw new IllegalArgumentException("a path does not run " + lower(heading));
    };
  }

  /// The side as a design writes it, without a locale's case rules.
  private static String lower(Side side) {
    return switch (side) {
      case NORTH -> "north";
      case EAST -> "east";
      case SOUTH -> "south";
      case WEST -> "west";
      case UP -> "up";
      case DOWN -> "down";
    };
  }

  /// The message cut to the length a refusal's message may have.
  private static String bounded(String message) {
    return message.codePointCount(0, message.length()) <= MAX_REFUSAL
        ? message
        : message.substring(0, message.offsetByCodePoints(0, MAX_REFUSAL));
  }
}
