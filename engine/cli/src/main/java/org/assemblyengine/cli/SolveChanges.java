package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.lsp.ToolProjection;
import org.jspecify.annotations.Nullable;

/// The site as each job sees it, including what every earlier job has proposed. Only the overlay
/// advances. A failed check leaves all disk files, buffers and job artifacts untouched.
final class SolveChanges {
  private final Path site;
  private final JobPaths jobs;
  private final Engine engine;
  private final EditorInputs inputs;
  private final Map<String, ToolText.Current> open;
  private final Map<String, byte[]> designs = new LinkedHashMap<>();
  private final Map<String, byte[]> solved = new LinkedHashMap<>();
  private final Map<String, Map<String, byte[]>> stores = new LinkedHashMap<>();
  private List<EditorResult.Input> initial = List.of();

  /// Open designs and kits are the initial overlay. Earlier design edits replace those bytes.
  SolveChanges(Path site, EditorInputs inputs, Map<String, ToolText.Current> open)
      throws IOException {
    this(JobPaths.original(site.toRealPath()), inputs, open);
  }

  /// Read the same world and artifact namespace that supplied the reviewed solves.
  SolveChanges(JobPaths jobs, EditorInputs inputs, Map<String, ToolText.Current> open) {
    // A child starts in the real working directory even when its parent used a symlink to it.
    this.jobs = jobs;
    this.site = jobs.root();
    this.engine = jobs.engine();
    this.inputs = inputs;
    this.open = Map.copyOf(open);
    this.open.forEach((path, text) -> designs.put(path, text.source().bytes()));
  }

  /// A newly named kit uses the document supplied with this review.
  Map<String, EditorResult.Source> openTexts() {
    var texts = new LinkedHashMap<String, EditorResult.Source>();
    open.forEach((path, current) -> texts.put(path, current.source()));
    return texts;
  }

  /// An editor compile reads the stored world and ownership and publishes no plan.
  EditorResult compile() throws IOException {
    var result = engine.compileWithProposals(inputs, designs, solved);
    if (result.bound().isEmpty() || result.bound().orElseThrow().authoring().isEmpty()) {
      var finding = result.blocking().findings().stream().findFirst();
      throw new IllegalArgumentException(
          finding.map(f -> f.message()).orElse("cannot bind the guarded design"));
    }
    var layout = jobs.layout();
    if (initial.isEmpty()
        && layout != null
        && layout.features().contains(WorldFormat.PUBLISHED_VALUES)) {
      // A files-only capture cannot see the missing data names supplied by binding.
      initial =
          result.inputs().orElseThrow().stream()
              .filter(input -> !input.kind().equals("data") || input.digest().isPresent())
              .toList();
    }
    return result;
  }

  /// Reopen the world and compare the original disk capture with the same buffers and selectors.
  /// The staged overlay must never hide a changed write target.
  void verifyInputs(WorldLayout layout, List<SolveReview.Entry> entries) throws IOException {
    var current = layout.reopenForSolve(site);
    current.checkSolveAcceptance();
    if (!layout.features().equals(current.features())
        || !layout.world().equals(current.world())
        || !layout.assembly().equals(current.assembly())
        || !layout.legacyHistory().equals(current.legacyHistory())
        || !layout.designPaths().equals(current.designPaths())) {
      throw new IllegalArgumentException("changed world during acceptance");
    }
    var buffers = new LinkedHashMap<String, byte[]>();
    open.forEach((path, text) -> buffers.put(path, text.source().bytes()));
    var fresh = new Engine(current).captureForEditor(inputs, buffers);
    if (!fresh.inputs().equals(initial)) {
      throw new IllegalArgumentException("changed inputs during acceptance");
    }
    var checkedStores = new LinkedHashSet<String>();
    for (var entry : entries) {
      var facts = entry.evidence().acceptance();
      var target = WorkerResult.text(facts, "element");
      verifyStore(entry, target, checkedStores);
      checkSolvedDirectory(target);
      var members = WorkerResult.members(facts);
      for (int index = 0; index < members.size(); index++) {
        var member = WorkerResult.text(members.get(index), "member");
        checkDestination(
            target,
            member,
            Objects.requireNonNull(members.get(index).members().get("previousFingerprint")));
        var source = index == 0 ? "solution" : "solution." + member;
        var bytes = SolveEvidence.artifact(jobs, entry.job().id(), List.of(source));
        if (!Arrays.equals(bytes, solved.get(WorkerResult.destination(target, member)))) {
          throw new IllegalArgumentException("changed staged solution for " + target);
        }
      }
    }
  }

