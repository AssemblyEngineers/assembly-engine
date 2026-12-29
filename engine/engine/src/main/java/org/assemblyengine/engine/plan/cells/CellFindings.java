package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner.Round;
import org.assemblyengine.engine.plan.cells.CellPlanner.Writer;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.physics.FloatingComponents;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.physics.PhysicsRules;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Finds what is wrong with the cells the elements are planned to write, once every element is
/// planned. Every finding here leaves its element's cells in the plan, and every finding blocks the
/// plan unless its code is a warning or a downgrade block makes it one.
///
/// An element with a write cell that holds the support of a block the plan does not write gets a
/// finding of `AE5004`: the game would pop that block, and no cell of the plan or its receipt would
/// let rollback restore it. An element with a write cell whose post the post rule cannot tell, or
/// that the game can change as the plan writes cells near the unset cells the rule reads, gets a
/// finding of `AE5270`. An element that owns the lowest cell of a component of blocks that floats
/// once the plan is written and did not float whole before it, or is blamed for a component it cut
/// loose, gets a finding of `AE4090` when the component holds a block that was held up before and
/// is not the design's, and the warning `AE4091` otherwise. An element a falling block with nothing
/// under it is attributed to gets `AE4160`, and one a leaf too far from a log is attributed to gets
/// `AE4161`, by the roles the block pack families give. The conditions and the rules the components
/// declared give findings of `AE4170`, `AE4171`, `AE4360` and `AE4361`.
///
/// The world each rule reads is the one the plan writes: the stored snapshot with every write cell
/// laid over it.
final class CellFindings {
  /// The block type of a `cells` element, which a seam condition may list as an owner's kind.
  private static final String CELLS = "cells";

  /// The most code points the text of one rule finding may hold.
  private static final int MAX_TEXT = 200;

  private final CellPrediction prediction;
  private final Registry registry;
  private final Map<String, Physics> physics;
  private final SnapshotView view;
  private final SettingElements setting;
  private final Conditions conditions;
  private final Rules rules;
  private final Digests digests;
  private final SettingRefusals refusals;

  /// Findings about the cells planned from `prediction`'s world, with the conditions and rules the
  /// components declared. The digests are those of the site's elements, which an element answers a
  /// rule with. A rule that reads a required setting the site wrote no block for refuses its
  /// element in `refusals`.
  CellFindings(
      CellPrediction prediction,
      SettingElements setting,
      Conditions conditions,
      Rules rules,
      Digests digests,
      SettingRefusals refusals) {
    this.prediction = prediction;
    this.registry = prediction.registry();
    this.physics = prediction.physics();
    this.view = prediction.view();
    this.setting = setting;
    this.conditions = conditions;
    this.rules = rules;
    this.digests = digests;
    this.refusals = refusals;
  }

  /// The place of an element and the cells it leaves without support.
  private record Dependents(Place place, SortedSet<Position> cells) {}

  /// A finding of `AE5004` for each element with a write cell that is the support of a cell that is
  /// not a write cell of the plan, about those cells. The write cells are those of every element
  /// planned, and a cell is the support of another when the content the snapshot gives the other
  /// has its support there. A cell the snapshot gives no content has no support to lose here, and
  /// the apply checks it against the real world.
  List<Finding> unsupported(List<WriteCell> cells, List<Writer> writers) {
    SortedSet<Position> written = writtenAt(cells);
    var found = new TreeMap<String, Dependents>(CodePointOrder.INSTANCE);

    for (int i = 0; i < cells.size(); i++) {
      Position at = cells.get(i).at();
      Writer writer = writers.get(i);

      for (Registry.Direction toward : Registry.Direction.values()) {
        Position next = CellPrediction.step(at, toward);
        if (!written.contains(next) && supportedFrom(next, at)) {
          found
              .computeIfAbsent(writer.name(), _ -> new Dependents(writer.place(), new TreeSet<>()))
              .cells()
              .add(next);
        }
      }
    }

    var findings = new ArrayList<Finding>();
    found.forEach((name, dependents) ->
        findings.add(
            new Finding.Named(
                Code.PLAN_SUPPORT,
                Cause.UNWRITTEN_DEPENDENT,
                dependents.place(),
                name,
                cellsOf(dependents.cells()))));

    return findings;
  }

