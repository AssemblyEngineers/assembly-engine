package org.assemblyengine.engine.plan.lower;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.Lowered.Composed;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.engine.plan.lower.Elements.Given;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;
import org.assemblyengine.extension.api.read.Read.OfDigest;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.assemblyengine.extension.api.read.Read.OfFeature;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.jspecify.annotations.Nullable;

/// Calls extension lowerers and settles their forms into the cells each element sets. The resulting
/// [Lowered] values let the cell planner compose those cells without loading extension code.
///
/// Lowerers run when their publishers can supply the declared reads. Ordinary facets use candidate
/// geometry based on the stored snapshot. Composed facets use the composition of the `cells`
/// elements and the settled elements that read no composed facets. After lowering, [Settler] checks
/// whether the reads still agree with the final geometry and composition.
public final class Lowering {
  /// The values supplied when lowering one site.
  ///
  /// @param site the site to lower
  /// @param snapshot the snapshot against which to lower it, stored or tiled
  /// @param registry the stored registry dump
  /// @param data the bytes of the data files the site's members name
  /// @param payloads the default payloads of block pack families, by block id
  /// @param merges the merge rules of block pack families, by block id
  /// @param settings the settings an element hands its lowerer
  /// @param designSets the design-set paths of block pack families, by block id
  public record Inputs(
      Site site,
      SnapshotTiles snapshot,
      Registry registry,
      ElementData data,
      Map<String, String> payloads,
      Map<String, List<String>> merges,
      GroupSettings settings,
      Map<String, List<List<String>>> designSets) {
    /// Copies the maps.
    public Inputs {
      payloads = Map.copyOf(payloads);
      merges = Map.copyOf(merges);
      designSets = Map.copyOf(designSets);
    }

    /// Inputs of components that declared no design set.
    public Inputs(
        Site site,
        SnapshotTiles snapshot,
        Registry registry,
        Map<String, byte[]> data,
        Map<String, String> payloads,
        Map<String, List<String>> merges,
        GroupSettings settings) {
      this(site, snapshot, registry, ElementData.raw(data), payloads, merges, settings, Map.of());
    }

    /// Inputs of components that declared no group of settings and no design set.
    public Inputs(
        Site site,
        SnapshotTiles snapshot,
        Registry registry,
        Map<String, byte[]> data,
        Map<String, String> payloads,
        Map<String, List<String>> merges) {
      this(site, snapshot, registry, data, payloads, merges, GroupSettings.NONE);
    }
  }

  /// The composition visible to lowerers that read composed facets.
  ///
  /// @param composition the composition of the `cells` elements and the settled phase-1 elements
  /// @param settled the successful phase-1 results, including empty ones, by name
  private record PhaseOne(Composition composition, SortedMap<String, Composed> settled) {
    private PhaseOne {
      settled = Collections.unmodifiableSortedMap(new TreeMap<>(settled));
    }
  }

  private final LoweringContext context;
  private final Elements elements;
  private final Resolver resolver;
  private final Settler settler;

  /// Successful candidate resolutions for ordinary facet reads.
  private final SortedMap<String, Resolution> candidateOf = new TreeMap<>(CodePointOrder.INSTANCE);

  /// Completed candidate attempts that produced no usable resolution.
  private final SortedSet<String> candidateless = new TreeSet<>(CodePointOrder.INSTANCE);

  /// The composition used for phase 2, once phase 1 has settled.
  private @Nullable PhaseOne phaseOne;

  /// A lowering of a site against the stored snapshot and the registry dump the context holds.
  private Lowering(LoweringContext context) {
    this.context = context;
    this.elements = Elements.empty();
    this.resolver = new Resolver(context, elements);
    this.settler = new Settler(context, elements, resolver);
  }

  /// Lowers and settles the site's extension elements. Within each phase, the engine calls one
  /// lowerer at a time and selects the first ready element in code point order by name.
  ///
  /// A [LoweringRefusal] withholds only its element. A read through an omitted optional element
  /// member or a read of a required setting with no settings block also withholds the element. Once
  /// the engine records such a read, it discards the lowerer's return value or failure.
  ///
  /// @return the lowering result for each element, in code point order by name
  /// @throws RuntimeException an unchecked exception from a lowerer, propagated unchanged when no
  ///   read refused the element
  /// @throws Error an error from a lowerer, propagated unchanged when no read refused the element
  /// @throws UndeclaredThrowableException when a lowerer throws a checked exception other than
  ///   [LoweringRefusal] and no read refused the element
  /// @throws NullPointerException when a lowerer returns null, a form list contains null, or a part
  ///   map contains a null key or value, and no read refused the element
  public static List<Lowered> lower(List<Registration> registrations, Inputs inputs) {
    return lower(registrations, inputs, Map.of());
  }