  /// Each component's first store guard covers the committed store. Later guards include preceding
  /// moves, whose artifacts must still agree with the checked overlay.
  private void verifyStore(SolveReview.Entry entry, String target, java.util.Set<String> checked)
      throws IOException {
    var guard = WorkerResult.StoreAcceptance.read(entry.evidence().acceptance());
    if (guard.isEmpty()) return;
    var store = guard.orElseThrow();
    if (checked.add(store.component())
        && !store
            .fingerprint()
            .equals(
                SolverStore.fingerprint(WorkerBinding.dataRoot(site, target), store.component()))) {
      throw new IllegalArgumentException("changed store for " + target);
    }
    for (var companion : store.companions()) {
      var name = StoreName.parse(companion.name());
      if (!Engine.guardedFingerprint(companionBytes(entry, name))
          .text()
          .equals(companion.fingerprint())) {
        throw new IllegalArgumentException("changed staged store file " + name.path());
      }
    }
  }

  /// The editor inventory omits non-files. Check the actual leaf without following links, including
  /// a directory or dangling link in place of an absent write target.
  private void checkDestination(String target, String member, JsonValue expected)
      throws IOException {
    var destination = Path.of(WorkerResult.destination(target, member));
    boolean present = !JsonNull.NULL.equals(expected);
    try (var root = StoreDirectory.open(WorkerBinding.dataRoot(site, target))) {
      if (root.entry(Path.of("data")).isPresent()) {
        try (var data = root.child(Path.of("data"))) {
          if (data.entry(Path.of("solved")).isPresent()) {
            try (var solved = data.child(Path.of("solved"))) {
              var leaf = solved.entry(destination.getFileName());
              if (leaf.isEmpty() ? !present : present && leaf.orElseThrow().isRegularFile()) return;
            }
          } else if (!present) return;
        }
      } else if (!present) return;
    }
    throw new IllegalArgumentException("changed solved destination " + destination);
  }

  /// Reconstructs the edit from the retained facts and actual file versions. Caller-supplied paths,
  /// digests or edits never determine what is read on disk or projected into the overlay.
  void stage(SolveReview.Entry entry, EditorResult before, EditorResult.SolvedBinding original)
      throws IOException {
    var proof = entry.evidence();
    var facts = proof.acceptance();
    String target = WorkerResult.text(facts, "element");
    var element = element(before, target);
    String path = element.start().path();
    if (!path.equals(WorkerResult.text(facts, "path"))
        || !fingerprint(before.sources().get(path))
            .equals(facts.members().get("designFingerprint"))) {
      throw new IllegalArgumentException(target + " has changed design file " + path);
    }
    var files = designFiles(before, proof);
    var edit = WorkerResult.edit(site, facts, version(path), files);
    var supplied = entry.job().edit();
    if (jobs.layout() != null) supplied = BindingOffer.ordinary(supplied);
    if (!supplied.equals(edit)) {
      throw new IllegalArgumentException(
          target + " has a changed proposal " + mismatch(edit, supplied));
    }
    stageSolved(entry, before, element, original);
    stageStore(entry, before, element);
  }

  /// Names the first changed operation and field, without printing any design or data contents.
  private static String mismatch(JsonObject expected, JsonObject supplied) {
    var original =
        ((JsonArray) Objects.requireNonNull(expected.members().get("documentChanges"))).elements();
    var changes =
        ((JsonArray) Objects.requireNonNull(supplied.members().get("documentChanges"))).elements();
    if (original.size() != changes.size()) return "with a different number of changes";
    for (int index = 0; index < original.size(); index++) {
      var wanted = (JsonObject) original.get(index);
      var actual = (JsonObject) changes.get(index);
      if (wanted.equals(actual)) continue;
      String operation = WorkerResult.text(wanted, "kind");
      for (var field : wanted.members().entrySet()) {
        if (!field.getValue().equals(actual.members().get(field.getKey()))) {
          return "in " + operation + " field " + field.getKey();
        }
      }
      return "with an extra field in " + operation;
    }
    return "with unexpected fields";
  }