  /// Whether the content the snapshot gives the cell `at` has its support in the cell `support`.
  private boolean supportedFrom(Position at, Position support) {
    if (!view.knows(new Box(at, at))) {
      return false;
    }

    Content content = prediction.known(at);
    Registry.Family family = registry.blocks().get(content.block());
    if (family == null) {
      return false;
    }

    return family
        .traits()
        .supportOf(content.properties())
        .map(direction ->
            at.x() + direction.dx() == support.x()
                && at.y() + direction.dy() == support.y()
                && at.z() + direction.dz() == support.z())
        .orElse(false);
  }

  /// A finding of `AE5270` for each element with a write cell whose post the post rule cannot tell,
  /// or that the game can change as the plan writes near a cell the rule reads and the plan does
  /// not set, once for each cause. The write cells are those of every element planned, and each
  /// holds the post the rule tells, or the design's where it cannot.
  List<Finding> untoldPosts(List<WriteCell> cells, List<Writer> writers) {
    SortedSet<Position> written = writtenAt(cells);
    var found = new TreeMap<Cause, SortedMap<String, Place>>();

    for (int i = 0; i < cells.size(); i++) {
      WriteCell cell = cells.get(i);
      // Prediction changes properties, never the setter's block. A block without a post
      // needs no setter lookup, but its write still counts for the posts of other cells.
      if (!prediction.hasPost(cell.to().block())) {
        continue;
      }
      Position at = cell.at();
      Content set =
          setting
              .contentAt(at)
              .orElseThrow(() -> new EngineFault("write-cell-not-set", at.toString()));
      Writer writer = writers.get(i);
      CellPrediction.PostCheck check = prediction.postCheck(at, set, written);

      check
          .untold()
          .ifPresent(cause ->
              found
                  .computeIfAbsent(cause, _ -> new TreeMap<>(CodePointOrder.INSTANCE))
                  .putIfAbsent(writer.name(), writer.place()));

      if (check.unsettled()) {
        found
            .computeIfAbsent(Cause.UNSETTLED_NEIGHBOR, _ -> new TreeMap<>(CodePointOrder.INSTANCE))
            .putIfAbsent(writer.name(), writer.place());
      }
    }

    var findings = new ArrayList<Finding>();
    found.forEach((cause, named) ->
        named.forEach(
            (name, place) -> findings.add(new Finding.Named(Code.PLAN_POST, cause, place, name))));

    return findings;
  }

  /// The cells the plan writes, from the bottom up.
  private static SortedSet<Position> writtenAt(List<WriteCell> cells) {
    var written = new TreeSet<Position>(BOTTOM_UP);
    for (WriteCell cell : cells) {
      written.add(cell.at());
    }

    return written;
  }

  /// What the write cells change, and whose they are.
  ///
  /// @param after the content the plan writes, by cell
  /// @param owners the element that owns each cell the plan writes or confirms that has an owner
  /// @param setters the element that sets each cell the plan writes, whether or not it has an owner
  private record Change(
      SortedMap<Position, Content> after,
      SortedMap<Position, String> owners,
      SortedMap<Position, String> setters) {
    /// The changes of the round's writes and confirmations.
    static Change of(Round round) {
      var after = new TreeMap<Position, Content>(BOTTOM_UP);
      var owners = new TreeMap<Position, String>(BOTTOM_UP);
      var setters = new TreeMap<Position, String>(BOTTOM_UP);
      for (int i = 0; i < round.cells().size(); i++) {
        WriteCell cell = round.cells().get(i);
        after.put(cell.at(), cell.to());
        setters.put(cell.at(), round.writers().get(i).name());
        cell.owner().ifPresent(owner -> owners.put(cell.at(), owner.element()));
      }

      // An element that adopts a cell owns it, though the plan does not write it.
      for (ConfirmCell cell : round.confirms()) {
        owners.put(cell.at(), cell.owner().element());
      }

      return new Change(after, owners, setters);
    }
  }

