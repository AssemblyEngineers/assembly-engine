package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayDeque;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.physics.PhysicsRules;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.jspecify.annotations.Nullable;

/// Predicts the content a set cell holds once the plan is written: its corner, the properties the
/// connection rules of its block pack family predict from its neighbors and from what covers it,
/// the post the post rule tells, and the distance of a leaf that is not kept.
///
/// A prediction reads the world as the design will leave it: the content a set cell is set to
/// before its own prediction where an element sets it, the stored snapshot's content elsewhere, and
/// no content where the snapshot gives none. A property whose neighbor has no such content is left
/// as the design sets it.
final class CellPrediction {
  /// The property a leaf's distance is in.
  private static final String LEAF_DISTANCE = "distance";

  /// The property that tells which half or halves a slab fills, and its values.
  private static final String SLAB_TYPE = "type";

  private static final Set<String> SLAB_TYPES = Set.of("bottom", "double", "top");

  /// The four sides of a post, in the order the rule reads them: each and its opposite in turn.
  static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  /// What the post rule gives a set cell.
  private sealed interface PostOf {
    /// The post rule does not apply to the cell.
    record None() implements PostOf {}

    /// The rule tells the post.
    ///
    /// @param post the post of the cell's family
    /// @param value its `raised` or its `lowered`
    record Told(Post post, String value) implements PostOf {}

    /// The rule cannot tell the post, for the cause of `AE5270`.
    record Untold(Cause cause) implements PostOf {}
  }

  /// The connection rule of a family whose direction is a side.
  ///
  /// @param property the property the rule predicts
  private record SideRule(String property, Connection connection) {}

  /// The horizontal arms of a block, whether observed in its content or predicted from neighbors.
  private record PostSides(boolean north, boolean south, boolean west, boolean east) {
    /// Convert lookup directions to named sides so opposite pairs do not depend on list offsets.
    static PostSides of(Set<Registry.Direction> sides) {
      return new PostSides(
          sides.contains(Registry.Direction.NORTH),
          sides.contains(Registry.Direction.SOUTH),
          sides.contains(Registry.Direction.WEST),
          sides.contains(Registry.Direction.EAST));
    }

    boolean hasArm() {
      return north || south || west || east;
    }

    boolean lined() {
      return hasArm() && north == south && west == east;
    }

    /// Only a complete opposite pair shared by both walls makes a tall run below.
    boolean coversLineOf(PostSides below) {
      return (north && south && below.north && below.south)
          || (west && east && below.west && below.east);
    }
  }

  private final Registry registry;
  private final Map<String, SortedMap<String, Connection>> connections;
  private final Map<String, Physics> physics;
  private final Map<String, Post> posts;
  private final Set<String> raisers;
  private final SnapshotView view;
  private final Function<Position, Optional<Content>> setting;
  private final CornerRule corners;

  /// A prediction against the snapshot and the registry dump, with the block pack data of the
  /// families and the cells the elements set.
  CellPrediction(
      Registry registry, FamilyDeclarations families, SnapshotView view, SettingElements setting) {
    this(registry, families, view, setting::contentAt);
  }

  /// A prediction whose setting lookup is supplied by captured design data.
  CellPrediction(
      Registry registry,
      FamilyDeclarations families,
      SnapshotView view,
      Function<Position, Optional<Content>> setting) {
    this.registry = registry;
    this.connections = families.connections();
    this.physics = families.physics();
    this.posts = families.posts();
    this.raisers = families.raisers();
    this.view = view;
    this.setting = setting;
    this.corners = new CornerRule(registry, families.corners(), this::stated);
  }

  /// The registry dump the prediction reads.
  Registry registry() {
    return registry;
  }

  /// The `physics` of each family that declares one, by block id.
  Map<String, Physics> physics() {
    return physics;
  }

  /// The stored snapshot the prediction reads.
  SnapshotView view() {
    return view;
  }

