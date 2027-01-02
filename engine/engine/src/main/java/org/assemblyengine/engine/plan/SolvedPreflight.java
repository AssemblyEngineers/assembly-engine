package org.assemblyengine.engine.plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.plan.element.SolvedData.Envelope;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.engine.solve.SurfaceReads;
import org.assemblyengine.engine.solve.ValueEvidence;
import org.assemblyengine.engine.solve.ValueQueries;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Reuses a file's framing and world replay within one capture. Each declaration still needs its
/// own binding check before its element can lower.
final class SolvedPreflight {
  /// Determines whether to retain accepted payloads and whether to visit members after a refusal.
  private enum Use {
    PLAN,
    EDITOR,
    FACTS;

    boolean needsLowering() {
      return this == PLAN || this == EDITOR;
    }

    boolean needsEditorFacts() {
      return this == EDITOR || this == FACTS;
    }
  }

  /// An empty envelope caches invalid framing so another declaration cannot repeat the replay.
  private record CheckedFile(Optional<Envelope> envelope) {}

  private final Site site;
  private final Map<String, byte[]> files;
  private final SolvedBinding binding;
  private final CapturedWorld world;
  private final @Nullable Store store;
  private final Use use;
  private final Set<String> staleBindings;
  private final @Nullable ElementScope valueScope;
  private final Map<Slot, SolveState> states = new LinkedHashMap<>();
  private final Set<Slot> visiting = new LinkedHashSet<>();
  private final Map<Replay, Boolean> replays = new LinkedHashMap<>();
  private final Map<Slot, Set<Slot>> dependencies = new LinkedHashMap<>();
  private final Set<String> producers = new LinkedHashSet<>();

  /// The same path can be named by several members, each with its own binding.
  record Slot(String element, String member) {}

  private final Map<String, CheckedFile> checkedFiles = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, byte[]> payloads = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, Cause> failures = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, Map<String, SolveState>> facts = new LinkedHashMap<>();
  private @Nullable Ownership ownership;

  /// The ownership that a compile has at hand.
  @FunctionalInterface
  interface Store {
    /// What the store says of the cells, which are all named before the first question.
    CapturedWorld.BuiltCells over(Predicate<Position> cells);
  }

  /// The caller owns the captured arrays, which remain stable during validation.
  private SolvedPreflight(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store,
      Use use,
      Set<String> staleBindings,
      @Nullable WorldView layout) {
    this.site = site;
    this.files = files;
    // An edited design must replay against its staged files, just as the plan does.
    this.binding = binding.withNamedDigests(new Digests(site.extensions(), files)::named);
    this.world = world;
    this.store = store;
    this.use = use;
    this.staleBindings = staleBindings;
    valueScope =
        layout != null && layout.features().contains(WorldFormat.PUBLISHED_VALUES)
            ? layout.scope()
            : null;
  }

  /// Stops at the first failing member of each element, since only that cause reaches lowering.
  static Prepared forPlan(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store) {
    return forPlan(site, files, binding, world, store, Set.of());
  }

  /// A missing or mismatched world binding cannot authorize a solved payload.
  static Prepared forPlan(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store,
      Set<String> staleBindings) {
    return forPlan(site, files, binding, world, store, staleBindings, null);
  }

  /// The world declaration authorizes feature envelopes only for the selected assembly.
  static Prepared forPlan(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store,
      Set<String> staleBindings,
      @Nullable WorldView layout) {
    return new SolvedPreflight(site, files, binding, world, store, Use.PLAN, staleBindings, layout)
        .checked()
        .prepared();
  }

  /// Keeps the same first failure for lowering and checks every declaration for the editor.
  static Prepared forEditor(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store) {
    return forEditor(site, files, binding, world, store, Set.of());
  }

  /// The editor shows every stale binding even when lowering stops at the first refusal.
  static Prepared forEditor(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store,
      Set<String> staleBindings) {
    return forEditor(site, files, binding, world, store, staleBindings, null);
  }

  /// The editor and the planner must agree on the feature declaration.
  static Prepared forEditor(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      @Nullable Store store,
      Set<String> staleBindings,
      @Nullable WorldView layout) {
    return new SolvedPreflight(
            site, files, binding, world, store, Use.EDITOR, staleBindings, layout)
        .checked()
        .prepared();
  }

  /// Collects complete member facts from a binding that can only be inspected, which has no
  /// ownership at hand.
  static Map<String, Map<String, SolveState>> editorFacts(
      Site site, Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world) {
    return editorFacts(site, files, binding, world, Set.of());
  }

  /// Check the same table even for an editor capture without a selected snapshot.
  static Map<String, Map<String, SolveState>> editorFacts(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      Set<String> staleBindings) {
    return editorFacts(site, files, binding, world, staleBindings, null);
  }

