package org.assemblyengine.engine.plan;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.plan.element.SolvedData.Envelope;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.kit.Kit;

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

  private final Map<String, byte[]> files;
  private final SolvedBinding binding;
  private final CapturedWorld world;
  private final Use use;
  private final Map<String, CheckedFile> checkedFiles = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, byte[]> payloads = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, Cause> failures = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, Map<String, SolveState>> facts = new LinkedHashMap<>();

  /// The caller owns the captured arrays, which remain stable during validation.
  private SolvedPreflight(
      Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world, Use use) {
    this.files = files;
    this.binding = binding;
    this.world = world;
    this.use = use;
  }

  /// Stops at the first failing member of each element, since only that cause reaches lowering.
  static Prepared forPlan(
      Site site, Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world) {
    return check(site, files, binding, world, Use.PLAN).prepared();
  }

  /// Keeps the same first failure for lowering and checks every declaration for the editor.
  static Prepared forEditor(
      Site site, Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world) {
    return check(site, files, binding, world, Use.EDITOR).prepared();
  }

  /// Collects complete member facts from a binding that can only be inspected.
  static Map<String, Map<String, SolveState>> editorFacts(
      Site site, Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world) {
    return Collections.unmodifiableMap(check(site, files, binding, world, Use.FACTS).facts);
  }

  /// Starts a fresh cache for each binding and world selection.
  private static SolvedPreflight check(
      Site site, Map<String, byte[]> files, SolvedBinding binding, CapturedWorld world, Use use) {
    var pass = new SolvedPreflight(files, binding, world, use);
    site.extensions().forEach(pass::checkElement);
    return pass;
  }

  /// Preserves the captured raw arrays for hashing and raw reads alongside the copied payloads.
  private Prepared prepared() {
    return new Prepared(
        Collections.unmodifiableMap(failures),
        new ElementData(files, payloads),
        Collections.unmodifiableMap(facts));
  }

  /// The first failing member in code point order supplies the element's lowering refusal.
  private void checkElement(Site.Extension element) {
    var kind = SolvedContext.kindOf(binding, element.component(), element.kind());
    var declared = kind.solved().orElseThrow();
    if (declared.isEmpty()) return;

    Map<String, SolveState> members = use.needsEditorFacts() ? new LinkedHashMap<>() : Map.of();
    for (String member : declared.stream().sorted(CodePointOrder.INSTANCE).toList()) {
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

  /// Absence leaves the lowering decision to the component. Only a well-formed envelope can be
  /// stale.
  private SolveState checkMember(Site.Extension element, String member) {
    var value = element.members().get(member);
    if (value == null) return SolveState.ABSENT;

    String path = ((Site.MemberValue.DataFileValue) value).path();
    var decoded = checkedFiles.computeIfAbsent(path, this::checkFile).envelope();
    if (decoded.isEmpty()) return SolveState.INVALID;
    var envelope = decoded.orElseThrow();
    if (!SolvedContext.matches(binding, element.name(), member, envelope)) return SolveState.STALE;

    if (use.needsLowering()) payloads.computeIfAbsent(path, _ -> envelope.payload());
    return SolveState.CURRENT;
  }

  private CheckedFile checkFile(String path) {
    var bytes = Objects.requireNonNull(files.get(path), path);
    return new CheckedFile(SolvedData.read(bytes, world));
  }

  /// Couples the payload views to the element refusals that guard their use in lowering.
  record Prepared(
      Map<String, Cause> failures, ElementData data, Map<String, Map<String, SolveState>> facts) {
    /// The same preflight with the kits that the lowerers, rules and report contributors read.
    Prepared withKits(Map<String, Kit> kits) {
      return new Prepared(failures, data.withKits(kits), facts);
    }

    /// Reflects an element-wide stale refusal from the lowerer. Preflight refusals retain the
    /// individual member verdicts because the lowerer never ran.
    Map<String, Map<String, SolveState>> factsAfterLowering(List<Lowered> lowered) {
      if (facts.isEmpty() || lowered.isEmpty()) return facts;

      var stale = new LinkedHashMap<String, Map<String, SolveState>>();
      for (Lowered result : lowered) {
        if (result instanceof Lowered.Unresolved refused
            && refused.causes().contains(Cause.STALE)) {
          String name = refused.element().name();
          if (failures.containsKey(name)) continue;
          var members = new LinkedHashMap<>(Objects.requireNonNull(facts.get(name)));
          members.replaceAll((_, state) -> state == SolveState.CURRENT ? SolveState.STALE : state);
          stale.put(name, Collections.unmodifiableMap(members));
        }
      }
      if (stale.isEmpty()) return facts;

      var updated = new LinkedHashMap<>(facts);
      updated.putAll(stale);
      return Collections.unmodifiableMap(updated);
    }
  }
}