  /// Lowers with the elements whose solved data failed validation withheld.
  public static List<Lowered> lower(
      List<Registration> registrations, Inputs inputs, Map<String, Cause> solvedData) {
    var byKind = new TreeMap<String, SortedMap<String, Registration>>(CodePointOrder.INSTANCE);

    for (Registration registration : registrations) {
      byKind
          .computeIfAbsent(registration.component(), _ -> new TreeMap<>(CodePointOrder.INSTANCE))
          .put(registration.name(), registration);
    }

    var context = LoweringContext.of(inputs);
    var lowering = new Lowering(context);
    lowering.elements.solvedData().putAll(solvedData);
    // The site gives its extension elements in code point order of their names.
    for (Site.Extension extension : inputs.site().extensions()) {
      Registration registration =
          byKind
              .getOrDefault(extension.component(), Collections.emptySortedMap())
              .get(extension.kind());
      if (registration == null) {
        throw new EngineFault(
            "bound-kind-is-registered",
            extension.component() + " registered no " + extension.kind());
      }

      lowering.elements.bound().put(extension.name(), new Bound(extension, registration));
    }

    lowering.lowerReady();
    return lowering.settler.resolved();
  }

  /// Finds each element with an unknown read, then calls the lowerer of the first ready element in
  /// code point order until none is ready.
  private void lowerReady() {
    var unlowered = new TreeSet<String>(CodePointOrder.INSTANCE);
    elements
        .bound()
        .forEach((name, element) -> {
          Optional<String> unreadable = unreadable(element, elements.bound());
          if (unreadable.isPresent()) {
            elements.unknownRead().put(name, unreadable.get());
          } else if (!elements.solvedData().containsKey(name)) {
            unlowered.add(name);
          }
        });

    lowerPhase(unlowered, LoweringPhase.INITIAL);

    // Freeze the first phase's composition before any composed facet readers run.
    if (elements.bound().values().stream().anyMatch(Bound::composes)) {
      phaseOne = settlePhaseOne();
      lowerPhase(unlowered, LoweringPhase.COMPOSING);
    }
  }

  /// Calls the lowerer of the first ready element of the phase in code point order until none is
  /// ready.
  ///
  /// @param phase which elements to lower
  private void lowerPhase(SortedSet<String> unlowered, LoweringPhase phase) {
    for (Optional<String> next = firstReady(unlowered, phase);
        next.isPresent();
        next = firstReady(unlowered, phase)) {
      unlowered.remove(next.get());
      lowerOne(elements.bound(next.get()));
    }
  }

  /// Resolves the elements lowered so far, which are the phase-1 elements, and composes the cells
  /// they and the `cells` elements set.
  private PhaseOne settlePhaseOne() {
    var settled = new TreeMap<String, Composed>(CodePointOrder.INSTANCE);

    for (Composed element : Lowered.composed(settler.resolved())) {
      settled.put(element.element().name(), element);
    }

    Composition composition =
        Composition.of(
            context.registry(),
            context.payloads(),
            context.merges(),
            context.cellsElements(),
            List.copyOf(settled.values()),
            context.partPayloads());

    return new PhaseOne(composition, settled);
  }

  /// The stage of lowering, selected by whether elements read composed facets.
  private enum LoweringPhase {
    INITIAL,
    COMPOSING
  }

  /// The first element in code point order of those given that is in the phase and is ready.
  private Optional<String> firstReady(SortedSet<String> unlowered, LoweringPhase phase) {
    return unlowered.stream()
        .filter(name ->
            elements.bound(name).composes() == (phase == LoweringPhase.COMPOSING)
                && ready(elements.bound(name)))
        .findFirst();
  }

