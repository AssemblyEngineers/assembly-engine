package org.assemblyengine.engine.plan.compose;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;

/// How the cells that two or more elements set compose: the elements of the highest standing at a
/// cell are its contenders, the first by name takes it, an overlay on another element's surface is
/// co-owned by the surface's element, the overlays of a mergeable family merge, and any other
/// contenders conflict, unless all of them are written in one design file, where the one written
/// last takes the cell alone. Which is last depends only on the position of an element's name
/// (line, then column), never on names, hashing or the order the elements are given in.
///
/// Only the cells two elements set are composed, found from the extension elements' set cells and
/// the shared boxes of `cells` elements, so the rest of a large box is visited once, when it is
/// planned. The cell planner composes every element the plan holds, and the lowering host composes
/// the elements it has lowered so far for a facet of the composition, so both use this class and a
/// cell composes the same way in each.
public final class Composition {
  private static final String AIR = "minecraft:air";

  private static final Comparator<Setter> BY_NAME =
      Comparator.comparing(Setter::name, CodePointOrder.INSTANCE);

  /// Orders positions of one file by where they are written: by line, then by column. It says
  /// nothing about positions in different files.
  public static final Comparator<Place.Position> SOURCE_ORDER =
      Comparator.comparingInt(Place.Position::line).thenComparingInt(Place.Position::column);

  /// What one element sets one cell to.
  ///
  /// @param name the element's name
  /// @param content the composed content it sets the cell to
  /// @param owner the element and role that own the cell when it has the content, empty for air no
  ///   element owns
  /// @param standing how strongly the element holds the cell
  public record Setter(
      String name, Content content, Optional<PlanCell.Owner> owner, Standing standing) {
    /// Whether the element sets the cell to a part whose role's class is the one given, such as
    /// `surface`.
    public boolean of(String spatialClass) {
      return owner.filter(o -> o.role().spatialClass().equals(spatialClass)).isPresent();
    }

    /// Whether the element sets the cell to a part under a scoped role.
    public boolean scoped() {
      return owner.filter(o -> o.role().scoped()).isPresent();
    }
  }

  /// How a cell that two or more elements set composes.
  public sealed interface Outcome {
    /// The cell has its source's content and owner, and the co-owners.
    ///
    /// @param source the element whose content the cell has
    /// @param coOwners the names of the elements that co-own the cell, empty for most
    record Won(Setter source, List<String> coOwners) implements Outcome {}

    /// The cell's contenders conflict.
    ///
    /// @param contenders their names, in code point order
    record Conflict(List<String> contenders) implements Outcome {}
  }

  /// How a `cells` element sets the cells of its block: its state, and the partner state of a block
  /// two cells tall, with the family's default payload when it declares one.
  ///
  /// @param id the block
  /// @param payload the `default_payload` of the block's family, empty when it declares none
  /// @param state the state the element gives its block: the registry default with the element's
  ///   properties over it, which for a block the registry dump does not list is the properties
  ///   alone
  /// @param partner the direction of the state's partner, empty for a block that is not two cells
  ///   tall
  /// @param other the partner state, empty when the block is not two cells tall or has none
  public record Block(
      String id,
      Optional<String> payload,
      Map<String, String> state,
      Optional<Registry.Direction> partner,
      Optional<Map<String, String>> other) {
    public Block {
      state = Map.copyOf(state);
    }

    /// What the cell at height `y` of a box whose lowest cell is at `lowest` is set to. A column
    /// pairs up from its lowest cell, so a cell at an even offset from it is the lower cell of its
    /// pair. The state goes in the cell from which its partner is the other cell of the pair, and
    /// the partner state in the other.
    public Content at(long lowest, long y) {
      long pairedWith = (y - lowest) % 2 == 0 ? y + 1 : y - 1;
      boolean holdsState = partner.map(d -> y + d.dy() == pairedWith).orElse(true);

      // An element whose block has no partner state has a finding and is never written, so the
      // state stands in only for comparing the cells it contends for.
      Map<String, String> held = holdsState ? state : other.orElse(state);
      return payload
          .<Content>map(data -> new Content.WithPayload(id, held, data))
          .orElseGet(() -> new Content.Plain(id, held));
    }
  }