  /// A component of blocks that floats once the plan is written and did not float whole before it.
  ///
  /// @param element the element its finding is placed at
  /// @param cells the component's cells
  /// @param others the cells of it that the plan neither writes for an element nor confirms and
  ///   that were held up before the plan: somebody else's, unless the ownership index says the
  ///   design's
  record Afloat(String element, NavigableSet<Position> cells, NavigableSet<Position> others) {}

  /// The components the plan leaves newly floating. The write cells are those of every element
  /// planned.
  List<Afloat> afloat(Round round) {
    if (round.cells().isEmpty()) {
      return List.of();
    }

    Change change = Change.of(round);
    Set<Position> written = change.after().keySet();
    FloatingComponents.World world = FloatingComponents.overlay(view, change.after());
    List<NavigableSet<Position>> components =
        FloatingComponents.newlyFloating(view::read, world, view.floorY(), written);

    var unowned = new TreeSet<Position>(BOTTOM_UP);
    components.forEach(unowned::addAll);
    unowned.removeAll(change.owners().keySet());
    NavigableSet<Position> heldUp =
        FloatingComponents.heldUp(view::read, view.floorY(), written, unowned);

    var found = new ArrayList<Afloat>();
    for (NavigableSet<Position> component : components) {
      String name =
          WorldFaults.engine(
              () -> FloatingComponents.attributedTo(component, change.owners(), change.setters()));
      var others = new TreeSet<Position>(BOTTOM_UP);
      component.stream().filter(heldUp::contains).forEach(others::add);
      found.add(new Afloat(name, component, others));
    }

    return found;
  }

  /// A finding for each floating component: `AE4090` when it holds a block that was held up and is
  /// not the design's, which lists those blocks, and `AE4091` when it holds none, which lists the
  /// component.
  ///
  /// @param components the components the plan leaves newly floating
  /// @param built the cells the ownership index says are the design's and the plan does not write
  /// @param places the place of each element, by name
  static List<Finding> floating(
      List<Afloat> components, Set<Position> built, Map<String, Place.Position> places) {
    var findings = new ArrayList<Finding>();
    for (Afloat component : components) {
      List<Position> foreign =
          component.others().stream().filter(at -> !built.contains(at)).toList();
      boolean own = foreign.isEmpty();
      findings.add(
          physical(
              own ? Code.PHYSICAL_FLOATING_BUILD : Code.PHYSICAL_COMPONENT,
              own ? Cause.BUILT_IN_AIR : Cause.NEWLY_FLOATING,
              places,
              component.element(),
              cellsOf(own ? component.cells() : foreign)));
    }

    return findings;
  }

  /// The findings of the physical rules that judge single blocks. A finding of `AE4160` for each
  /// element an unsupported falling cell is attributed to, and one of `AE4161` for each element a
  /// decaying leaf is attributed to. The write cells are those of every element planned.
  List<Finding> physical(Round round, Map<String, Place.Position> places) {
    if (round.cells().isEmpty()) {
      return List.of();
    }

    Change change = Change.of(round);
    var findings = new ArrayList<Finding>();
    FloatingComponents.World world = FloatingComponents.overlay(view, change.after());

    var evaluation = new PhysicsRules.Evaluation(physics, change.owners(), change.setters());
    WorldFaults.engine(() -> PhysicsRules.falling(world, registry, evaluation))
        .forEach((name, at) ->
            findings.add(
                physical(Code.PHYSICAL_FALLING, Cause.FALLING, places, name, cellsOf(at))));

    WorldFaults.engine(() -> PhysicsRules.decaying(view::read, world, evaluation))
        .forEach((name, at) ->
            findings.add(physical(Code.PHYSICAL_LEAF, Cause.DECAYING, places, name, cellsOf(at))));

    return findings;
  }

  /// The cells of a finding for the positions found, put in order, distinct and capped.
  private static FindingCells cellsOf(Collection<Position> found) {
    return FindingCells.of(
        found.stream().map(at -> new FindingCells.Cell(at.x(), at.y(), at.z())).toList());
  }

  /// A finding of a physical rule, placed at the element it is attributed to, about no cell.
  private static Finding physical(
      Code code, Cause cause, Map<String, Place.Position> places, String name) {
    return physical(code, cause, places, name, FindingCells.NONE);
  }