  /// The findings of a bound site's extension elements with a read whose publisher cannot be read,
  /// in code point order of their names. It needs no stored file and calls no lowerer, so an editor
  /// can run it before a world is selected; lowering gives these elements `unknown_read` by the
  /// same test.
  public static List<Finding> unknownReads(Site site, List<Registration> registrations) {
    var registered = new TreeMap<String, Registration>(CodePointOrder.INSTANCE);
    registrations.forEach(registration ->
        registered.put(registration.component() + " " + registration.name(), registration));

    var bound = new TreeMap<String, Bound>(CodePointOrder.INSTANCE);
    for (Site.Extension extension : site.extensions()) {
      Registration registration = registered.get(extension.component() + " " + extension.kind());
      if (registration == null) {
        throw new EngineFault(
            "bound-kind-is-registered",
            extension.component() + " registered no " + extension.kind());
      }
      bound.put(extension.name(), new Bound(extension, registration));
    }

    return bound.values().stream()
        .<Finding>mapMulti((element, findings) ->
            unreadable(element, bound)
                .ifPresent(reason ->
                    findings.accept(
                        Finding.Named.unknownRead(
                            element.extension().place(), element.extension().name(), reason))))
        .toList();
  }

  /// What the finding says of the first read of the element that goes through a name that is no
  /// extension element, or for a feature through the name of one whose kind does not declare it.
  /// Nothing when every read can be read. One such name is enough whatever the others are.
  private static Optional<String> unreadable(Bound element, Map<String, Bound> bound) {
    for (Read read : element.reads()) {
      for (String name : element.publishers(read)) {
        Bound publisher = bound.get(name);
        if (publisher == null) {
          return Optional.of(
              "no extension element is named " + name + ", so correct the name or declare it");
        }

        if (read instanceof OfFeature feature
            && publisher.registration().features().stream()
                .noneMatch(declared -> declared.name().equals(feature.feature()))) {
          return Optional.of(
              name
                  + " publishes no feature "
                  + feature.feature().text()
                  + ", so name an element of a kind that does");
        }
      }
    }

    return Optional.empty();
  }

  /// Checks readiness by read kind. Features and digests require accepted lowerer output. Ordinary
  /// facets require a candidate without any causes. Composed facets require a settled phase-1
  /// publisher in the composition.
  private boolean ready(Bound element) {
    for (Read read : element.reads()) {
      for (String publisher : element.publishers(read)) {
        boolean available =
            switch (read) {
              case OfFeature _, OfDigest _ -> {
                Given lowered = elements.given().get(publisher);
                yield lowered != null && lowered.forms().isPresent();
              }
              case OfFacet _ ->
                  made(publisher, new TreeSet<>()) && candidate(publisher).isPresent();
              case OfComposedFacet _ ->
                  phaseOne != null && phaseOne.settled().containsKey(publisher);
            };

        if (!available) {
          return false;
        }
      }
    }

    return true;
  }

  /// Attempts a candidate resolution using the stored snapshot and the candidates of named
  /// dependencies. Returns true once the attempt has a result, including a known failure. Pending
  /// lowerers and cycles among named dependencies leave the attempt incomplete.
  ///
  /// @param visiting the elements whose candidates are being made, which this one waits on
  private boolean made(String name, SortedSet<String> visiting) {
    if (candidateOf.containsKey(name) || candidateless.contains(name)) {
      return true;
    }

    Given lowered = elements.given().get(name);
    if (lowered == null || !visiting.add(name)) {
      return false;
    }

    try {
      Optional<Resolution> made = Optional.empty();
      if (lowered.forms().isPresent()) {
        SortedSet<String> names = elements.named(name, lowered.forms().get());
        var named = new TreeMap<String, Resolution>(CodePointOrder.INSTANCE);

        for (String other : names) {
          if (!made(other, visiting)) {
            return false;
          }
          candidate(other).ifPresent(found -> named.put(other, found));
        }

        if (named.keySet().containsAll(names)) {
          Resolution resolution =
              resolver.resolution(name, lowered.forms().get(), named, context::stored);
          made = resolution.causes().isEmpty() ? Optional.of(resolution) : Optional.empty();
        }
      }

      made.ifPresentOrElse(found -> candidateOf.put(name, found), () -> candidateless.add(name));
      return true;
    } finally {
      visiting.remove(name);
    }
  }

  /// Returns the usable resolution from a completed candidate attempt, if any.
  private Optional<Resolution> candidate(String name) {
    if (candidateless.contains(name)) {
      return Optional.empty();
    }

    return Optional.of(Objects.requireNonNull(candidateOf.get(name), "the candidate is made"));
  }