  /// A partial compile still checks the feature before a solver can read any saved value.
  static Map<String, Map<String, SolveState>> editorFacts(
      Site site,
      Map<String, byte[]> files,
      SolvedBinding binding,
      CapturedWorld world,
      Set<String> staleBindings,
      @Nullable WorldView layout) {
    var pass =
        new SolvedPreflight(site, files, binding, world, null, Use.FACTS, staleBindings, layout);
    return Collections.unmodifiableMap(pass.checked().facts);
  }

  /// Checks every element of the site.
  private SolvedPreflight checked() {
    site.extensions().forEach(this::checkElement);
    return this;
  }

  /// Preserves the captured raw arrays for hashing and raw reads alongside the copied payloads.
  private Prepared prepared() {
    return new Prepared(
        Collections.unmodifiableMap(failures),
        new ElementData(files, payloads),
        Collections.unmodifiableMap(facts),
        Map.copyOf(dependencies),
        Set.copyOf(producers));
  }

  /// The first failing member in code point order supplies the element's lowering refusal.
  private void checkElement(Site.Extension element) {
    var declared = declared(element);
    if (declared.isEmpty()) return;

    Map<String, SolveState> members = use.needsEditorFacts() ? new LinkedHashMap<>() : Map.of();
    for (String member : declared) {
      SolveState state = checkMember(element, member);
      if (use.needsEditorFacts()) members.put(member, state);
      if (use.needsLowering() && (state == SolveState.INVALID || state == SolveState.STALE)) {
        failures.putIfAbsent(
            element.name(), state == SolveState.INVALID ? Cause.INVALID : Cause.STALE);
        if (!use.needsEditorFacts()) break;
      }
    }
    if (use.needsEditorFacts()) facts.put(element.name(), Collections.unmodifiableMap(members));
  }

  /// The members of the element that hold solved data, in code point order.
  private List<String> declared(Site.Extension element) {
    var kind = SolvedContext.kindOf(binding, element.component(), element.kind());
    return kind.solved().orElseThrow().stream().sorted(CodePointOrder.INSTANCE).toList();
  }

  /// A dependency can be reached before its element's normal turn. A cycle cannot prove currency.
  private SolveState checkMember(Site.Extension element, String member) {
    var slot = new Slot(element.name(), member);
    var prior = states.get(slot);
    if (prior != null) return prior;
    if (!visiting.add(slot)) return SolveState.STALE;
    try {
      var result = checkSlot(element, member);
      states.put(slot, result);
      return result;
    } finally {
      visiting.remove(slot);
    }
  }

  /// Absence leaves the lowering decision to the component. Only a well-formed envelope can be
  /// stale.
  private SolveState checkSlot(Site.Extension element, String member) {
    var value = element.members().get(member);
    if (value == null) return SolveState.ABSENT;

    String path = ((Site.MemberValue.DataFileValue) value).path();
    var decoded = decoded(path);
    if (decoded.isEmpty()) return SolveState.INVALID;
    var envelope = decoded.orElseThrow();
    var kind = SolvedContext.kindOf(binding, element.component(), element.kind());
    var evidence = envelope.values();
    if (evidence.isPresent() && valueScope == null) return SolveState.INVALID;
    if (evidence.isEmpty() && !kind.values().equals(ValueDeclarations.none()))
      return SolveState.STALE;
    if (staleBindings.contains(path)
        || !SolvedContext.matches(binding, element.name(), member, envelope)
        || !envelope.surfaceReads().stream().allMatch(this::surfaceMatches)
        || !confirmed(element.name(), envelope)
        || !valuesMatch(element, member, envelope)) {
      return SolveState.STALE;
    }

    if (use.needsLowering()) payloads.computeIfAbsent(path, _ -> envelope.payload());
    return SolveState.CURRENT;
  }

  /// Replay against the effective reference and the exact bytes in this capture, including
  /// defaults.
  private boolean surfaceMatches(SurfaceReads.Read read) {
    var element =
        binding.elements().stream()
            .filter(candidate -> candidate.name().equals(read.element()))
            .findFirst();
    if (element.isEmpty() || element.orElseThrow().component().equals("kernel")) return false;
    var target = element.orElseThrow();
    var kind = SolvedContext.kindOf(binding, target.component(), target.kind());
    if (!kind.kits().contains(read.member())
        || !kind.named(target, read.member()).equals(Optional.of(new JsonString(read.reference()))))
      return false;
    var extension =
        site.extensions().stream()
            .filter(candidate -> candidate.name().equals(read.element()))
            .findFirst();
    if (extension.isEmpty()
        || !(extension.orElseThrow().effective().get(read.member())
            instanceof Site.MemberValue.DataFileValue file)) return false;
    byte[] bytes = files.get(file.path());
    return bytes != null && DataFingerprints.of(bytes).equals(read.digest());
  }