  private final Registry registry;
  private final Map<String, String> payloads;
  private final Map<String, List<String>> merges;
  private final PartPayloads partPayloads;

  /// How each cell that two or more elements set composes.
  private final SortedMap<Position, Outcome> shared = new TreeMap<>(BOTTOM_UP);

  /// For each cell that went to the first of several contenders by name alone, the others that set
  /// it to the same content.
  private final SortedMap<Position, List<String>> alike = new TreeMap<>(BOTTOM_UP);

  /// For each element that loses a cell to an element written later in the same design file, the
  /// cell and the winner's name, by the loser's name.
  private final SortedMap<String, SortedMap<Position, String>> taken =
      new TreeMap<>(CodePointOrder.INSTANCE);

  /// The block of each `cells` element, by the element's name.
  private final SortedMap<String, Block> blocks = new TreeMap<>(CodePointOrder.INSTANCE);

  /// Where each element's name is written, by the element's name. Element names are unique across
  /// the site, so a name finds one place.
  private final SortedMap<String, Place.Position> places = new TreeMap<>(CodePointOrder.INSTANCE);

  /// The causes of `AE3004` of each element that contends in a conflict.
  private final SortedMap<String, SortedSet<Cause>> conflicting =
      new TreeMap<>(CodePointOrder.INSTANCE);

  /// A composition that has composed nothing yet.
  private Composition(
      Registry registry,
      Map<String, String> payloads,
      Map<String, List<String>> merges,
      PartPayloads partPayloads) {
    this.registry = registry;
    this.payloads = payloads;
    this.merges = merges;
    this.partPayloads = partPayloads;
  }

  /// Composes the cells that two or more of the elements set: two `cells` elements whose boxes
  /// meet, a `cells` element and an extension element that sets a cell of its box, or two extension
  /// elements that set one cell. A refused element sets no cell, so it is not among the composed
  /// ones.
  ///
  /// @param registry the registry dump, which gives a block's default properties
  /// @param payloads the `default_payload` of each block pack family that declares one, by block id
  /// @param merges the `merge` of each block pack family that declares one, by block id
  /// @param elements the `cells` elements that set cells
  /// @param composed the extension elements that set cells
  /// @param partPayloads the judge of the payload texts of the extension elements' parts, which
  ///   gives a cell its planned payload
  public static Composition of(
      Registry registry,
      Map<String, String> payloads,
      Map<String, List<String>> merges,
      List<Site.Element> elements,
      List<Lowered.Composed> composed,
      PartPayloads partPayloads) {
    var composition = new Composition(registry, payloads, merges, partPayloads);
    composition.compose(elements, composed);
    return composition;
  }

  /// How each cell that two or more elements set composes, from the bottom up. A cell that fewer
  /// than two elements set has no entry.
  public SortedMap<Position, Outcome> shared() {
    return shared;
  }

  /// Whether the element set the cell to what the cell's source set it to and is not the source for
  /// its name alone, so it has as good a claim to the cell as the source has.
  public boolean alike(Position at, String name) {
    return alike.getOrDefault(at, List.of()).contains(name);
  }

  /// For each element, the cells it sets that an element written later in the same design file
  /// takes, with the name of that element. Only losses by source order are here, not a cell lost to
  /// a setter of higher standing.
  public SortedMap<String, SortedMap<Position, String>> taken() {
    return Collections.unmodifiableSortedMap(taken);
  }

  /// The causes of `AE3004` of each element that contends in a conflict, by the element's name.
  public SortedMap<String, SortedSet<Cause>> conflicting() {
    return conflicting;
  }

