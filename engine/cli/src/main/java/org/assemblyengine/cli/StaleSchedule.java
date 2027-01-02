package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.StaleOrder;
import org.jspecify.annotations.Nullable;

/// What a run of every pending solve settles before its first job: which elements it solves, in
/// what order, with which solvers, and what makes it refuse. The command that runs them and the
/// request that lists them both ask here, so that the two cannot differ.
final class StaleSchedule {
  private static final String COMPONENT = "component";
  private static final String NAME = "name";

  private StaleSchedule() {}

  /// A solver the site's components register, with the kinds it lists.
  record Offered(String component, String name, Set<String> kinds) {}

  /// The solvers of a captured generation and the elements declared in its locked libraries.
  ///
  /// @param unloaded the findings of the parts that kept every solver from loading
  record Listing(List<Offered> solvers, Set<String> locked, List<Finding> unloaded) {
    /// Lists a captured generation whose parts are registered.
    static Listing of(WorkerSolve.Capture capture) {
      var uses = capture.binding().facts().load().orElseThrow().uses();
      var solvers = new ArrayList<Offered>();
      capture
          .catalog()
          .ifPresent(catalog ->
              catalog.solvers().stream()
                  .filter(solver -> uses.contains(solver.component()))
                  .forEach(solver -> {
                    var kinds = new TreeSet<String>(CodePointOrder.INSTANCE);
                    solver.declaration().kinds().forEach(kind -> kinds.add(kind.text()));
                    String name = solver.declaration().name().text();
                    solvers.add(new Offered(solver.component(), name, kinds));
                  }));

      var libraries = capture.binding().metadata().orElseThrow().libraries().keySet();
      var locked = new TreeSet<String>(CodePointOrder.INSTANCE);
      capture.binding().facts().elements().stream()
          .filter(element ->
              libraries.stream().anyMatch(root -> element.start().path().startsWith(root + "/")))
          .forEach(element -> locked.add(element.name()));
      return new Listing(solvers, locked, capture.unloaded());
    }

    /// The members of the message a standalone worker gives the listing to its owner in.
    Map<String, JsonValue> message() {
      var offered = new ArrayList<JsonValue>();
      for (Offered solver : solvers) {
        offered.add(
            new JsonObject(
                Map.of(
                    COMPONENT,
                    new JsonString(solver.component()),
                    NAME,
                    new JsonString(solver.name()),
                    "kinds",
                    strings(solver.kinds()))));
      }
      return Map.of(
          "solvers",
          new JsonArray(offered),
          "locked",
          strings(locked),
          "unloaded",
          UnloadedParts.message(unloaded));
    }

    /// Reads [#message]; empty when the worker sent something else instead.
    static Optional<Listing> read(JsonObject reply) {
      if (!(reply.members().get("solvers") instanceof JsonArray solvers)) return Optional.empty();

      var offered = new ArrayList<Offered>();
      for (JsonValue value : solvers.elements()) {
        var members = ((JsonObject) value).members();
        offered.add(
            new Offered(
                text(members.get(COMPONENT)),
                text(members.get(NAME)),
                texts(members.get("kinds"))));
      }
      var unloaded = (JsonArray) Objects.requireNonNull(reply.members().get("unloaded"));
      return Optional.of(
          new Listing(offered, texts(reply.members().get("locked")), UnloadedParts.read(unloaded)));
    }

    /// The solvers that list the kind, of which exactly one must, for a run to solve it.
    List<Offered> matching(String kind) {
      return solvers.stream().filter(solver -> solver.kinds().contains(kind)).toList();
    }

    private static JsonArray strings(Set<String> values) {
      return new JsonArray(values.stream().<JsonValue>map(JsonString::new).toList());
    }

    private static String text(@Nullable JsonValue value) {
      return ((JsonString) Objects.requireNonNull(value)).value();
    }

    /// The strings of an array the message holds, in code point order.
    private static Set<String> texts(@Nullable JsonValue array) {
      var texts = new TreeSet<String>(CodePointOrder.INSTANCE);
      ((JsonArray) Objects.requireNonNull(array))
          .elements()
          .forEach(value -> texts.add(text(value)));
      return texts;
    }
  }

  /// An element to solve with the component and solver that solve it.
  record Step(String element, Offered solver) {}

  /// The elements to solve, in the order to solve them, and the findings the compile alone refuses
  /// the run with.
  ///
  /// @param elements empty when nothing is pending, or when a loop of digest reads leaves no order
  /// @param refused empty when the compile does not stop the run
  record Order(List<String> elements, List<Finding> refused) {}

  /// A command that solves one element alone with a solver that lists its kind, and what it does.
  /// It is a step of the finding that refuses a run because it cannot choose.
  record Alone(String text, String command) {}

  /// The steps of a run, or what keeps it from its first job.
  ///
  /// @param refused the first refusal of an element, or every finding of the parts when they cannot
  ///   be loaded, and empty when the run can start
  /// @param alone the commands of an `ambiguous_solver` refusal, empty for every other
  record Selection(List<Step> steps, List<Finding> refused, List<Alone> alone) {}

  /// Orders the pending elements of a bound design.
  ///
  /// @param blocking the compile's findings that are errors or wait for a solve, in its order
  static Order order(
      List<Finding> blocking, List<EditorResult.Element> elements, EditorResult.Metadata metadata) {
    var graph = StaleOrder.of(elements, metadata);
    return order(blocking, elements, metadata, graph);
  }