  /// A finding of a physical rule, placed at the element it is attributed to, about cells.
  private static Finding physical(
      Code code, Cause cause, Map<String, Place.Position> places, String name, FindingCells cells) {
    Place place = Objects.requireNonNull(places.get(name), "the place of " + name);

    return new Finding.Named(code, cause, place, name, cells);
  }

  /// The findings of the conditions the components declared: one of `AE4170` for each extension
  /// element with a seam cell that its seam conditions do not meet, and one of `AE4171` for each
  /// with a cell of a role that its support conditions do not meet. An element of a kind with a
  /// seam condition that sets a cell and has no seam cell gets one of `AE4172`, whatever the
  /// condition lists. The world is the one the plan writes, and an element that is held out of the
  /// plan sets no cell and gets none.
  ///
  /// @param elements the `cells` elements of the site
  /// @param lowered what the extension elements lowered to
  /// @param round the cells the elements planned to
  /// @param held the elements that are kept out of the plan
  /// @param places the place of each element, by name
  List<Finding> conditions(
      List<Site.Element> elements,
      List<Lowered> lowered,
      Round round,
      Set<String> held,
      Map<String, Place.Position> places) {
    if (conditions.seams().isEmpty() && conditions.supports().isEmpty()) {
      return List.of();
    }

    List<Lowered.Composed> composed = Lowered.composed(lowered);
    var world = new ConditionWorld(elementKinds(elements, composed), plannedWorld(round), held);
    var found = new EnumMap<ConditionFailure, SortedSet<String>>(ConditionFailure.class);
    for (Lowered.Composed element : composed) {
      if (!held.contains(element.element().name())) {
        checkConditions(element, world, found);
      }
    }

    var findings = new ArrayList<Finding>();
    found.forEach((failure, names) ->
        names.forEach(name -> findings.add(physical(failure.code, failure.cause, places, name))));
    return findings;
  }

  /// Conditions resolve ownership and content against the same composition pass.
  private record ConditionWorld(
      Map<String, String> kinds, FloatingComponents.World content, Set<String> held) {}

  /// The findings are emitted in this order, then by element name within each cause.
  private enum ConditionFailure {
    OPEN_SEAM(Code.PHYSICAL_SEAM, Cause.OPEN_SEAM),
    NO_SEAM(Code.PHYSICAL_MISSING_SEAM, Cause.NO_SEAM),
    UNMET_SUPPORT(Code.PHYSICAL_SUPPORT, Cause.UNMET_SUPPORT);

    private final Code code;
    private final Cause cause;

    ConditionFailure(Code code, Cause cause) {
      this.code = code;
      this.cause = cause;
    }
  }

  /// Seam ownership can name a kernel cells element as well as a composed extension element.
  private static Map<String, String> elementKinds(
      List<Site.Element> elements, List<Lowered.Composed> composed) {
    var kinds = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    elements.forEach(element -> kinds.put(element.name(), CELLS));
    composed.forEach(element -> kinds.put(element.element().name(), element.element().kind()));
    return kinds;
  }

  /// Evaluates every applicable declaration in order, even after a finding of that cause.
  private void checkConditions(
      Lowered.Composed element,
      ConditionWorld world,
      Map<ConditionFailure, SortedSet<String>> found) {
    String name = element.element().name();
    for (Conditions.Seam seam : conditions.seams()) {
      if (!element.isOfKind(seam.component(), seam.kind())) continue;
      seamFailure(seam, element, world).ifPresent(failure -> recordFailure(found, failure, name));
    }
    for (Conditions.Support support : conditions.supports()) {
      if (element.isOfKind(support.component(), support.kind())
          && !leans(support, element, world)) {
        recordFailure(found, ConditionFailure.UNMET_SUPPORT, name);
      }
    }
  }

  private static void recordFailure(
      Map<ConditionFailure, SortedSet<String>> found, ConditionFailure failure, String name) {
    found.computeIfAbsent(failure, _ -> new TreeSet<>(CodePointOrder.INSTANCE)).add(name);
  }