  /// A record belongs to one slot. Check its declarations before reusing a shared replay.
  private boolean valuesMatch(Site.Extension element, String member, Envelope envelope) {
    var record = envelope.values();
    if (record.isEmpty()) return true;
    var evidence = record.orElseThrow();
    var scope = Objects.requireNonNull(valueScope);
    var kind = SolvedContext.kindOf(binding, element.component(), element.kind());
    if (!evidence.element().equals(scope.qualify(element.name()))
        || !evidence.member().equals(member)
        || !evidence.component().equals(element.component())
        || !evidence.kind().equals(element.kind())
        || !evidence.declarations().equals(kind.values())) return false;
    if (!evidence.publications().isEmpty()) producers.add(element.name());
    if (evidence.observations().isEmpty()) return true;
    var sources = new LinkedHashSet<Slot>();
    for (var pair : evidence.sources()) {
      sources.add(
          new Slot(
              scope.local(((JsonString) pair.elements().getFirst()).value()),
              ((JsonString) pair.elements().getLast()).value()));
    }
    dependencies.put(new Slot(element.name(), member), Set.copyOf(sources));
    var key = new Replay(element.name(), evidence.solver(), evidence.observations());
    var cached = replays.get(key);
    if (cached != null) return cached;
    var questions =
        new ValueQueries(binding, scope, element.name(), evidence.solver(), this::current);
    boolean matches = questions.mismatch(evidence).isEmpty();
    replays.put(key, matches);
    return matches;
  }

  /// A replay is shared by returned members of the same reader and solver only.
  private record Replay(String element, String solver, Map<JsonArray, JsonValue> observations) {}

  /// A source's complete checked slot, including its transitive dependencies, supplies the answer.
  private Optional<ValueEvidence> current(String name, String member) {
    var source = site.extensions().stream().filter(e -> e.name().equals(name)).findFirst();
    if (source.isEmpty()) return Optional.empty();
    var element = source.orElseThrow();
    if (checkMember(element, member) != SolveState.CURRENT) return Optional.empty();
    var path =
        ((Site.MemberValue.DataFileValue) Objects.requireNonNull(element.members().get(member)))
            .path();
    return decoded(path).flatMap(Envelope::values);
  }

  private Optional<Envelope> decoded(String path) {
    return checkedFiles.computeIfAbsent(path, this::checkFile).envelope();
  }

  /// Whether the store, where this compile has it, still says what the solve was told of who wrote
  /// the cells it asked about and of their first blocks. A solve with no answer that depends on the
  /// store does not read it.
  private boolean confirmed(String element, Envelope envelope) {
    if (envelope.wholeOwnership().filter(saved -> !saved.matchesDimension(world)).isPresent())
      return false;
    if (store == null) return true;
    if (envelope.builders().isEmpty()
        && envelope.firstBlocks().isEmpty()
        && envelope.originalBlocks().isEmpty()
        && envelope.wholeOwnership().isEmpty()) return true;
    var current = ownership;
    if (current == null) {
      current = new Ownership(store, dependedOn());
      ownership = current;
    }
    return current.confirmed(element, envelope);
  }

  /// Retain only the store questions and their scope, leaving the compile's data behind.
  private static final class Ownership {
    private final Store store;
    private final Predicate<Position> cells;
    private CapturedWorld.BuiltCells built;
    private OriginalBlocks.@Nullable History originals;

    /// Open the store once per prefix, and again before checking that prefix's answers.
    private Ownership(Store store, Predicate<Position> cells) {
      this.store = store;
      this.cells = cells;
      built = store.over(cells);
      Planner.onOwnershipCheck(this::refresh);
    }

    private void refresh() {
      built = store.over(cells);
      originals = null;
    }

    /// Keep the original verdict, including a stale answer, for each prefix.
    private boolean confirmed(String element, Envelope envelope) {
      boolean matches = matchesStore(element, envelope);
      if (Planner.checkingOwnership()) {
        Planner.onOwnershipCheck(() -> {
          if (matchesStore(element, envelope) != matches) {
            throw new IllegalArgumentException("changed ownership answers for " + element);
          }
        });
      }
      return matches;
    }

    /// A full history scan serves the entire compile, including several saved solves.
    private OriginalBlocks.History originals() {
      var history = originals;
      if (history == null) {
        history = built.originalHistory();
        originals = history;
      }
      return history;
    }

