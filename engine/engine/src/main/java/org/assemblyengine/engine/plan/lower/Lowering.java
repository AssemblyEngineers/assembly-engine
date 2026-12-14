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
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.Composition;
import org.assemblyengine.engine.plan.core.ElementBlock;
import org.assemblyengine.engine.plan.core.ElementData;
import org.assemblyengine.engine.plan.core.GroupSettings;
import org.assemblyengine.engine.plan.core.Lowered;
import org.assemblyengine.engine.plan.core.Lowered.Composed;
import org.assemblyengine.engine.plan.core.Lowered.SetCell;
import org.assemblyengine.engine.plan.core.ReadLog;
import org.assemblyengine.engine.plan.core.SettingRefusals;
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

/// Lowers each extension element of a site through its kind's lowerer, finds the dependencies its
/// anchors give it, and resolves the elements in dependency order into the cells each sets.
///
/// Only the cells inside the site's bounds are visited. A form that reaches past them marks the
/// element as outside, which is all the plan needs of it, so a box as large as a
/// [org.assemblyengine.extension.api.space.Box] can hold costs no more than the bounds. What it
/// gives is [Lowered], which names no component code.
///
/// The work runs in two stages. `lowerReady` calls each element's lowerer once the elements it
/// reads are ready, checking the forms with [LoweringChecks]. The [Settler] then turns the forms
/// into cells in dependency order, through the [Resolver], and fails the elements that cannot
/// settle.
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

  /// The phase-1 elements, lowered and resolved, and how the cells they set compose, which a
  /// composed facet read is given from.
  ///
  /// @param composition the composition of the `cells` elements and the settled phase-1 elements
  /// @param settled the phase-1 elements that set cells, by name
  private record PhaseOne(Composition composition, SortedMap<String, Composed> settled) {
    private PhaseOne {
      settled = Collections.unmodifiableSortedMap(new TreeMap<>(settled));
    }
  }

  private final LoweringContext context;
  private final Elements elements;
  private final Resolver resolver;
  private final Settler settler;

  /// The candidate resolution of each lowered element whose candidate is made and has no cause of
  /// `AE3003`.
  private final SortedMap<String, Resolution> candidateOf = new TreeMap<>(CodePointOrder.INSTANCE);

  /// The elements whose candidate is made and is none: each has a cause of `AE3003`, or cannot be
  /// made from the elements it names.
  private final SortedSet<String> candidateless = new TreeSet<>(CodePointOrder.INSTANCE);

  /// The composition of the phase-1 elements once they are lowered and resolved, null before.
  private @Nullable PhaseOne phaseOne;

  /// A lowering of a site against the stored snapshot and the registry dump the context holds.
  private Lowering(LoweringContext context) {
    this.context = context;
    this.elements = Elements.empty();
    this.resolver = new Resolver(context, elements);
    this.settler = new Settler(context, elements, resolver);
  }

  /// Lowers the extension elements of the site, one at a time, each the first ready element in code
  /// point order of their names, through the lowerer of its kind among the registrations, then
  /// resolves each against the stored snapshot and the registry dump. The inputs hold the site's
  /// data files and the block pack data composed facet reads use.
  ///
  /// @return what each element lowered to, in code point order of their names
  /// @throws RuntimeException what a lowerer throws unchecked, unchanged, unless it read through an
  ///   optional element member the design left out or read a required setting the site wrote no
  ///   block for, which refuses the element and ends nothing
  /// @throws UndeclaredThrowableException around a checked exception a lowerer throws that is not a
  ///   `LoweringRefusal`
  /// @throws NullPointerException when a lowerer returns null or a list holding null, or a part
  ///   lowerer returns null or a map holding a null key or value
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
          if (unknown(element)) {
            elements.unknownRead().add(name);
          } else if (!elements.solvedData().containsKey(name)) {
            unlowered.add(name);
          }
        });

    lowerPhase(unlowered, LoweringPhase.INITIAL);

    // An element that reads a composed facet is in phase 2: it is lowered once every element that
    // reads none has been, and the composition of those can be made.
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

  /// Whether a read of the element has no publisher, or reads a feature its publisher's kind does
  /// not declare.
  private boolean unknown(Bound element) {
    return unknown(element, elements.bound());
  }

  /// The extension elements of a bound site with a read whose publisher cannot be read, in code
  /// point order of their names. It needs no stored file and calls no lowerer, so an editor can run
  /// it before a world is selected; lowering gives these elements `unknown_read` by the same test.
  public static List<Site.Extension> unknownReads(Site site, List<Registration> registrations) {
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
        .filter(element -> unknown(element, bound))
        .map(Bound::extension)
        .toList();
  }

  /// Whether a read of the element goes through a name that is no extension element, or for a
  /// feature through the name of one whose kind does not declare it. One such name is enough
  /// whatever the others are.
  private static boolean unknown(Bound element, Map<String, Bound> bound) {
    for (Read read : element.reads()) {
      for (String name : element.publishers(read)) {
        Bound publisher = bound.get(name);
        if (publisher == null) {
          return true;
        }

        if (read instanceof OfFeature feature
            && publisher.registration().features().stream()
                .noneMatch(declared -> declared.name().equals(feature.feature()))) {
          return true;
        }
      }
    }

    return false;
  }

  /// Whether each feature the element reads is of publishers whose lowerers gave forms, each digest
  /// of publishers too, each facet it reads of ones with a candidate resolution without a cause,
  /// and each composed facet of phase-1 elements that set cells once phase 1 was resolved.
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

  /// Makes the candidate resolution of an element when it can be made and is not yet, and gives
  /// whether it is made. A candidate reads the stored snapshot alone and takes a named anchor's
  /// position from the candidate of the element it names, so it cannot be made while the element,
  /// or one it names directly or through others, is not lowered or is in a cycle of named anchors.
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

  /// The candidate resolution of an element whose candidate is made: present when it has no cause
  /// of `AE3003`, and empty when it has one or names an element whose candidate has one.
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

  /// The element as its lowerer sees it: the features and facets it reads of its publishers, which
  /// are noted for the settling to check them against.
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

  /// Calls the part lowerer of a part element and checks the parts it gives. A part element's forms
  /// are the stamps its slot's points give, which its resolution makes from its host's, so its
  /// lowerer's forms are none of its own.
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

  /// The cells the composition of the phase-1 elements awards a ready reader's publisher under the
  /// role.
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

  /// The value of the feature of the name that a publisher's lowerer gave, which a ready reader's
  /// publisher gave once.
  private static Value published(Given publisher, String feature) {
    for (Form form : publisher.forms().orElseThrow()) {
      if (form instanceof Form.Feature published && published.name().text().equals(feature)) {
        return published.value();
      }
    }

    throw new EngineFault("read-feature-is-published", feature + " was not published");
  }

  /// What a lowerer gave an element, or the message it refused the element with.
  ///
  /// @param given what it gave, empty when it refused the element
  /// @param refusal the refusal's message, empty when it gave something or refused with none
  private record Attempt<T>(Optional<T> given, String refusal) {
    static <T> Attempt<T> gave(T value) {
      return new Attempt<>(Optional.of(value), "");
    }

    static <T> Attempt<T> refused(LoweringRefusal refusal) {
      return new Attempt<>(Optional.empty(), Objects.toString(refusal.getMessage(), ""));
    }

    /// An element refused for a read through a member the design left out or of a required setting
    /// the site wrote no block for, which the settling gives its cause from the element's log of
    /// reads.
    static <T> Attempt<T> readRefused() {
      return new Attempt<>(Optional.empty(), "");
    }

    /// The solved data the refusal says the element waits for: a declared stale-solution cause when
    /// the element has a solved payload, and a declared missing-solution cause when it lacks one.
    /// Any other refusal is an ordinary one.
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
    return attempt(element, () -> registration.lower(element));
  }

  /// The parts the part kind's part lowerer gives the element, or the message it refused the
  /// element with.
  private static Attempt<Map<Position, Part>> parts(
      Registration registration, ElementBlock element) {
    return attempt(element, () -> registration.parts(element));
  }

  /// What a call of a lowerer gave the element. A lowerer that read through an optional element
  /// member the design left out, or a required setting the site wrote no block for, has the element
  /// refused, and what it did afterward changes nothing: it may have caught the failure, returned
  /// forms or a null, refused the element or failed in any other way, and the plan goes on.
  private static <T> Attempt<T> attempt(ElementBlock element, Callable<T> call) {
    // The task keeps what the call gave or threw, whatever it was, so the failure is looked at as a
    // value. It runs here and now, and `get` does not wait.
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

  /// How a call that failed on its own ends the element. A refusal the lowerer made is the
  /// element's, and any other failure ends the plan unchanged. A checked exception other than a
  /// refusal arrives wrapped by the proxy that guards a component's lowerer, so none arrives bare.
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
