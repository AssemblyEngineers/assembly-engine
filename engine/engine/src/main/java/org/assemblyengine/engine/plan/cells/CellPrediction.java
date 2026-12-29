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
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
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
/// as the design sets it. The block above a cell is read as the game will hold it, which for a cell
/// that is in place, and so not written, can keep arms the snapshot holds.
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

    /// The sides of each opposite pair that has both of its sides here.
    PostSides pairs() {
      return new PostSides(north && south, north && south, west && east, west && east);
    }

    /// Whether each of the other's sides is here too.
    boolean holds(PostSides other) {
      return (north || !other.north)
          && (south || !other.south)
          && (west || !other.west)
          && (east || !other.east);
    }
  }

  private final Registry registry;
  private final Map<String, SortedMap<String, Connection>> connections;
  private final Map<String, Physics> physics;
  private final Map<String, Post> posts;
  private final Set<String> raisers;
  private final SnapshotView view;
  private final Function<Position, Optional<Content>> setting;
  private final Predicate<Position> runningWater;
  private final CornerRule corners;
  private final Equality equality;

  /// Whether the plan writes each cell that has been asked about. Telling it predicts the cell,
  /// which asks about cells higher up, so without this a stack of walls is worked out over and
  /// over.
  private final Map<Position, Boolean> writes = new TreeMap<>(BOTTOM_UP);

  /// The planned content of each set cell that a cell below has read and that reads the cell above
  /// it in turn. Without it a column is worked out once more for every cell under it.
  private final Map<Position, Content> column = new TreeMap<>(BOTTOM_UP);

  /// A cell and what the design sets it to.
  private record SetCell(Position at, Content set) {}

  /// A prediction against the snapshot and the registry dump, with the block pack data of the
  /// families and the cells the elements set.
  CellPrediction(
      Registry registry, FamilyDeclarations families, SnapshotView view, SettingElements setting) {
    this(registry, families, view, setting::contentAt, setting::runningWater);
  }

  /// A prediction whose setting lookup is supplied by captured design data.
  CellPrediction(
      Registry registry,
      FamilyDeclarations families,
      SnapshotView view,
      Function<Position, Optional<Content>> setting) {
    this(registry, families, view, setting, _ -> false);
  }

  /// The source of a set cell also determines whether its air can hold running water.
  CellPrediction(
      Registry registry,
      FamilyDeclarations families,
      SnapshotView view,
      Function<Position, Optional<Content>> setting,
      Predicate<Position> runningWater) {
    this.registry = registry;
    this.connections = families.connections();
    this.physics = families.physics();
    this.posts = families.posts();
    this.raisers = families.raisers();
    this.view = view;
    this.setting = setting;
    this.runningWater = runningWater;
    this.equality = new Equality(families.masks());
    this.corners =
        new CornerRule(
            registry,
            families.corners(),
            this::stated,
            content -> {
              Registry.Family listed = registry.blocks().get(content.block());
              return listed != null && families.leavesShapeUndescribed(content.block(), listed);
            });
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
    Content kept = column.get(at);
    // A caller may ask with what another element sets, which the content kept says nothing of.
    if (kept != null && setting.apply(at).filter(set::equals).isPresent()) {
      return kept;
    }

    return predict(at, set);
  }

  /// Works out the content that `planned` gives.
  private Content predict(Position at, Content set) {
    // Working out the block above reads up the column, so it is done once for the sides and the
    // post together.
    Content over = readsAbove(set.block()) ? above(at).orElse(null) : null;
    Content predicted = sides(at, corners.cornered(at, set), over);

    if (postOf(at, set, over) instanceof PostOf.Told(Post post, String value)) {
      SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
      properties.putAll(predicted.properties());
      properties.put(post.property(), value);
      predicted = holding(predicted, properties);
    }

    return leafDistance(at, predicted);
  }

  /// Whether the prediction of a block reads the cell above it: for its post, or for the covered
  /// value of a side.
  private boolean readsAbove(String block) {
    return posts.containsKey(block)
        || connections.getOrDefault(block, new TreeMap<>()).values().stream()
            .anyMatch(rule -> rule.covered().isPresent());
  }

  /// The content with other properties and the same payload.
  private static Content holding(Content content, SortedMap<String, String> properties) {
    return content
        .optionalPayload()
        .<Content>map(payload -> new Content.WithPayload(content.block(), properties, payload))
        .orElseGet(() -> new Content.Plain(content.block(), properties));
  }

  /// What the post rule says about a write cell, for the findings of `AE5270`.
  ///
  /// @param untold the cause the cell's post cannot be told for, by the rule or because of a wall
  ///   in place above it, empty when it can or the rule does not apply to the cell
  /// @param unsettled whether the rule applies and the game can change the post as the plan writes
  record PostCheck(Optional<Cause> untold, boolean unsettled) {}

  /// Whether the block's family declares a post rule.
  boolean hasPost(String block) {
    return posts.containsKey(block);
  }

  /// Checks the post rule against a write cell.
  ///
  /// @param written the cells the plan writes
  PostCheck postCheck(Position at, Content set, Set<Position> written) {
    PostOf told = postOf(at, set, hasPost(set.block()) ? above(at).orElse(null) : null);
    if (told instanceof PostOf.None) {
      return new PostCheck(Optional.empty(), false);
    }

    Optional<Cause> untold =
        told instanceof PostOf.Untold(Cause cause)
            ? Optional.of(cause)
            : line(at, set, written).flatMap(line -> untoldAbove(at, line, written));

    return new PostCheck(untold, unsettled(at, set, written));
  }

  /// The longest line that the sides of a wall can form and what is above it can bear on, or none.
  /// A wall in place has the arms it keeps. A written wall may or may not connect at a side with no
  /// seen neighbor.
  private Optional<PostSides> line(Position at, Content set, Set<Position> written) {
    if (!written.contains(at)) {
      return Optional.of(heldArms(standing(at, set))).filter(PostSides::lined);
    }

    var connected = EnumSet.noneOf(Registry.Direction.class);
    var unread = EnumSet.noneOf(Registry.Direction.class);
    for (Registry.Direction side : SIDES) {
      Optional<Content> neighbor = seen(step(at, side));
      if (neighbor.isEmpty()) {
        unread.add(side);
      } else if (rule(set.block(), side).connection().connects(neighbor.get(), registry)) {
        connected.add(side);
      }
    }
    var open = EnumSet.copyOf(connected);
    open.addAll(unread);

    PostSides line = PostSides.of(open).pairs();
    boolean possible = line.hasArm() && line.holds(PostSides.of(connected));
    // With a side unread, only the post of the wall above tells this one, so that wall has to be
    // able to lower the line.
    return possible && (unread.isEmpty() || armsAbove(at).coversLineOf(line))
        ? Optional.of(line)
        : Optional.empty();
  }

  /// The sides at which the block above a cell can have an arm once the plan is written: those
  /// where it has one, and those where the plan changes the block beside it.
  private PostSides armsAbove(Position at) {
    Position up = step(at, Registry.Direction.UP);
    var arms = EnumSet.noneOf(Registry.Direction.class);
    above(at)
        .ifPresent(over -> {
          for (Registry.Direction side : SIDES) {
            if (holdsArm(over, side) || changes(step(up, side))) {
              arms.add(side);
            }
          }
        });
    return PostSides.of(arms);
  }

  /// Why the walls in place above a wall whose sides can form `line` leave its post untold, or
  /// none. A wall in place is not written, so it has no finding of its own, and the plan reads the
  /// post it holds, which the game can work out again.
  private Optional<Cause> untoldAbove(Position at, PostSides line, Set<Position> written) {
    PostSides below = line;
    for (Position up = step(at, Registry.Direction.UP);
        !written.contains(up);
        up = step(up, Registry.Direction.UP)) {
      Content set =
          setting.apply(up).filter(content -> posts.containsKey(content.block())).orElse(null);
      Content held = snapshotContent(up).orElse(null);
      if (set == null || held == null || !held.block().equals(set.block())) {
        break;
      }

      PostSides arms = heldArms(standing(up, set));
      // Arms that cover no whole line of it raise the post below, whichever post this wall has.
      if (arms.hasArm() && !arms.coversLineOf(below)) {
        break;
      }

      Optional<Cause> cause = changedPost(up, held, arms);
      // Over sides in no line this wall is raised whatever is above it, so no wall higher counts.
      if (cause.isPresent() || !arms.lined()) {
        return cause;
      }
      below = arms;
    }

    return Optional.empty();
  }

  /// Why a wall in place with the arms given may not keep the post it holds, or none when it does.
  private Optional<Cause> changedPost(Position at, Content held, PostSides arms) {
    // The game works the post out from the arms and the block above, so it stays while both do.
    if (arms.equals(heldArms(held)) && !changes(step(at, Registry.Direction.UP))) {
      return Optional.empty();
    }

    return switch (postFrom(held.block(), () -> Optional.of(arms), above(at).orElse(null))) {
      case PostOf.None() -> Optional.empty();
      case PostOf.Told(Post post, String value) ->
          value.equals(held.properties().get(post.property()))
              ? Optional.empty()
              : Optional.of(Cause.UNSETTLED_NEIGHBOR);
      case PostOf.Untold(Cause cause) ->
          Optional.of(cause == Cause.UNKNOWN_NEIGHBOR ? cause : Cause.UNSETTLED_NEIGHBOR);
    };
  }

  /// Whether a write cell the post rule applies to is unsettled by a side or from above, so that
  /// the game can change the post the rule tells as the plan writes.
  private boolean unsettled(Position at, Content set, Set<Position> written) {
    if (besideUnsettledFaces(at, written)) {
      return true;
    }

    // What stands above matters only over a line.
    if (line(at, set, written).isEmpty()) {
      return false;
    }

    Position up = step(at, Registry.Direction.UP);
    Optional<Content> setAbove = setting.apply(up);
    if (setAbove.isEmpty()) {
      return snapshotContent(up).filter(over -> armed(over.block())).isPresent()
          && reaches(up, at, written);
    }

    Content over = setAbove.get();
    if (!armed(over.block())) {
      return false;
    }

    // A block with no post never has a finding of its own, so the cells that decide its arms are
    // judged here.
    if (!posts.containsKey(over.block())) {
      return besideUnsettledFaces(up, written);
    }

    // One with a post has its own finding when it is written. One in place is checked nowhere
    // else, so it is judged here as a written one is.
    return !written.contains(up) && unsettled(up, over, written);
  }

  /// Whether a cell has at one of its sides an unset block that shows it faces the game can change.
  /// Beside a written cell such a block is next to a write. Beside a cell in place, a write has to
  /// reach it.
  private boolean besideUnsettledFaces(Position at, Set<Position> written) {
    for (Registry.Direction side : SIDES) {
      Position next = step(at, side);
      if (setting.apply(next).isEmpty()
          && snapshotContent(next).filter(content -> unsettledFaces(next, content)).isPresent()
          && (written.contains(at) || reaches(next, at, written))) {
        return true;
      }
    }

    return false;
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
  private PostOf postOf(Position at, Content set, @Nullable Content above) {
    return postFrom(set.block(), () -> connecting(at, set), above);
  }

  /// The post of a wall of the block from the sides it connects on, asked for only when the post
  /// turns on them, and the content above it.
  private PostOf postFrom(
      String block, Supplier<Optional<PostSides>> sidesOf, @Nullable Content above) {
    Post post = posts.get(block);
    if (post == null || !supportsPost(block, post)) {
      return new PostOf.None();
    }

    // An upper raised post settles the result even when a side below it is unknown.
    if (above != null && holdsPost(above, PostHeight.RAISED)) {
      return new PostOf.Told(post, post.raised());
    }

    Optional<PostSides> connected = sidesOf.get();
    if (connected.isEmpty()) {
      return new PostOf.Untold(Cause.UNKNOWN_NEIGHBOR);
    }

    PostSides sides = connected.get();
    if (!sides.lined()) {
      return new PostOf.Told(post, post.raised());
    }

    return above == null
        ? new PostOf.Untold(Cause.UNKNOWN_NEIGHBOR)
        : postUnder(post, sides, above);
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

  /// The content above a set cell as the game will hold it: what stands there once the plan is
  /// written when it is a set cell, else its seen content, or none.
  private Optional<Content> above(Position at) {
    Position up = step(at, Registry.Direction.UP);
    Optional<Content> set = setting.apply(up);
    if (set.isEmpty()) {
      return snapshotContent(up);
    }

    if (readsAbove(set.get().block()) && !column.containsKey(up)) {
      predictColumn(new SetCell(up, set.get()));
    }

    return Optional.of(standing(up, set.get()));
  }

  /// Predicts, from the top down, `lowest` and the run of set cells over it that each read the cell
  /// above. Each then finds the one above it predicted, so no call goes deeper for a taller column,
  /// whose height a kit's grid does not limit.
  private void predictColumn(SetCell lowest) {
    var run = new ArrayDeque<SetCell>();
    run.push(lowest);
    for (Position up = step(lowest.at(), Registry.Direction.UP);
        !column.containsKey(up);
        up = step(up, Registry.Direction.UP)) {
      Optional<Content> set = setting.apply(up).filter(content -> readsAbove(content.block()));
      if (set.isEmpty()) {
        break;
      }
      run.push(new SetCell(up, set.get()));
    }

    run.forEach(cell -> column.put(cell.at(), predict(cell.at(), cell.set())));
  }

  /// What the game holds at a set cell once the plan is written. A written cell holds its planned
  /// content. A cell in place is left as it is, and the game reworks an arm only when the block at
  /// its side changes, so a block with arms keeps the arm the snapshot holds at each side whose
  /// neighbor the writes cannot change.
  private Content standing(Position at, Content set) {
    Content planned = planned(at, set);
    Optional<Content> kept =
        snapshotContent(at)
            .filter(held -> held.block().equals(planned.block()) && inPlace(at, held, planned));
    if (kept.isEmpty() || !armed(planned.block())) {
      return planned;
    }

    Content held = kept.get();
    SortedMap<String, String> properties = new TreeMap<>(CodePointOrder.INSTANCE);
    properties.putAll(planned.properties());
    for (Registry.Direction side : SIDES) {
      // Only an arm that the two disagree on asks about the neighbor, which predicts cells.
      if (holdsArm(held, side) != holdsArm(planned, side) && !changes(step(at, side))) {
        String property = rule(planned.block(), side).property();
        properties.computeIfPresent(
            property, (name, value) -> held.properties().getOrDefault(name, value));
      }
    }

    return holding(planned, properties);
  }

  /// Whether the writes can change the block at a cell: the plan writes it, or it has arms or faces
  /// that follow its neighbors and the plan writes a cell beside it, as with a stair that is not
  /// written and turns. What is below is not asked, since it changes no arm and no stair, and
  /// asking it could come back to the cell that is being told.
  private boolean changes(Position at) {
    if (writes(at)) {
      return true;
    }

    Optional<Content> held =
        snapshotContent(at)
            .filter(content -> armed(content.block()) || unsettledFaces(at, content));
    if (held.isEmpty()) {
      return false;
    }

    for (Registry.Direction toward : Registry.Direction.values()) {
      if (toward != Registry.Direction.DOWN
          && changedFrom(held.get(), toward)
          && writes(step(at, toward))) {
        return true;
      }
    }

    return false;
  }

  /// Whether the plan writes a cell: an element sets it and the snapshot does not hold what it is
  /// planned to hold.
  private boolean writes(Position at) {
    Boolean known = writes.get(at);
    if (known == null) {
      known =
          setting
              .apply(at)
              .flatMap(set -> snapshotContent(at).map(held -> !inPlace(at, held, planned(at, set))))
              .orElse(false);
      writes.put(at, known);
    }

    return known;
  }

  /// Compares as the planner does when it decides which cells are in place.
  boolean inPlace(Position at, Content held, Content planned) {
    return ContentEquality.holds(equality, held, planned, () -> runningWater.test(at));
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

  /// Whether a write can change the unwritten block at `start`, which has arms or faces that follow
  /// its state, for the set cell `owner`. A block with arms changes for a written cell at its
  /// sides, or above it when it has a post, and passes the change on only upward from a post. A
  /// block whose faces follow its state changes for a written cell on any side, and passes it on to
  /// any such block beside it. A written cell reaches `start` through a chain of cells that changes
  /// this way. None of them is written, but an element can set one that is in place: the game
  /// changes it from the content the snapshot holds, which is the content judged.
  private boolean reaches(Position start, Position owner, Set<Position> written) {
    var chain = new TreeSet<Position>(BOTTOM_UP);
    var queue = new ArrayDeque<Position>();
    chain.add(start);
    queue.add(start);

    while (!queue.isEmpty()) {
      Position here = queue.poll();
      Content content = known(here);
      boolean faces = unsettledFaces(here, content);
      for (Registry.Direction toward : Registry.Direction.values()) {
        Position next = step(here, toward);
        if (next.equals(owner) || !(faces || changedFrom(content, toward))) {
          continue;
        }

        if (written.contains(next)) {
          return true;
        }

        boolean armsCarry = !faces && toward == Registry.Direction.UP;
        if (!chain.contains(next)
            && snapshotContent(next)
                .filter(held -> unsettledFaces(next, held) || (armsCarry && armed(held.block())))
                .isPresent()) {
          chain.add(next);
          queue.add(next);
        }
      }
    }

    return false;
  }

  /// Whether a change in a direction from a block with arms can change it: at a side, its arm
  /// there, and above, the post of a block that has one. A change below changes nothing either, but
  /// in a chain the cell below is `owner` or already in it, so it is not told apart here.
  private boolean changedFrom(Content content, Registry.Direction toward) {
    return toward != Registry.Direction.UP || posts.containsKey(content.block());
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

    return holding(content, properties);
  }

  /// The content `set` with each property a connection rule of its family predicts from the seen
  /// content of the neighbor, a side that the content above covers at its covered value. With no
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