  /// The planned content of a set cell that the design sets to `set`: its corner when the corner
  /// rule tells it, each property a rule of the block's family that applies to it predicts from the
  /// seen content of its neighbor, its post when the post rule tells it, and the rest as `set`
  /// gives it, and for a leaf that is not kept its distance.
  Content planned(Position at, Content set) {
    Content predicted = predicted(at, corners.cornered(at, set));

    if (postOf(at, set) instanceof PostOf.Told(Post post, String value)) {
      SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
      properties.putAll(predicted.properties());
      properties.put(post.property(), value);

      Content source = predicted;
      predicted =
          source
              .optionalPayload()
              .<Content>map(payload -> new Content.WithPayload(source.block(), properties, payload))
              .orElseGet(() -> new Content.Plain(source.block(), properties));
    }

    return leafDistance(at, predicted);
  }

  /// What the post rule says about a write cell, for the findings of `AE5270`.
  ///
  /// @param untold the cause the rule cannot tell the cell's post for, empty when it can or the
  ///   rule does not apply to the cell
  /// @param unsettled whether the rule applies and the game can change the post as the plan writes
  record PostCheck(Optional<Cause> untold, boolean unsettled) {}

  /// Checks the post rule against a write cell.
  ///
  /// @param written the cells the plan writes
  PostCheck postCheck(Position at, Content set, Set<Position> written) {
    PostOf told = postOf(at, set);
    Optional<Cause> untold =
        told instanceof PostOf.Untold(Cause cause) ? Optional.of(cause) : Optional.empty();
    boolean unsettled = !(told instanceof PostOf.None) && unsettled(at, set, written);

    return new PostCheck(untold, unsettled);
  }

  /// Whether a write cell the post rule applies to is unsettled by a side or from above, so that
  /// the game can change the post the rule tells as the plan writes.
  private boolean unsettled(Position at, Content set, Set<Position> written) {
    for (Registry.Direction side : SIDES) {
      Position next = step(at, side);
      if (setting.apply(next).isEmpty()
          && snapshotContent(next).filter(content -> unsettledFaces(next, content)).isPresent()) {
        return true;
      }
    }

    Position up = step(at, Registry.Direction.UP);
    if (setting.apply(up).isPresent()
        || snapshotContent(up).filter(over -> armed(over.block())).isEmpty()) {
      return false;
    }

    return connecting(at, set).filter(PostSides::lined).isPresent() && reaches(up, at, written);
  }

  /// The content the stored snapshot gives a cell, or none when it gives it none.
  Optional<Content> snapshotContent(Position at) {
    return view.knows(new Box(at, at)) ? view.contentAt(at) : Optional.empty();
  }

  /// The content the snapshot gives a cell it was checked to know.
  Content known(Position at) {
    return view.contentAt(at)
        .orElseThrow(() -> new EngineFault("known-cell-has-content", "no content"));
  }

  /// The cell next to a cell in a direction.
  static Position step(Position at, Registry.Direction direction) {
    return Coordinates.offset(at, direction.dx(), direction.dy(), direction.dz());
  }

  /// The direction that points back from the cell a direction points to.
  static Registry.Direction opposite(Registry.Direction direction) {
    for (Registry.Direction other : Registry.Direction.values()) {
      if (other.dx() == -direction.dx()
          && other.dy() == -direction.dy()
          && other.dz() == -direction.dz()) {
        return other;
      }
    }

    throw new EngineFault("direction-has-an-opposite", direction.name());
  }

  /// The post the post rule gives a set cell the design sets to `set`, as the game's
  /// `WallBlock.shouldRaisePost` settles it from the cell's sides and the content above it.
  private PostOf postOf(Position at, Content set) {
    Post post = posts.get(set.block());
    if (post == null || !supportsPost(set.block(), post)) {
      return new PostOf.None();
    }

    // An upper raised post settles the result even when a side below it is unknown.
    Optional<Content> above = above(at);
    if (above.filter(content -> holdsPost(content, PostHeight.RAISED)).isPresent()) {
      return new PostOf.Told(post, post.raised());
    }

    Optional<PostSides> connected = connecting(at, set);
    if (connected.isEmpty()) {
      return new PostOf.Untold(Cause.UNKNOWN_NEIGHBOR);
    }

    PostSides sides = connected.get();
    if (!sides.lined()) {
      return new PostOf.Told(post, post.raised());
    }

    return above.isEmpty()
        ? new PostOf.Untold(Cause.UNKNOWN_NEIGHBOR)
        : postUnder(post, sides, above.get());
  }