  /// The cells the composition awards an element under a role, each with its composed content: the
  /// cells it sets that it owns under the role once the elements compose, so a cell it loses, a
  /// cell that conflicts, a cell it only co-owns and a cell no element owns are none of them. A
  /// merged cell is the merged overlay's when the element is the first overlay by name.
  ///
  /// @param element an element among those composed
  /// @param role the role's name
  /// @return the cells from the bottom up, empty when the composition awards none
  public SortedMap<Position, Lowered.SetCell> awarded(Lowered.Composed element, String role) {
    var cells = new TreeMap<Position, Lowered.SetCell>(BOTTOM_UP);
    String name = element.element().name();
    element
        .cells()
        .forEach((at, cell) -> {
          Outcome outcome = shared.get(at);
          Optional<Setter> source =
              switch (outcome) {
                case null -> Optional.of(setter(name, cell));
                case Outcome.Won won -> Optional.of(won.source());
                case Outcome.Conflict _ -> Optional.empty();
              };
          source
              .filter(s -> s.name().equals(name))
              .filter(s -> s.owner().filter(o -> o.role().name().equals(role)).isPresent())
              .ifPresent(s ->
                  cells.put(
                      at,
                      new Lowered.SetCell(
                          s.content().block(),
                          s.content().properties(),
                          s.owner(),
                          s.standing(),
                          Optional.empty())));
        });

    return Collections.unmodifiableSortedMap(cells);
  }

  /// What an extension element sets a cell to.
  public Setter setter(String name, Lowered.SetCell cell) {
    return new Setter(name, composed(cell), cell.owner(), cell.standing());
  }

  /// The composed content of a set cell: the block, with each property its part sets and each other
  /// of the block's properties at its default, and the payload its part is planned with. A block
  /// the registry dump does not list has no other property, so two of them compare by what their
  /// parts set. A part the block does not take has no payload here, since its element sets no cell.
  public Content composed(Lowered.SetCell cell) {
    SortedMap<String, String> properties = properties(cell, registry);
    Optional<String> payload =
        switch (partPayloads.plan(cell)) {
          case PartPayloads.Plan.Planned planned -> planned.payload();
          case PartPayloads.Plan.Refused _ -> Optional.empty();
        };

    return payload
        .<Content>map(data -> new Content.WithPayload(cell.block(), properties, data))
        .orElseGet(() -> new Content.Plain(cell.block(), properties));
  }

  /// Every property of a set cell's block: those its part sets, and each other one the registry
  /// dump lists at its default.
  public static SortedMap<String, String> properties(Lowered.SetCell cell, Registry registry) {
    Registry.Family family = registry.blocks().get(cell.block());
    SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
    if (family != null) {
      properties.putAll(family.states().defaults());
    }
    properties.putAll(cell.properties());
    return properties;
  }

  /// The block of a `cells` element. Its state is the block with the properties `registry.json`
  /// gives as its default and the element's properties over them, and a block with a block entity
  /// has its family's default payload. A block the registry dump does not list has no default
  /// property. Properties the block does not take are left out, as the element has the finding
  /// `invalid_state` and is never written, and a state that is no state must not be built into
  /// content, which the sync protocol refuses by throwing.
  public Block block(Site.Element element) {
    return blocks.computeIfAbsent(
        element.name(),
        _ -> {
          Registry.Family family = registry.blocks().get(element.block());
          Optional<String> payload = Optional.ofNullable(payloads.get(element.block()));
          if (family == null) {
            return new Block(
                element.block(), payload, Map.of(), Optional.empty(), Optional.empty());
          }

          var state = new TreeMap<String, String>(CodePointOrder.INSTANCE);
          state.putAll(family.states().defaults());
          if (valid(element.properties(), family.states())) {
            state.putAll(element.properties());
          }
          Optional<Registry.Direction> partner = family.traits().partnerOf(state);
          return new Block(
              element.block(),
              payload,
              state,
              partner,
              partner.flatMap(direction -> partnerState(family, state, direction)));
        });
  }

  /// Whether every property names one of the block's properties and holds one of its values.
  public static boolean valid(Map<String, String> properties, Registry.States states) {
    for (Map.Entry<String, String> property : properties.entrySet()) {
      List<String> values = states.properties().get(property.getKey());
      if (values == null || !values.contains(property.getValue())) {
        return false;
      }
    }

    return true;
  }