  /// Calls the lowerer of a ready element with the features and facets it reads, and checks the
  /// forms it gives.
  private void lowerOne(Bound element) {
    ElementBlock block = readBlock(element);

    if (element.registration().isPartKind()) {
      lowerParts(element, block);
    } else {
      lowerForms(element, block);
    }
  }

  /// Saves both kinds of facet for settlement to compare later. Default and inherited values are
  /// resolved when the lowerer calls the corresponding accessor. Explicit values take precedence.
  private ElementBlock readBlock(Bound element) {
    Registration registration = element.registration();
    var features = new LinkedHashMap<OfFeature, List<Value>>();
    var facets = new LinkedHashMap<OfFacet, List<SortedMap<Position, SetCell>>>();
    var composed = new LinkedHashMap<OfComposedFacet, List<SortedMap<Position, SetCell>>>();

    // A read is given one value for each name of its member, in the order the design wrote them.
    for (Read read : element.reads()) {
      List<String> publishers = element.publishers(read);
      switch (read) {
        case OfFeature feature ->
            features.put(
                feature,
                publishers.stream()
                    .map(publisher ->
                        published(
                            Objects.requireNonNull(
                                elements.given().get(publisher), "a ready read's publisher"),
                            feature.feature().text()))
                    .toList());
        case OfFacet facet ->
            facets.put(
                facet,
                publishers.stream()
                    .map(publisher ->
                        context.under(
                            candidate(publisher).orElseThrow().readCells(), facet.role().text()))
                    .toList());
        case OfComposedFacet facet ->
            composed.put(
                facet,
                publishers.stream()
                    .map(publisher -> awarded(publisher, facet.role().text()))
                    .toList());
        // A digest is a function of the model alone, so there is nothing to note.
        case OfDigest _ -> {}
      }
    }

    String name = element.extension().name();
    var log = new ReadLog();
    elements.facetsGiven().put(name, facets);
    elements.logs().put(name, log);
    if (!composed.isEmpty()) {
      elements.composedGiven().put(name, composed);
    }

    var declared = new ElementBlock.Reads(registration.reads(), features, facets, composed, log);
    return new ElementBlock(
        element.extension(),
        registration.members(),
        declared,
        context.data(),
        context.digests(),
        context.settings().reads(element.extension(), new SettingRefusals(), log),
        registration.presentation().members());
  }

  /// Saves validated parts for the resolver to stamp at the host's slot points. A present, empty
  /// form list records success so the part element can participate in settlement.
  private void lowerParts(Bound element, ElementBlock block) {
    Registration registration = element.registration();
    String name = element.extension().name();

    Attempt<Map<Position, Part>> attempt = parts(registration, block);
    Optional<Cause> breach =
        attempt
            .given()
            .flatMap(map ->
                LoweringChecks.breach(map.values(), registration.roles(), context.partPayloads()));
    Optional<Map<Position, Part>> kept = attempt.given().filter(_ -> breach.isEmpty());

    kept.ifPresent(map -> elements.partsGiven().put(name, map));
    elements
        .given()
        .put(
            name,
            new Given(
                element.extension(),
                kept.map(_ -> List.of()),
                attempt.solveCause(element).or(() -> breach),
                attempt.refusal(),
                block.reads().log().setting()));
  }

  /// Calls the lowerer of an element of any other kind and checks the forms it gives.
  private void lowerForms(Bound element, ElementBlock block) {
    Registration registration = element.registration();
    String name = element.extension().name();

    Attempt<List<Form>> attempt = forms(registration, block);
    Optional<Cause> breach =
        attempt
            .given()
            .flatMap(forms ->
                LoweringChecks.breach(
                    forms, registration.roles(), registration.features(), context.partPayloads()));

    elements
        .given()
        .put(
            name,
            new Given(
                element.extension(),
                attempt.given().filter(_ -> breach.isEmpty()),
                attempt.solveCause(element).or(() -> breach),
                attempt.refusal(),
                block.reads().log().setting()));
  }