  /// A pack's post declaration can predict a property only when both values can be written.
  private boolean supportsPost(String block, Post post) {
    Registry.Family listed = registry.blocks().get(block);
    if (listed == null) {
      return false;
    }

    List<String> values = listed.states().properties().get(post.property());
    return values != null && values.contains(post.raised()) && values.contains(post.lowered());
  }

  /// Once the sides form a line, the content above decides whether the line needs a post.
  private PostOf postUnder(Post post, PostSides sides, Content over) {
    if (holdsPost(over, PostHeight.LOWERED)) {
      PostSides arms = heldArms(over);
      boolean raised = arms.hasArm() && !arms.coversLineOf(sides);
      return new PostOf.Told(post, raised ? post.raised() : post.lowered());
    }

    if (raisers.contains(over.block())) {
      // Arms over both sides of a line make them tall, which lowers the post. Without them the
      // block's middle covers the post, so unlike a wall with no arm it raises one.
      boolean tall = heldArms(over).coversLineOf(sides);
      return new PostOf.Told(post, tall ? post.lowered() : post.raised());
    }

    if (PhysicsRules.free(registry, over) || sturdyDown(over)) {
      return new PostOf.Told(post, post.lowered());
    }

    return new PostOf.Untold(Cause.UNKNOWN_SHAPE);
  }

  /// The sides at which a post content connects.
  private PostSides heldArms(Content over) {
    var arms = EnumSet.noneOf(Registry.Direction.class);
    for (Registry.Direction side : SIDES) {
      if (holdsArm(over, side)) {
        arms.add(side);
      }
    }
    return PostSides.of(arms);
  }

  /// Whether a content connects at a side, read from its own family's side property, which may
  /// differ from that of the wall below it. A family with no rule for the side has no arm there.
  private boolean holdsArm(Content content, Registry.Direction side) {
    return sideRule(content.block(), side)
        .filter(rule -> {
          String held = content.properties().get(rule.property());
          return held != null && !held.equals(rule.connection().unconnected());
        })
        .isPresent();
  }

  /// Whether a block can hold arms over a wall: a post block, or one that raises a post.
  private boolean overhangs(String block) {
    return posts.containsKey(block) || raisers.contains(block);
  }

  /// Whether a block has arms that its neighbors set, so that the game can change what it does to
  /// the post under it.
  private boolean armed(String block) {
    return overhangs(block) && SIDES.stream().anyMatch(side -> sideRule(block, side).isPresent());
  }

  /// The content above a set cell: the planned content of the cell above when it is a set cell,
  /// else its seen content, or none.
  private Optional<Content> above(Position at) {
    Position up = step(at, Registry.Direction.UP);
    return setting.apply(up).map(set -> planned(up, set)).or(() -> snapshotContent(up));
  }

  /// The content above a set cell as far as it can cover a side of that cell: the content of a set
  /// cell above with its own sides predicted, else its seen content, or none. Nothing above that
  /// cell changes whether its sides connect, so this reads no higher, and a column of walls is
  /// worked out one cell at a time.
  private Optional<Content> cover(Position at) {
    Position up = step(at, Registry.Direction.UP);
    return setting
        .apply(up)
        .map(set -> sides(up, corners.cornered(up, set), null))
        .or(() -> snapshotContent(up));
  }

  /// Whether a content covers a side of the cell below it: an arm at the same side, or a full
  /// bottom face.
  private boolean covers(Content over, Registry.Direction side) {
    return sturdyDown(over) || (overhangs(over.block()) && holdsArm(over, side));
  }

  /// The post state to check.
  private enum PostHeight {
    RAISED,
    LOWERED
  }