  /// An out-of-bounds seam is open even when there are no in-bounds seam cells.
  private Optional<ConditionFailure> seamFailure(
      Conditions.Seam seam, Lowered.Composed element, ConditionWorld world) {
    if (element.seamOutside()) return Optional.of(ConditionFailure.OPEN_SEAM);
    if (element.seams().isEmpty()) {
      // A condition with nothing to test passes, so an element that sets a cell is told.
      return element.cells().isEmpty() ? Optional.empty() : Optional.of(ConditionFailure.NO_SEAM);
    }
    return element.seams().stream().anyMatch(at -> !meets(seam, at, world))
        ? Optional.of(ConditionFailure.OPEN_SEAM)
        : Optional.empty();
  }

  /// Whether a seam cell meets the condition: an element of a listed kind owns it, or it holds a
  /// listed block in the world the plan writes.
  private boolean meets(Conditions.Seam seam, Position at, ConditionWorld world) {
    if (setting
        .ownerAfter(at, world.held())
        .map(owner -> world.kinds().get(owner.element()))
        .filter(kind -> seam.kinds().contains(kind))
        .isPresent()) {
      return true;
    }

    return world
        .content()
        .at(at)
        .filter(content -> seam.blocks().contains(content.block()))
        .isPresent();
  }

  /// Whether every cell of the condition's role that the element owns has its neighbor on the
  /// condition's side owned by the same element, holding a listed block, or, when the condition
  /// allows it, holding a block with a sturdy face toward the cell. A neighbor that nothing owns
  /// and the snapshot gives no content is none of those.
  private boolean leans(
      Conditions.Support support, Lowered.Composed element, ConditionWorld world) {
    String name = element.element().name();
    var face = new Connection.Neighbor.Sturdy(CellPrediction.opposite(support.side()));

    for (Position at : element.cells().keySet()) {
      if (setting
          .ownerAfter(at, world.held())
          .filter(own -> own.element().equals(name) && own.role().name().equals(support.role()))
          .isEmpty()) {
        continue;
      }

      Position next = CellPrediction.step(at, support.side());
      if (setting
          .ownerAfter(next, world.held())
          .filter(other -> other.element().equals(name))
          .isPresent()) {
        continue;
      }

      if (world
          .content()
          .at(next)
          .filter(content ->
              support.blocks().contains(content.block())
                  || (support.sturdy() && face.matches(content, registry)))
          .isEmpty()) {
        return false;
      }
    }

    return true;
  }

  /// Both conditions and rules read the writes of this pass over the captured snapshot.
  private FloatingComponents.World plannedWorld(Round round) {
    var after = new TreeMap<Position, Content>(BOTTOM_UP);
    round.cells().forEach(cell -> after.put(cell.at(), cell.to()));
    return FloatingComponents.overlay(view, after);
  }