  /// Returns the cells the phase-1 composition awards to the publisher under the requested role.
  private SortedMap<Position, SetCell> awarded(String publisher, String role) {
    PhaseOne first = phaseOne;
    if (first == null) {
      throw new IllegalStateException("Composed facet reads require settled phase one");
    }

    return first
        .composition()
        .awarded(
            Objects.requireNonNull(
                first.settled().get(publisher), "a ready read's publisher set cells"),
            role);
  }

  /// Returns the feature value whose presence and uniqueness were checked before the read.
  private static Value published(Given publisher, String feature) {
    for (Form form : publisher.forms().orElseThrow()) {
      if (form instanceof Form.Feature published && published.name().text().equals(feature)) {
        return published.value();
      }
    }

    throw new EngineFault("read-feature-is-published", feature + " was not published");
  }

  /// A lowerer's result before validation, or its refusal.
  ///
  /// @param given the result, empty after a refusal
  /// @param refusal the message of a [LoweringRefusal], empty after success or a silent refusal
  private record Attempt<T>(Optional<T> given, String refusal) {
    static <T> Attempt<T> gave(T value) {
      return new Attempt<>(Optional.of(value), "");
    }

    static <T> Attempt<T> refused(LoweringRefusal refusal) {
      return new Attempt<>(
          Optional.empty(), ScalarText.replaced(Objects.toString(refusal.getMessage(), "")));
    }

    /// The first refused read is already recorded. Settlement uses it to assign `missing_setting`
    /// or `dependency`, subject to prerequisite and facet checks.
    static <T> Attempt<T> readRefused() {
      return new Attempt<>(Optional.empty(), "");
    }

    /// Recognizes `stale_solution` as a solved-data cause only when the element has a solved
    /// payload, and `missing_solution` only when it lacks one. Other refusals keep their message.
    Optional<Cause> solveCause(Bound element) {
      if (refusal.equals("stale_solution") && element.hasSolvedData()) {
        return Optional.of(Cause.STALE);
      }
      return refusal.equals("missing_solution") && element.lacksSolvedData()
          ? Optional.of(Cause.ABSENT)
          : Optional.empty();
    }
  }

  /// The forms the kind's lowerer gives the element, or the message it refused the element with.
  private static Attempt<List<Form>> forms(Registration registration, ElementBlock element) {
    Attempt<List<Form>> attempt = attempt(element, () -> registration.lower(element));
    return new Attempt<>(attempt.given().map(Lowering::readable), attempt.refusal());
  }

  /// The forms with each span's label as a finding can write it, taken over here so that labels are
  /// grouped and ordered as the person reads them.
  private static List<Form> readable(List<Form> forms) {
    return forms.stream()
        .map(form ->
            form instanceof Form.Span span
                ? new Form.Span(span.box(), ScalarText.replaced(span.label()))
                : form)
        .toList();
  }

  /// The parts the part kind's part lowerer gives the element, or the message it refused the
  /// element with.
  private static Attempt<Map<Position, Part>> parts(
      Registration registration, ElementBlock element) {
    return attempt(element, () -> registration.parts(element));
  }

  /// Gives a recorded read refusal precedence over every outcome of the lowerer call. Even if the
  /// lowerer catches the read exception and returns forms, settlement still refuses the element.
  private static <T> Attempt<T> attempt(ElementBlock element, Callable<T> call) {
    // Run on this thread and capture any throwable so the read log can be checked first.
    var task = new FutureTask<>(call);
    task.run();

    boolean refusedByRead = element.reads().log().refused();
    try {
      T given = task.get();
      return refusedByRead ? Attempt.readRefused() : Attempt.gave(given);
    } catch (ExecutionException failed) {
      return refusedByRead
          ? Attempt.readRefused()
          : failure(Objects.requireNonNull(failed.getCause(), "a failed task has a cause"));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new EngineFault(
          "lowerer-task-is-done", "the call of a lowerer was still running", interrupted);
    }
  }

  /// Handles failures of calls with no recorded read refusal. [LoweringRefusal] affects only the
  /// element. The component proxy wraps other checked exceptions, so an unwrapped checked exception
  /// indicates an engine invariant failed.
  private static <T> Attempt<T> failure(Throwable thrown) {
    return switch (thrown) {
      case LoweringRefusal refusal -> Attempt.refused(refusal);
      case RuntimeException unchecked -> throw unchecked;
      case Error error -> throw error;
      default ->
          throw new EngineFault("lowerer-throws-what-it-declares", thrown.toString(), thrown);
    };
  }
}