  /// The block's partner state: the one state that differs from `state` in exactly one property and
  /// whose partner lies in the direction opposite to `partner`, the state's partner. Empty when no
  /// state or more than one does.
  public static Optional<Map<String, String>> partnerState(
      Registry.Family family, Map<String, String> state, Registry.Direction partner) {
    var found = new ArrayList<Map<String, String>>();

    for (Map.Entry<String, List<String>> property : family.states().properties().entrySet()) {
      for (String value : property.getValue()) {
        if (value.equals(state.get(property.getKey()))) {
          continue;
        }

        var changed = new TreeMap<>(state);
        changed.put(property.getKey(), value);
        Optional<Registry.Direction> back = family.traits().partnerOf(changed);
        if (back.filter(direction -> direction.dy() == -partner.dy()).isPresent()) {
          found.add(Map.copyOf(changed));
        }
      }
    }

    return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
  }

  /// What a `cells` element sets the cell at `at` of its box to: a structure part of class `body`
  /// under `core:base`.
  public Setter setter(Site.Element element, Position at) {
    return new Setter(
        element.name(),
        block(element).at(element.box().min().y(), at.y()),
        Optional.of(new PlanCell.Owner(element.name(), PlanCell.Role.BASE)),
        Standing.STRUCTURE);
  }

  /// Works out how each cell that two or more of the elements set composes.
  private void compose(List<Site.Element> elements, List<Lowered.Composed> composed) {
    var setters = new TreeMap<Position, List<Setter>>(BOTTOM_UP);
    elements.forEach(element -> places.put(element.name(), element.place()));
    composed.forEach(
        extension -> places.put(extension.element().name(), extension.element().place()));
    for (Lowered.Composed extension : composed) {
      String name = extension.element().name();
      extension
          .cells()
          .forEach((at, cell) ->
              setters.computeIfAbsent(at, _ -> new ArrayList<>()).add(setter(name, cell)));
    }

    for (Site.Element element : elements) {
      for (Map.Entry<Position, List<Setter>> set : setters.entrySet()) {
        if (Boxes.contains(element.box(), new Box(set.getKey(), set.getKey()))) {
          set.getValue().add(setter(element, set.getKey()));
        }
      }
    }

    for (int i = 0; i < elements.size(); i++) {
      for (int j = i + 1; j < elements.size(); j++) {
        Box one = elements.get(i).box();
        Box other = elements.get(j).box();
        if (!Boxes.overlaps(one, other)) {
          continue;
        }

        Box both = intersection(one, other);
        for (long y = both.min().y(); y <= both.max().y(); y++) {
          for (long z = both.min().z(); z <= both.max().z(); z++) {
            for (long x = both.min().x(); x <= both.max().x(); x++) {
              var point = new Position(x, y, z);
              List<Setter> at = setters.computeIfAbsent(point, _ -> new ArrayList<>());
              once(at, setter(elements.get(i), point));
              once(at, setter(elements.get(j), point));
            }
          }
        }
      }
    }

    setters.forEach((at, set) -> {
      if (set.size() > 1) {
        shared.put(at, outcome(at, set));
      }
    });
  }

  /// Adds the setter unless the element is among those that set the cell already, as it is when a
  /// third box or an extension element's cell has added it.
  private static void once(List<Setter> setters, Setter setter) {
    if (setters.stream().noneMatch(s -> s.name().equals(setter.name()))) {
      setters.add(setter);
    }
  }

  /// The cells two overlapping boxes share.
  private static Box intersection(Box one, Box other) {
    return new Box(
        new Position(
            Math.max(one.min().x(), other.min().x()),
            Math.max(one.min().y(), other.min().y()),
            Math.max(one.min().z(), other.min().z())),
        new Position(
            Math.min(one.max().x(), other.max().x()),
            Math.min(one.max().y(), other.max().y()),
            Math.min(one.max().z(), other.max().z())));
  }

  /// Resolve already lowered content without a design, extension session or mutable site state. The
  /// supplied places belong to the contributions, including those retained in history.
  public static Outcome resolve(
      List<Setter> setters, Map<String, Place.Position> places, Map<String, List<String>> merges) {
    return decide(setters, places, merges).outcome();
  }

