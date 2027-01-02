package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.Check;
import org.assemblyengine.engine.editor.EditorResult.CheckName;
import org.assemblyengine.engine.editor.EditorResult.CheckState;
import org.assemblyengine.engine.editor.EditorResult.Status;
import org.assemblyengine.engine.editor.EditorResult.Stored;
import org.assemblyengine.engine.editor.EditorResult.StoredName;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.StoredKind;

/// Says which stored files an editor compile used and what each of its checks did. A check that did
/// not run is never reported as passed: it is unavailable when a stored file it needs is missing,
/// and blocked when a check before it found problems.
final class EditorStatus {
  private EditorStatus() {}

  /// The status of a compile made with both stored files, as `ae plan` makes it.
  static Status planned(StoredInputs.Selection selection, Planner.Compilation compilation) {
    List<Finding> findings = findings(compilation);
    // A plan refused by the selectors stopped before loading components or checking designs.
    if (selection.loaded().isEmpty()) {
      return new Status(snapshot(selection, findings), registry(selection, findings), List.of());
    }
    boolean merges = findings.stream().anyMatch(f -> f.code() == Code.PLAN_MERGE);
    boolean components = compilation.metadata().isPresent() || merges;
    boolean bound = compilation.site().isPresent();
    boolean unknownReads = findings.stream().anyMatch(EditorStatus::unknownRead);
    boolean world = findings.stream().anyMatch(f -> !unknownRead(f) && f.code() != Code.OPEN_NAME);

    var checks = new ArrayList<Check>();
    checks.add(check(CheckName.COMPONENTS, components ? CheckState.PASSED : CheckState.PROBLEMS));
    checks.add(
        check(
            CheckName.REGISTRY,
            !components ? CheckState.BLOCKED : merges ? CheckState.PROBLEMS : CheckState.PASSED));
    checks.add(
        check(
            CheckName.SOURCE,
            compilation.metadata().isEmpty()
                ? CheckState.BLOCKED
                : bound ? CheckState.PASSED : CheckState.PROBLEMS));
    checks.add(
        check(
            CheckName.REFERENCES,
            !bound ? CheckState.BLOCKED : unknownReads ? CheckState.PROBLEMS : CheckState.PASSED));
    checks.add(
        check(
            CheckName.WORLD,
            !bound ? CheckState.BLOCKED : world ? CheckState.PROBLEMS : CheckState.PASSED));

    return new Status(snapshot(selection, findings), registry(selection, findings), order(checks));
  }

  /// The status of a compile made without one or both stored files.
  static Status sourceOnly(StoredInputs.Selection selection, Planner.SourceOnly compile) {
    boolean registryRead = selection.registryInput().isPresent();
    boolean snapshotRead =
        selection.snapshot().map(s -> s.outcome() instanceof Outcome.Done<?>).orElse(false);
    var missing = new ArrayList<StoredName>();
    if (!snapshotRead) missing.add(StoredName.SNAPSHOT);
    if (!registryRead) missing.add(StoredName.REGISTRY);

    boolean merges = compile.merges().map(m -> !m.isEmpty()).orElse(false);
    var checks = new ArrayList<Check>();
    checks.add(
        check(
            CheckName.COMPONENTS, compile.components() ? CheckState.PASSED : CheckState.PROBLEMS));
    checks.add(
        !compile.components()
            ? check(CheckName.REGISTRY, CheckState.BLOCKED)
            : registryRead
                ? check(CheckName.REGISTRY, merges ? CheckState.PROBLEMS : CheckState.PASSED)
                : new Check(
                    CheckName.REGISTRY, CheckState.UNAVAILABLE, List.of(StoredName.REGISTRY)));
    checks.add(
        check(
            CheckName.SOURCE,
            !compile.components()
                ? CheckState.BLOCKED
                : compile.site().isPresent() ? CheckState.PASSED : CheckState.PROBLEMS));
    checks.add(
        check(
            CheckName.REFERENCES,
            compile.site().isEmpty()
                ? CheckState.BLOCKED
                : compile.unknownReads().isEmpty() ? CheckState.PASSED : CheckState.PROBLEMS));
    checks.add(new Check(CheckName.WORLD, CheckState.UNAVAILABLE, missing));

    List<Finding> findings = compile.findings();
    return new Status(snapshot(selection, findings), registry(selection, findings), order(checks));
  }

  /// The checks in pipeline order.
  private static List<Check> order(List<Check> checks) {
    return checks.stream().sorted((a, b) -> a.name().compareTo(b.name())).toList();
  }

  private static Check check(CheckName name, CheckState state) {
    return new Check(name, state, List.of());
  }

  private static boolean unknownRead(Finding finding) {
    return finding.code() == Code.LOWERING && finding.cause() == Cause.UNKNOWN_READ;
  }

  /// The findings of a compile, whether it refused or planned.
  private static List<Finding> findings(Planner.Compilation compilation) {
    return switch (compilation.outcome()) {
      case Outcome.Refused<CompiledPlan> refused -> refused.findings();
      case Outcome.Done<CompiledPlan> done -> done.value().findings();
    };
  }

  /// What became of the snapshot selection. The input's path is the selected file's, a manifest's
  /// for a tiled snapshot.
  private static Stored snapshot(StoredInputs.Selection selection, List<Finding> findings) {
    return selection
        .snapshot()
        .map(selected ->
            selected.outcome() instanceof Outcome.Done<SnapshotLoad> done
                ? stored(selected, done.value().digest(), done.value().path(), findings)
                : stored(selected, "", "", findings))
        .orElseGet(Stored.Unselected::new);
  }

  /// What became of a selection, judged by its own read and by a finding placed at its file, the
  /// path given for a file that was read.
  private static <T> Stored stored(
      StoredInputs.Selected<T> selected, String digest, String path, List<Finding> findings) {
    String selector = selected.selector().digits();
    return switch (selected.outcome()) {
      case Outcome.Refused<T> refused ->
          new Stored.Unusable(selector, refused.findings().getFirst().cause());
      case Outcome.Done<T> _ -> {
        Optional<Cause> incompatible =
            findings.stream()
                .filter(f ->
                    f.code() == Code.STORED_FILE
                        && f.place() instanceof Place.WholeFile file
                        && file.path().equals(path))
                .map(Finding::cause)
                .findFirst();
        yield incompatible
            .<Stored>map(cause -> new Stored.Incompatible(selector, digest, path, cause))
            .orElseGet(() -> new Stored.Loaded(selector, digest, path));
      }
    };
  }

  /// What became of the registry selection. A registry dump is incompatible when the locked block
  /// packs' merges disagree with it.
  private static Stored registry(StoredInputs.Selection selection, List<Finding> findings) {
    String digest =
        selection
            .registryInput()
            .map(read -> read.file().fileName().replaceFirst("\\.json$", ""))
            .orElse("");
    Stored registry =
        selection
            .registry()
            .map(selected ->
                stored(
                    selected,
                    digest,
                    selection
                        .registryInput()
                        .map(input -> input.file().path(StoredKind.REGISTRY))
                        .orElse(""),
                    findings))
            .orElseGet(Stored.Unselected::new);
    Optional<Cause> merge =
        findings.stream().filter(f -> f.code() == Code.PLAN_MERGE).map(Finding::cause).findFirst();
    if (merge.isPresent() && registry instanceof Stored.Loaded(var selector, var id, var path)) {
      return new Stored.Incompatible(selector, id, path, merge.orElseThrow());
    }
    return registry;
  }
}