    /// Recheck precisely the recorded questions against the current store.
    private boolean matchesStore(String element, Envelope envelope) {
      return envelope
              .builders()
              .map(saved -> saved.storeMatches(element, built::writers))
              .orElse(true)
          && envelope
              .firstBlocks()
              .map(saved -> saved.storeMatches(built::firstBlocks, built::stillFirst))
              .orElse(true)
          && envelope.originalBlocks().map(saved -> saved.matches(originals())).orElse(true)
          && envelope
              .wholeOwnership()
              .map(saved -> built.matchesWhole(element, saved))
              .orElse(true);
    }
  }

  /// The cells whose answers depend on the store, over every solved file of the site.
  private Predicate<Position> dependedOn() {
    var cells = new TreeSet<Position>();
    for (Site.Extension element : site.extensions()) {
      for (String member : declared(element)) {
        if (element.members().get(member) instanceof Site.MemberValue.DataFileValue file) {
          var envelope = decoded(file.path());
          if (envelope.flatMap(Envelope::wholeOwnership).isPresent()) return _ -> true;
          envelope.flatMap(Envelope::builders).ifPresent(saved -> cells.addAll(saved.asked()));
          envelope.flatMap(Envelope::firstBlocks).ifPresent(saved -> cells.addAll(saved.asked()));
        }
      }
    }
    return cells::contains;
  }

  private CheckedFile checkFile(String path) {
    var bytes = Objects.requireNonNull(files.get(path), path);
    return new CheckedFile(
        SolvedData.readPlanning(bytes, world, CapturedPhysics.planningSnapshot(world)));
  }

  /// Couples the payload views to the element refusals that guard their use in lowering.
  record Prepared(
      Map<String, Cause> failures,
      ElementData data,
      Map<String, Map<String, SolveState>> facts,
      Map<Slot, Set<Slot>> dependencies,
      Set<String> producers) {
    /// The same preflight with the kits that the lowerers, rules and report contributors read.
    Prepared withKits(Map<String, Kit> kits) {
      return new Prepared(failures, data.withKits(kits), facts, dependencies, producers);
    }

    /// A lowerer can refuse a source after its envelope passed. Propagate that refusal through
    /// actual reads, while keeping unrelated preflight sibling failures separate.
    private Set<Slot> blocked(List<Lowered> lowered) {
      var refused = new LinkedHashSet<String>();
      var blocked = new LinkedHashSet<Slot>();
      for (var result : lowered) {
        if (result instanceof Lowered.Unresolved unresolved
            && !failures.containsKey(unresolved.element().name())) {
          refused.add(unresolved.element().name());
        }
      }
      boolean changed;
      do {
        changed = false;
        for (var entry : dependencies.entrySet()) {
          if (entry.getValue().stream()
              .anyMatch(source -> refused.contains(source.element()) || blocked.contains(source))) {
            if (blocked.add(entry.getKey())) changed = true;
          }
        }
      } while (changed);
      return blocked;
    }

    /// Re-run lowering only when a reader would otherwise expose a stale solution.
    Map<String, Cause> failuresAfterLowering(List<Lowered> lowered) {
      if (dependencies.isEmpty()) return failures;
      var result = new LinkedHashMap<>(failures);
      blocked(lowered).forEach(slot -> result.putIfAbsent(slot.element(), Cause.STALE));
      return result;
    }

    /// Reflects an element-wide stale refusal from the lowerer. Preflight refusals retain the
    /// individual member verdicts because the lowerer never ran.
    Map<String, Map<String, SolveState>> factsAfterLowering(List<Lowered> lowered) {
      if (facts.isEmpty() || lowered.isEmpty()) return facts;

      var stale = new LinkedHashMap<String, Map<String, SolveState>>();
      var blocked = blocked(lowered);
      for (Lowered result : lowered) {
        if (result instanceof Lowered.Unresolved refused
            && (refused.causes().contains(Cause.STALE)
                || producers.contains(refused.element().name()))) {
          String name = refused.element().name();
          if (failures.containsKey(name)) continue;
          var members = new LinkedHashMap<>(Objects.requireNonNull(facts.get(name)));
          members.replaceAll((_, state) -> state == SolveState.CURRENT ? SolveState.STALE : state);
          stale.put(name, Collections.unmodifiableMap(members));
        }
      }
      for (var slot : blocked) {
        var members =
            new LinkedHashMap<>(
                stale.getOrDefault(
                    slot.element(), Objects.requireNonNull(facts.get(slot.element()))));
        if (members.get(slot.member()) == SolveState.CURRENT) {
          members.put(slot.member(), SolveState.STALE);
          stale.put(slot.element(), Collections.unmodifiableMap(members));
        }
      }
      if (stale.isEmpty()) return facts;

      var updated = new LinkedHashMap<>(facts);
      updated.putAll(stale);
      return Collections.unmodifiableMap(updated);
    }
  }
}