  /// The ordinary site planner also records which equal or earlier setters lost a cell.
  private record Decision(Outcome outcome, List<String> alike, List<String> taken) {
    private Decision(Outcome outcome) {
      this(outcome, List.of(), List.of());
    }
  }

  /// How a cell that the elements set composes, noting each contender of a conflict.
  private Outcome outcome(Position at, List<Setter> setters) {
    var decision = decide(setters, places, merges);
    if (decision.outcome() instanceof Outcome.Conflict conflict) {
      recordConflict(conflict, setters);
    } else if (decision.outcome() instanceof Outcome.Won won) {
      if (!decision.alike().isEmpty()) alike.put(at, decision.alike());
      for (String loser : decision.taken()) {
        taken.computeIfAbsent(loser, _ -> new TreeMap<>(BOTTOM_UP)).put(at, won.source().name());
      }
    }
    return decision.outcome();
  }

  /// Apply the same standing, merge, overlay and file-order rules to site and shared claims.
  private static Decision decide(
      List<Setter> setters, Map<String, Place.Position> places, Map<String, List<String>> merges) {
    Standing top =
        setters.stream().map(Setter::standing).max(Comparator.naturalOrder()).orElseThrow();
    List<Setter> contenders =
        setters.stream().filter(s -> s.standing() == top).sorted(BY_NAME).toList();
    Setter first = contenders.getFirst();
    if (contenders.size() == 1) {
      return new Decision(new Outcome.Won(first, List.of()));
    }

    return switch (top) {
      case AIR, YIELDING_EARTH -> byName(contenders);
      case ENVELOPE, FIRM_EARTH ->
          contenders.stream().allMatch(s -> s.content().equals(first.content()))
              ? byName(contenders)
              : latest(contenders, places);
      case STRUCTURE ->
          merged(contenders, merges)
              .or(() -> overlay(contenders))
              .map(Decision::new)
              .orElseGet(() -> latest(contenders, places));
    };
  }

  /// The cell for contenders of which the first by name takes it whatever the others set, noting
  /// those that set what it does.
  ///
  /// @param contenders the cell's contenders of the highest standing, by name
  private static Decision byName(List<Setter> contenders) {
    Setter first = contenders.getFirst();
    List<String> equal =
        contenders.stream()
            .skip(1)
            .filter(s -> s.content().equals(first.content()))
            .map(Setter::name)
            .toList();
    return new Decision(new Outcome.Won(first, List.of()), equal, List.of());
  }

  /// The cell for contenders that would conflict when all of them are written in one design file:
  /// the one written last takes it alone. Missing, tied or different-file places leave a conflict.
  private static Decision latest(List<Setter> contenders, Map<String, Place.Position> places) {
    var found = new ArrayList<Map.Entry<Setter, Place.Position>>();
    String path = null;
    for (Setter contender : contenders) {
      Place.Position place = places.get(contender.name());
      if (place == null || (path != null && !place.path().equals(path))) {
        return conflict(contenders);
      }
      path = place.path();
      found.add(Map.entry(contender, place));
    }

    // Two names in a design never share a position. Contenders that do have no order between
    // them, so the last one is unknown and they conflict.
    Map.Entry<Setter, Place.Position> last =
        found.stream().max(Map.Entry.comparingByValue(SOURCE_ORDER)).orElseThrow();
    boolean unique =
        found.stream().filter(e -> SOURCE_ORDER.compare(e.getValue(), last.getValue()) == 0).count()
            == 1;
    if (!unique) return conflict(contenders);

    String winner = last.getKey().name();
    var losers =
        contenders.stream().map(Setter::name).filter(name -> !name.equals(winner)).toList();
    return new Decision(new Outcome.Won(last.getKey(), List.of()), List.of(), losers);
  }