  /// The findings of the rules the components registered: the plan calls each rule once for each
  /// lowered element of its kind that is in the plan and sets a cell, in place or not, elements in
  /// code point order of their names and then the element's rules in code point order of their
  /// names, and every text a rule returns is a finding of `AE4360` or `AE4361` at the element,
  /// about the cells of its problem when the rule is a `PositionedRule`. The world is the one the
  /// plan writes, as for the conditions. An element held out of the plan, and one that sets no
  /// cell, is not passed to a rule.
  ///
  /// @throws RuntimeException what a rule throws, unchanged
  /// @throws NullPointerException when a rule returns null or a list holding null
  /// @throws IllegalArgumentException when a text is longer than 200 code points or holds a line
  ///   break
  List<Finding> rules(
      List<Lowered> lowered, Round round, Set<String> held, Map<String, Place.Position> places) {
    if (rules.registered().isEmpty()) {
      return List.of();
    }

    FloatingComponents.World world = plannedWorld(round);

    // A rule's view is bounded by the cells the element sets, so an element that sets none has no
    // cell for the view to start from and every read of it would lie outside.
    var elements = new TreeMap<String, Lowered.Composed>(CodePointOrder.INSTANCE);
    for (Lowered.Composed element : Lowered.composed(lowered)) {
      if (!held.contains(element.element().name()) && !element.cells().isEmpty()) {
        elements.put(element.element().name(), element);
      }
    }

    var findings = new ArrayList<Finding>();
    for (Lowered.Composed element : elements.values()) {
      var declared = new TreeMap<String, Rules.Registered>(CodePointOrder.INSTANCE);
      for (Rules.Registered rule : rules.registered()) {
        if (element.isOfKind(rule.component(), rule.kind())) {
          declared.put(rule.name(), rule);
        }
      }

      for (Rules.Registered rule : declared.values()) {
        var given =
            ElementBlock.ofRule(
                element.element(),
                rule.members(),
                rule.reads(),
                digests,
                rules.data(),
                rules.settings().reads(element.element(), refusals),
                rule.presentation());
        WorldView seen =
            rule.finished()
                ? new ColumnView(world, element.cells().keySet(), rule.margin())
                : new RuleView(world, element.cells().keySet(), rule.margin());
        var place = Objects.requireNonNull(places.get(element.element().name()));
        String prefix = rule.component() + "/" + rule.name() + ": ";

        for (PositionedRule.Problem problem : problemsUnlessRefused(rule, given, seen, element)) {
          checkText(rule, problem.text());

          findings.add(
              new Finding.Named(
                  rule.finished() ? Code.RULE_FINISHED : Code.RULE_EXTENSION,
                  Cause.FAILED,
                  place,
                  prefix + problem.text(),
                  cellsOf(problem.positions())));
        }
        if (seen instanceof ColumnView columns && !columns.unknown().isEmpty()) {
          findings.add(
              new Finding.Named(
                  Code.RULE_FINISHED,
                  Cause.UNKNOWN_CONTENT,
                  place,
                  prefix + "the snapshot does not cover every cell read",
                  cellsOf(columns.unknown())));
        }
      }
    }

    return findings;
  }

  /// What a rule found in an element, or nothing when it read a required setting the site wrote no
  /// block for and let the exception of that read leave it. The read refused the element in
  /// `refusals`, so the call ends and the compile goes on. Any other exception ends the plan.
  private List<PositionedRule.Problem> problemsUnlessRefused(
      Rules.Registered rule, Element given, WorldView seen, Lowered.Composed element) {
    refusals.begin();
    try {
      return problems(rule, given, seen, element);
    } catch (IllegalStateException thrown) {
      if (refusals.threw(thrown)) {
        return List.of();
      }

      throw thrown;
    }
  }

  /// What a rule found in an element: the problems of a `PositionedRule`, and for any other rule
  /// each text it returned as a problem with no position.
  private static List<PositionedRule.Problem> problems(
      Rules.Registered rule, Element given, WorldView seen, Lowered.Composed element) {
    String name = element.element().name();

    if (rule.rule() instanceof PositionedRule positioned) {
      List<PositionedRule.Problem> problems =
          Objects.requireNonNull(
              positioned.problems(given, seen), () -> rule.name() + " gave null for " + name);
      return problems.stream()
          .map(problem -> Objects.requireNonNull(problem, rule.name() + " gave a null"))
          .map(problem -> readable(problem.text(), problem.positions()))
          .toList();
    }

    List<String> texts =
        Objects.requireNonNull(
            rule.rule().check(given, seen), () -> rule.name() + " gave null for " + name);
    var plain = new ArrayList<PositionedRule.Problem>();
    for (String text : texts) {
      plain.add(
          readable(
              Objects.requireNonNull(text, () -> rule.name() + " gave a null text"), List.of()));
    }

    return plain;
  }

  /// A problem with its text as a finding can write it.
  private static PositionedRule.Problem readable(String text, List<Position> positions) {
    return new PositionedRule.Problem(ScalarText.replaced(text), positions);
  }

  /// Checks that a rule's text is at most 200 code points with no line break.
  private static void checkText(Rules.Registered rule, String text) {
    if (text.codePointCount(0, text.length()) > MAX_TEXT) {
      throw new IllegalArgumentException(
          rule.name() + " gave a text longer than " + MAX_TEXT + " code points");
    }

    if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
      throw new IllegalArgumentException(rule.name() + " gave a text with a line break");
    }
  }
}