  /// Whether a content is a post content that holds its family's post at the given height.
  private boolean holdsPost(Content content, PostHeight height) {
    Post post = posts.get(content.block());
    return post != null
        && (height == PostHeight.RAISED ? post.raised() : post.lowered())
            .equals(content.properties().get(post.property()));
  }

  /// Read every side before telling whether they form a line. Missing content is different from a
  /// neighbor that the wall does not connect to.
  private Optional<PostSides> connecting(Position at, Content set) {
    var connecting = EnumSet.noneOf(Registry.Direction.class);

    for (Registry.Direction side : SIDES) {
      Optional<Content> neighbor = seen(step(at, side));
      if (neighbor.isEmpty()) {
        return Optional.empty();
      }

      if (rule(set.block(), side).connection().connects(neighbor.get(), registry)) {
        connecting.add(side);
      }
    }

    return Optional.of(PostSides.of(connecting));
  }

  /// The connection rule of a family with a post whose direction is the side. A load gives each
  /// such family one.
  private SideRule rule(String block, Registry.Direction side) {
    return sideRule(block, side).orElseThrow(() -> new EngineFault("post-without-side", block));
  }

  /// The connection rule of a block's family whose direction is the side, when it has one.
  private Optional<SideRule> sideRule(String block, Registry.Direction side) {
    return connections.getOrDefault(block, new TreeMap<>()).entrySet().stream()
        .filter(rule -> rule.getValue().direction() == side)
        .findFirst()
        .map(rule -> new SideRule(rule.getKey(), rule.getValue()));
  }

  /// Whether a write reaches the unset cell `start` for the set cell `owner`: a written cell other
  /// than `owner` is next to `start`, or next to a cell of a chain of unset cells that starts at
  /// it, each next to the one before it and each with a seen content that a write beside it can
  /// change.
  private boolean reaches(Position start, Position owner, Set<Position> written) {
    var chain = new TreeSet<Position>(BOTTOM_UP);
    var queue = new ArrayDeque<Position>();
    chain.add(start);
    queue.add(start);

    while (!queue.isEmpty()) {
      Position here = queue.poll();
      for (Registry.Direction toward : Registry.Direction.values()) {
        Position next = step(here, toward);
        if (next.equals(owner)) {
          continue;
        }

        if (written.contains(next)) {
          return true;
        }

        if (!chain.contains(next)
            && setting.apply(next).isEmpty()
            && snapshotContent(next).filter(content -> shapeDepends(next, content)).isPresent()) {
          chain.add(next);
          queue.add(next);
        }
      }
    }

    return false;
  }

  /// Whether the faces an unset block shows a neighbor can change as the plan writes: a rule of its
  /// `sturdy` trait names a property, and what the plan leaves beside it does not keep that
  /// property as it is.
  private boolean unsettledFaces(Position at, Content content) {
    Registry.Family listed = registry.blocks().get(content.block());
    if (listed == null) {
      return false;
    }

    var named = new TreeSet<String>(CodePointOrder.INSTANCE);
    listed.traits().sturdy().forEach(rule -> named.addAll(rule.when().keySet()));
    return !named.isEmpty()
        && !followsSlabType(listed, named)
        && !corners.keeps(at, content, named);
  }

  /// Whether the faces follow nothing but a slab's `type`, which no neighbor changes.
  private static boolean followsSlabType(Registry.Family listed, Set<String> named) {
    List<String> types = listed.states().properties().get(SLAB_TYPE);
    return named.equals(Set.of(SLAB_TYPE)) && types != null && Set.copyOf(types).equals(SLAB_TYPES);
  }

  /// Whether a content has arms or faces that follow its neighbors, so that the game can change its
  /// shape when a neighbor changes.
  private boolean shapeDepends(Position at, Content content) {
    return armed(content.block()) || unsettledFaces(at, content);
  }

  /// Whether the registry dump lists the content's block and gives its state `down` among its
  /// sturdy faces, so its bottom face is full.
  private boolean sturdyDown(Content content) {
    Registry.Family listed = registry.blocks().get(content.block());
    return listed != null
        && listed.traits().sturdyFacesOf(content.properties()).contains(Registry.Direction.DOWN);
  }