  /// The cell for overlays of several elements that merge: they are of one block whose family
  /// declares a `merge`, none is under a scoped role, and they agree on every property the `merge`
  /// does not list. The merged overlay has each listed property `true` when any of them sets it,
  /// and the first overlay by name owns the cell. The other overlays co-own it, and so does a
  /// surface beneath, as for one overlay, which is the only other contender a merged cell can have.
  ///
  /// @param contenders the cell's contenders of the highest standing, by name
  private static Optional<Outcome> merged(
      List<Setter> contenders, Map<String, List<String>> merges) {
    List<Setter> overlays = contenders.stream().filter(s -> s.of("overlay")).toList();
    if (overlays.size() < 2) {
      return Optional.empty();
    }

    Setter first = overlays.getFirst();
    String block = first.content().block();
    List<String> merge = merges.get(block);
    if (merge == null
        || overlays.stream().anyMatch(s -> s.scoped() || !s.content().block().equals(block))) {
      return Optional.empty();
    }
    if (overlays.stream().anyMatch(s -> !outside(s, merge).equals(outside(first, merge)))) {
      return Optional.empty();
    }

    var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    properties.putAll(first.content().properties());
    for (String property : merge) {
      boolean set =
          overlays.stream().anyMatch(s -> "true".equals(s.content().properties().get(property)));
      properties.put(property, Boolean.toString(set));
    }

    var coOwners = new ArrayList<String>();
    overlays.stream().skip(1).forEach(s -> coOwners.add(s.name()));
    List<Setter> others = contenders.stream().filter(s -> !s.of("overlay")).toList();

    if (!others.isEmpty()) {
      // A surface alone beneath is the only contender a merged overlay can share the cell with,
      // and then only if the merged block is not air.
      if (others.size() != 1 || !others.getFirst().of("surface") || block.equals(AIR)) {
        return Optional.empty();
      }
      coOwners.add(others.getFirst().name());
      coOwners.sort(CodePointOrder.INSTANCE);
    }

    var setter =
        new Setter(
            first.name(), new Content.Plain(block, properties), first.owner(), first.standing());
    return Optional.of(new Outcome.Won(setter, coOwners));
  }

  /// The properties of what the element sets the cell to that a `merge` does not list.
  private static Map<String, String> outside(Setter setter, List<String> merge) {
    var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    setter
        .content()
        .properties()
        .forEach((property, value) -> {
          if (!merge.contains(property)) {
            properties.put(property, value);
          }
        });
    return properties;
  }

  /// The cell for a non-air overlay on another element's surface, co-owned by the surface's
  /// element, when the two contenders are those, unless both parts are under scoped roles, which
  /// would leave the surface's scoped role with no record of its own.
  private static Optional<Outcome> overlay(List<Setter> contenders) {
    if (contenders.size() != 2) {
      return Optional.empty();
    }

    for (Setter overlay : contenders) {
      Setter surface = contenders.get(contenders.indexOf(overlay) == 0 ? 1 : 0);
      if (overlay.of("overlay")
          && !overlay.content().block().equals(AIR)
          && surface.of("surface")
          && !(overlay.scoped() && surface.scoped())) {
        return Optional.of(new Outcome.Won(overlay, List.of(surface.name())));
      }
    }

    return Optional.empty();
  }

  private static Decision conflict(List<Setter> contenders) {
    return new Decision(new Outcome.Conflict(contenders.stream().map(Setter::name).toList()));
  }

  /// AE3004 names the standing of the contenders, including firm earth as earth.
  public static Cause conflictCause(Standing standing) {
    return switch (standing) {
      case STRUCTURE -> Cause.STRUCTURE;
      case ENVELOPE -> Cause.ENVELOPE;
      case FIRM_EARTH -> Cause.EARTH;
      case AIR, YIELDING_EARTH ->
          throw new EngineFault("air-and-yielding-earth-never-conflict", standing.name());
    };
  }

  /// All contenders in a conflict have the highest standing.
  private void recordConflict(Outcome.Conflict conflict, List<Setter> setters) {
    Standing standing =
        setters.stream().map(Setter::standing).max(Comparator.naturalOrder()).orElseThrow();
    Cause cause = conflictCause(standing);
    for (String contender : conflict.contenders()) {
      conflicting.computeIfAbsent(contender, _ -> new TreeSet<>()).add(cause);
    }
  }
}