  /// The published value graph includes saved observations in addition to digest dependencies.
  static Order order(
      List<Finding> blocking,
      List<EditorResult.Element> elements,
      EditorResult.Metadata metadata,
      StaleOrder graph) {
    var loops = graph.loops();
    if (!loops.isEmpty()) {
      var refused = new ArrayList<>(blocking);
      for (var loop : loops) refused.add(named(Cause.CYCLE, String.join(", ", loop)));
      return new Order(List.of(), refused);
    }

    boolean errors =
        blocking.stream()
            .anyMatch(finding -> !finding.pending() && !SolveAdmission.stopsOnlyThePlan(finding));
    return new Order(
        graph.order(toSolve(blocking, elements, metadata)), errors ? blocking : List.of());
  }

  /// Picks the solver of each element in order, stopping at the first refusal the table of the
  /// contract gives. It reads the solver stores and changes nothing.
  ///
  /// @param authoring the capture of the compile, which holds the stored files a command selects
  static Selection select(
      Path site,
      List<EditorResult.Element> elements,
      List<String> order,
      Listing listing,
      EditorResult.AuthoringCapture authoring)
      throws IOException {
    // With no part loaded every element would lack a solver, which names neither cause nor part.
    if (!listing.unloaded().isEmpty()) {
      return new Selection(List.of(), listing.unloaded(), List.of());
    }
    var kinds = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    elements.forEach(element -> kinds.put(element.name(), element.kind()));
    var stores = new TreeMap<String, List<Finding>>(CodePointOrder.INSTANCE);
    var steps = new ArrayList<Step>();

    for (String element : order) {
      var matching = listing.matching(Objects.requireNonNull(kinds.get(element)));
      if (matching.isEmpty()) return refused(named(Cause.NO_SOLVER, element));
      if (matching.size() > 1) {
        var alone =
            listing.locked().contains(element)
                ? List.<Alone>of()
                : alone(steps, element, matching, authoring);
        return new Selection(List.of(), List.of(named(Cause.AMBIGUOUS_SOLVER, element)), alone);
      }
      if (listing.locked().contains(element)) return refused(solve(Cause.LOCKED_LIBRARY, element));

      var component = matching.getFirst().component();
      if (!stores.containsKey(component)) {
        stores.put(component, SolverStore.admission(site, component, elements).stream().toList());
      }
      var store = Objects.requireNonNull(stores.get(component));
      if (!store.isEmpty()) return refused(store.getFirst());
      steps.add(new Step(element, matching.getFirst()));
    }
    return new Selection(steps, List.of(), List.of());
  }

  /// The commands that get past a choice of solver: one for each element the run had picked a
  /// solver for, in its order, and then one for each solver of the ambiguous element, by component
  /// and then name. The earlier ones come first because the element cannot be solved for good while
  /// one it reads is pending. A run reaches a choice of solver only after its compile lowered the
  /// site, so both stored files were selected, and a command that did not select them would lower
  /// nothing.
  private static List<Alone> alone(
      List<Step> earlier,
      String element,
      List<Offered> matching,
      EditorResult.AuthoringCapture authoring) {
    var constraints = authoring.constraints().orElseThrow();
    var world = (EditorResult.WorldSelection.Selected) constraints.world().orElseThrow();
    var registry = (EditorResult.RegistrySelection.Selected) constraints.registry().orElseThrow();
    String stored =
        " --snapshot " + digest(world.path()) + " --registry " + digest(registry.path());

    var first = earlier.stream().map(step -> command(step, " first.", stored));
    var choices =
        matching.stream()
            .sorted(
                Comparator.comparing(Offered::component, CodePointOrder.INSTANCE)
                    .thenComparing(Offered::name, CodePointOrder.INSTANCE))
            .map(solver -> command(new Step(element, solver), ".", stored));
    return Stream.concat(first, choices).toList();
  }

  /// The command that runs one step on its element alone, with the text that says what it does.
  private static Alone command(Step step, String end, String stored) {
    String element = step.element();
    var solver = step.solver();
    return new Alone(
        "Solve " + element + " with " + solver.name() + " of " + solver.component() + end,
        "ae solve "
            + element
            + " --component "
            + solver.component()
            + " --solver "
            + solver.name()
            + stored);
  }

  /// The digest a stored file is named by.
  private static String digest(String path) {
    return path.substring(path.lastIndexOf('/') + 1, path.lastIndexOf('.'));
  }

  /// A refusal of one element's job.
  static Finding solve(Cause cause, String element) {
    return new Finding.Named(Code.SOLVE, cause, Place.NONE, element);
  }

  private static Selection refused(Finding finding) {
    return new Selection(List.of(), List.of(finding), List.of());
  }

  /// The elements the compile reports as pending whose kind declares a solved member, in code point
  /// order.
  static Set<String> toSolve(
      List<Finding> blocking, List<EditorResult.Element> elements, EditorResult.Metadata metadata) {
    var solvable = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (var element : elements) {
      boolean solved =
          metadata.kinds().stream()
              .filter(kind -> kind.component().equals(element.component()))
              .filter(kind -> kind.name().equals(element.kind()))
              .anyMatch(kind -> kind.solved().filter(members -> !members.isEmpty()).isPresent());
      if (solved) solvable.add(element.name());
    }

    var pending = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Finding finding : blocking) {
      if (finding.pending()
          && finding instanceof Finding.Named named
          && solvable.contains(named.name())) pending.add(named.name());
    }
    return pending;
  }

  static Finding named(Cause cause, String name) {
    return new Finding.Named(Code.STALE_SOLVE, cause, Place.NONE, name);
  }
}