  /// The member's previous bytes must still be the ones the job saw. Structural invalidity refuses
  /// a guarded replacement even when those bytes still match the previous fingerprint.
  private void stageSolved(
      SolveReview.Entry entry,
      EditorResult before,
      EditorResult.Element target,
      EditorResult.SolvedBinding original)
      throws IOException {
    String name = target.name();
    checkSolvedDirectory(name);
    String id = entry.job().id();
    var capture = before.bound().orElseThrow().authoring().orElseThrow();
    var members = WorkerResult.members(entry.evidence().acceptance());
    for (int index = 0; index < members.size(); index++) {
      var fact = members.get(index);
      String member = new Name(WorkerResult.text(fact, "member")).text();
      String destination = WorkerResult.destination(name, member);
      var previous = target.solved().get(member);
      if (previous == null
          || (previous == EditorResult.SolveState.INVALID
              && SolveGuard.required(entry.evidence().acceptance()))) {
        throw new IllegalArgumentException(name + " has unreadable solved file " + destination);
      }
      if (!fingerprint(capture.data().get(WorkerBinding.visibleData(name, destination)))
          .equals(fact.members().get("previousFingerprint"))) {
        throw new IllegalArgumentException(name + " has changed solved file " + destination);
      }
      String source = index == 0 ? "solution" : "solution." + member;
      if (!WorkerResult.text(fact, "file").equals(jobs.relative(id) + source)) {
        throw new IllegalArgumentException(name + " has the wrong staged file for " + member);
      }
      var bytes = SolveEvidence.artifact(jobs, id, List.of(source));
      checkValues(entry, name, bytes, index, members.size());
      if (!Engine.guardedFingerprint(bytes)
              .text()
              .equals(WorkerResult.text(fact, "solutionFingerprint"))
          || solved.putIfAbsent(destination, bytes) != null) {
        throw new IllegalArgumentException(
            name + " has a changed or repeated solution for " + member);
      }
      if (!Engine.originalPeersMatch(bytes, original, WorkerBinding.local(name))) {
        throw new IllegalArgumentException(name + " has changed original peer answers");
      }
    }
  }

  /// The complete record must match the guarded review for every returned member.
  private static void checkValues(
      SolveReview.Entry entry, String name, byte[] bytes, int index, int count) {
    var retained = entry.evidence().acceptance().members().get("publishedValues");
    var values = Engine.solvedValues(bytes);
    if (retained == null && values.isEmpty()) return;
    if (!(retained instanceof JsonArray records)
        || records.elements().size() != count
        || values.isEmpty()
        || !values.orElseThrow().encode().equals(records.elements().get(index))) {
      throw new IllegalArgumentException(name + " has changed published value evidence");
    }
  }

  /// An absent directory can be created. A file or link in its place must never look like an absent
  /// solution, even when this job made no use of its component's private store.
  private void checkSolvedDirectory(String target) {
    try (var root = StoreDirectory.open(WorkerBinding.dataRoot(site, target))) {
      var name = Path.of("data");
      if (root.entry(name).isEmpty()) return;
      try (var data = root.child(name)) {
        var solved = data.entry(Path.of("solved"));
        if (solved.isPresent() && !solved.orElseThrow().isDirectory()) {
          throw new IllegalArgumentException(target + " has a blocked data/solved directory");
        }
      }
    } catch (IOException invalid) {
      throw new IllegalArgumentException(target + " cannot reach data/solved", invalid);
    }
  }