  /// The content with the `distance` of the leaf in the world of seen content, when the cell is a
  /// leaf that is not kept and the registry dump gives its block that distance. The game never
  /// works the distance of a placed leaf out itself, so the plan names the distance that the leaf
  /// rule counts.
  private Content leafDistance(Position at, Content content) {
    Physics held = physics.get(content.block());
    if (held == null || held.role() != Physics.Role.LEAF || held.keeps(content)) {
      return content;
    }

    Registry.Family listed = registry.blocks().get(content.block());
    // The winner of a cell several elements set may be unlisted, as for a prediction.
    if (listed == null) {
      return content;
    }

    String distance = Integer.toString(PhysicsRules.distance(this::seen, physics, at));
    List<String> values = listed.states().properties().get(LEAF_DISTANCE);
    if (values == null || !values.contains(distance)) {
      return content;
    }

    SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
    properties.putAll(content.properties());
    properties.put(LEAF_DISTANCE, distance);

    return content
        .optionalPayload()
        .<Content>map(payload -> new Content.WithPayload(content.block(), properties, payload))
        .orElseGet(() -> new Content.Plain(content.block(), properties));
  }

  /// The content `set` with each property a connection rule of its family predicts from the seen
  /// content of the neighbor, a side that the content above covers at its covered value.
  private Content predicted(Position at, Content set) {
    boolean coverable =
        connections.getOrDefault(set.block(), new TreeMap<>()).values().stream()
            .anyMatch(rule -> rule.covered().isPresent());
    return sides(at, set, coverable ? cover(at).orElse(null) : null);
  }

  /// The content `set` with the properties of its family's connection rules predicted. With no
  /// content above, no side is covered.
  private Content sides(Position at, Content set, @Nullable Content over) {
    SortedMap<String, Connection> rules = connections.get(set.block());
    if (rules == null || rules.isEmpty()) {
      return set;
    }

    Registry.Family listed = registry.blocks().get(set.block());
    // A block pack is not checked against the registry dump, and the winner of a cell several
    // elements set is another element's to plan, so its block may be unlisted. That element is
    // refused with `unlisted_block` and writes nothing, so no property is predicted.
    if (listed == null) {
      return set;
    }

    Registry.States states = listed.states();
    SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
    properties.putAll(set.properties());

    rules.forEach((property, rule) -> {
      List<String> values = states.properties().get(property);
      // A rule whose property or values the registry dump does not give predicts nothing.
      if (values == null
          || !values.contains(rule.connected())
          || !values.contains(rule.unconnected())) {
        return;
      }

      Position next = step(at, rule.direction());
      // A neighbor with no seen content leaves the property as the design sets it.
      seen(next)
          .ifPresent(neighbor ->
              properties.put(
                  property,
                  rule.connects(neighbor, registry)
                      ? joined(rule, values, over)
                      : rule.unconnected()));
    });

    return set.optionalPayload()
        .<Content>map(payload -> new Content.WithPayload(set.block(), properties, payload))
        .orElseGet(() -> new Content.Plain(set.block(), properties));
  }

  /// The value of a side that connects: the rule's `covered` when the content above covers the side
  /// and the dump gives the property that value, else its `connected`.
  private String joined(Connection rule, List<String> values, @Nullable Content over) {
    if (over == null || !covers(over, rule.direction())) {
      return rule.connected();
    }
    return rule.covered().filter(values::contains).orElse(rule.connected());
  }

  /// The seen content of a cell: what the design sets it to with its corner predicted, before the
  /// rest of its own prediction, when it is a set cell, else what the snapshot gives it, or none
  /// when the snapshot gives it none. A corner changes which faces of a stair are full.
  private Optional<Content> seen(Position at) {
    return setting.apply(at).map(set -> corners.cornered(at, set)).or(() -> snapshotContent(at));
  }

  /// What the design sets a cell to, before any prediction, else what the snapshot gives it.
  private Optional<Content> stated(Position at) {
    return setting.apply(at).or(() -> snapshotContent(at));
  }
}