  /// A component's store is checked with only the earlier jobs of that component staged. Guard even
  /// a read that offered no replacements. Validate all moves before advancing the store.
  private void stageStore(SolveReview.Entry entry, EditorResult before, EditorResult.Element target)
      throws IOException {
    var facts = entry.evidence().acceptance();
    var guard = WorkerResult.StoreAcceptance.read(facts);
    if (guard.isEmpty()) return;
    var store = guard.orElseThrow();
    var staged = stores.computeIfAbsent(store.component(), _ -> new LinkedHashMap<>());
    var captured =
        SolverStore.capture(WorkerBinding.dataRoot(site, target.name()), store.component(), staged);
    captured.checkOwners(
        before.bound().orElseThrow().elements().stream().map(WorkerBinding::localElement).toList());
    if (!captured.fingerprint().equals(store.fingerprint())
        || !store.designFingerprint().equals(WorkerResult.text(facts, "designFingerprint"))
        || !store.solutionFingerprint().equals(WorkerResult.text(facts, "solutionFingerprint"))) {
      throw new IllegalArgumentException(
          target.name() + " has a changed store for " + store.component());
    }
    var moves = new LinkedHashMap<String, byte[]>();
    for (var companion : store.companions()) {
      var name = StoreName.parse(companion.name());
      var bytes = companionBytes(entry, name);
      if (!Engine.guardedFingerprint(bytes).text().equals(companion.fingerprint())
          || moves.putIfAbsent(name.path(), bytes) != null) {
        throw new IllegalArgumentException(
            target.name() + " has a changed store file " + name.path());
      }
    }
    var replacements = new ArrayList<StoreFile>();
    moves.forEach((path, bytes) ->
        replacements.add(new StoreFile(StoreName.parse(path), ByteBuffer.wrap(bytes))));
    captured.check(new Name(WorkerBinding.local(target.name())), replacements);
    staged.putAll(moves);
  }

  /// Resolve only the artifact owned by the selected job.
  private byte[] companionBytes(SolveReview.Entry entry, StoreName name) throws IOException {
    var path = new ArrayList<String>();
    path.add(CompanionDirectory.NAME);
    name.owner().ifPresent(owner -> path.add(owner.text()));
    path.add(name.filename());
    return SolveEvidence.artifact(jobs, entry.job().id(), path);
  }

  /// Uses the effective text of the staged design. The retained post-edit text must be the exact
  /// result of applying the offered splices to that text, including for a newly created file.
  private List<JsonValue> designFiles(EditorResult before, SolveEvidence proof) throws IOException {
    var files = new ArrayList<JsonValue>();
    var after = new LinkedHashMap<String, JsonValue>();
    var paths = new LinkedHashSet<>(before.sources().keySet());
    var libraries = before.metadata().orElseThrow().libraries().keySet();
    for (var file : DesignOffer.Retained.read(proof.acceptance())) {
      String path = file.path();
      var original = before.sources().get(path);
      var expected = file.fingerprint().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL);
      if (!fingerprint(original).equals(expected)) {
        throw new IllegalArgumentException("changed design destination " + path);
      }
      String refusal = Engine.refusedDesignFile(site, libraries, paths, path);
      if (!refusal.isEmpty()) throw new IllegalArgumentException(refusal);
      paths.add(path);
      String source = original == null ? "" : new String(original.bytes(), StandardCharsets.UTF_8);
      var text = ToolProjection.rewritten(source, (JsonArray) file.edits());
      if (after.putIfAbsent(path, new JsonString(text)) != null) {
        throw new IllegalArgumentException("repeated design destination " + path);
      }
      files.add(WorkerResult.designFile(site, file, version(path)));
      designs.put(path, text.getBytes(StandardCharsets.UTF_8));
    }
    if (!new JsonObject(after).equals(proof.after())) {
      throw new IllegalArgumentException("changed design text in the retained proposal");
    }
    return files;
  }

  /// The version is null for a closed file, including an earlier proposed file.
  private JsonValue version(String path) {
    var current = open.get(path);
    return current == null ? JsonNull.NULL : current.version();
  }

  /// Absence is a distinct guard from the fingerprint of an empty file.
  private static JsonValue fingerprint(EditorResult.@Nullable Source source) {
    return source == null
        ? JsonNull.NULL
        : new JsonString(Engine.guardedFingerprint(source.bytes()).text());
  }

  /// A missing target means the previous binding is no longer the one the job solved.
  static EditorResult.Element element(EditorResult result, String name) {
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals(name))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("missing solve target " + name));
  }
}
