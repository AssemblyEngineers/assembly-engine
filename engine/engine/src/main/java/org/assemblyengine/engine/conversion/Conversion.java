package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ConversionOutcome;
import org.assemblyengine.engine.command.ConversionPreview;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.Projection;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.FileDurability;
import org.assemblyengine.engine.sync.Servers;
import org.jspecify.annotations.Nullable;

/// Read-only preparation of an explicit conversion of a single original site.
public final class Conversion {
  private Conversion() {}

  /// Recheck the preview under the exclusive index lock before publishing any input change.
  public static JsonObject convert(Path root, String assembly, String confirmation)
      throws EngineIoException {
    return convert(root, assembly, confirmation, FileDurability.SYSTEM);
  }

  /// Confirm and report against the inventory rechecked under the index lock.
  public static ConversionOutcome convertWithProgress(
      Path root, String assembly, String confirmation, Progress progress) throws EngineIoException {
    return convert(root, assembly, confirmation, FileDurability.SYSTEM, progress);
  }

  /// Use the supplied persistence boundary for every write in this conversion.
  public static JsonObject convert(
      Path root, String assembly, String confirmation, FileDurability disk)
      throws EngineIoException {
    return convert(root, assembly, confirmation, disk, (_, _) -> {}).result();
  }

  /// Prepare twice so that a stale confirmation cannot start a transaction or a counter.
  private static ConversionOutcome convert(
      Path root, String assembly, String confirmation, FileDurability disk, Progress progress)
      throws EngineIoException {
    try {
      var initial = prepare(root, assembly);
      String refusal = refusal(initial.preview(), confirmation);
      if (!refusal.isEmpty()) return refused(refusal);
      LedgerRestore.checkSupport(initial.root(), initial.inputs().entries());
      try (var accept = AcceptLock.acquire(initial.root(), disk);
          var ledgers = LedgerLocks.acquire(initial.root());
          var lock = OperationLock.acquire(initial.root(), disk)) {
        var temporary = new ArrayList<>(lock.temporary());
        temporary.addAll(accept.created());
        var current = prepare(initial.root(), assembly, temporary, ledgers);
        refusal = refusal(current.preview(), confirmation);
        if (!refusal.isEmpty()) return refused(refusal);
        var before = current.inputs().entries();
        accept.verify(current.root());
        var after = Baseline.entries(current.target(), before, current.archive());
        requireSpace(current.root(), after);
        var journal =
            new Journal(
                current.root(), Journal.Direction.CONVERT, before, after, lock.temporary(), disk);
        new Transaction(journal, _ -> {}, progress).convert(current, lock.lock());
        progress.reached(before.size(), before.size());
        return result("converted", "The converted world is ready.");
      }
    } catch (WorldView.Invalid blocked) {
      if (originalHeaderFinding(blocked)) {
        return refused(blocked, blocked.path() + "  " + headerReason(blocked));
      }
      return refused(blocked);
    } catch (IOException failure) {
      throw new EngineIoException(".", "Converting the original files", failure);
    }
  }

  /// Examine the checked archive and immutable conversion inventory without acquiring locks.
  public static JsonObject undoPreview(Path root) throws EngineIoException {
    return undoReview(root).result();
  }

  /// Count restored files from the archive, including files retired by conversion.
  public static ConversionPreview undoReview(Path root) throws EngineIoException {
    var blocked = conflict(root);
    if (blocked.isPresent()) {
      var result = blockedPreview(root, null, blocked.orElseThrow());
      return new ConversionPreview(result, 0, 0, blocked);
    }
    try {
      var proposal = Undo.prepare(root);
      var result = envelope(proposal.layout().root(), proposal.preview());
      var created = (JsonArray) Objects.requireNonNull(proposal.preview().members().get("create"));
      var files = new java.util.LinkedHashSet<String>();
      for (var entry : proposal.after()) {
        if (entry.fingerprint().isPresent()) files.add(entry.path());
      }
      int count = 0;
      for (var path : created.elements()) {
        if (files.contains(((JsonString) path).value())) count++;
      }
      return new ConversionPreview(result, count, stagingBytes(proposal.after()), Optional.empty());
    } catch (WorldView.Invalid refusal) {
      return new ConversionPreview(blockedPreview(root, null, refusal), 0, 0, Optional.of(refusal));
    } catch (IOException failure) {
      throw new EngineIoException(".", "Preparing undo", failure);
    }
  }

  /// Refuse changes made since conversion, including history and generated files.
  public static JsonObject undo(Path root, String confirmation) throws EngineIoException {
    return undo(root, confirmation, (_, _) -> {}).result();
  }

  /// Count the inputs of the undo, including entries absent from the original archive.
  public static ConversionOutcome undo(Path root, String confirmation, Progress progress)
      throws EngineIoException {
    var blocked = conflict(root);
    if (blocked.isPresent()) return refused(blocked.orElseThrow());
    try {
      var initial = Undo.prepare(root);
      String refusal = refusal(initial.preview(), confirmation);
      if (!refusal.isEmpty()) return refused(refusal);
      LedgerRestore.checkSupport(initial.layout().root(), initial.after());
      try (var accept = AcceptLock.acquire(initial.layout().root(), FileDurability.SYSTEM);
          var lock = OperationLock.acquire(initial.layout().root())) {
        var current = Undo.prepare(initial.layout().root());
        accept.verify(current.layout().root());
        refusal = refusal(current.preview(), confirmation);
        if (!refusal.isEmpty()) return refused(refusal);
        requireSpace(current.layout().root(), current.after());
        var journal =
            new Journal(
                current.layout().root(),
                Journal.Direction.UNDO,
                current.before(),
                current.after(),
                lock.temporary());
        new Transaction(journal, _ -> {}, progress)
            .undo(new Fingerprint(current.layout().legacyHistory().orElseThrow().archive()));
        progress.reached(journal.before.size(), journal.before.size());
        return result(
            "restored", "Original files restored. Blocks and server records are unchanged.");
      }
    } catch (WorldView.Invalid refusal) {
      return refused(refusal);
    } catch (IOException failure) {
      throw new EngineIoException(".", "Restoring the original files", failure);
    }
  }

  /// Recover an interrupted operation using the recorded decision under the original index lock.
  public static JsonObject recover(Path directory) throws EngineIoException {
    return recover(directory, (_, _) -> {}).result();
  }

  /// Recovery reports only an inventory bound to the interrupted operation.
  public static ConversionOutcome recover(Path directory, Progress progress)
      throws EngineIoException {
    try {
      Path root = directory.toRealPath();
      OpenedWorld.checkActivation(root);
      AcceptLock.checkPending(root);
      Path sibling = root.resolveSibling("." + root.getFileName() + Journal.MARKER);
      if (!Files.notExists(Completion.path(root), LinkOption.NOFOLLOW_LINKS)) {
        Completion.recover(root, _ -> {}, progress);
        return result("recovered", "Finished the verified conversion cleanup.");
      }
      if (Files.notExists(sibling, LinkOption.NOFOLLOW_LINKS)
          && Files.notExists(root.resolve(Journal.MARKER), LinkOption.NOFOLLOW_LINKS)
          && Files.notExists(root.resolve(Journal.FENCE), LinkOption.NOFOLLOW_LINKS)) {
        WorldLayout.checkOriginal(root);
        return result("settled", "No interrupted conversion or undo.");
      }
      var initial = Journal.read(root);
      try (var accept = AcceptLock.recover(root, initial.originalAccept());
          var lock = OperationLock.acquire(root)) {
        var journal = Journal.read(root);
        accept.verify(root);
        lock.resume(journal.temporary);
        var ledgers = LedgerLocks.recover(journal);
        try (ledgers) {
          new Transaction(journal, _ -> {}, progress).recover();
        }
        progress.reached(journal.before.size(), journal.before.size());
        return result("recovered", "Recovered the recorded operation.");
      }
    } catch (WorldView.Invalid blocked) {
      return refused(blocked);
    } catch (IOException failure) {
      throw new EngineIoException(".", "Recovering conversion", failure);
    }
  }

  /// Reject a stale confirmation independently of the volatile envelope fields.
  private static String refusal(JsonObject preview, String confirmation) {
    if (!Fingerprint.of(preview).text().equals(confirmation))
      return "Preview changed. Review it again.";
    if (preview.members().get("refusals") instanceof JsonArray refused
        && !refused.elements().isEmpty()) {
      return "Resolve the findings in the preview before confirming.";
    }
    return "";
  }

  /// Space is observed again under the lock and never enters the fingerprint.
  private static void requireSpace(Path root, List<ArchiveEntry> entries) throws IOException {
    if (Files.getFileStore(root.getParent()).getUsableSpace() < stagingBytes(entries)) {
      throw new IOException("Insufficient staging space.");
    }
  }

  private static long stagingBytes(List<ArchiveEntry> entries) {
    long bytes = 0;
    for (var entry : entries) bytes = Math.addExact(bytes, entry.size());
    return bytes;
  }

  private static ConversionOutcome result(String status, String reason) {
    return new ConversionOutcome(statement(status, reason), Optional.empty());
  }

  private static JsonObject statement(String status, String reason) {
    return new JsonObject(
        Map.of("status", new JsonString(status), "reason", new JsonString(reason)));
  }

  /// Refuse for a reason that is about the whole world rather than one of its files.
  private static ConversionOutcome refused(String reason) {
    return refused(new WorldView.Invalid(".", reason));
  }

  private static ConversionOutcome refused(WorldView.Invalid blocked) {
    return refused(blocked, Objects.requireNonNull(blocked.getMessage()));
  }

  private static ConversionOutcome refused(WorldView.Invalid blocked, String reason) {
    return new ConversionOutcome(statement("refused", reason), Optional.of(blocked));
  }

  private static boolean originalHeaderFinding(WorldView.Invalid blocked) {
    return blocked.path().equals(Language.SITE_FILE) && blocked.finding().isPresent();
  }

  /// The preview supplies the path separately. Explain the finding using the bytes that failed.
  private static String headerReason(WorldView.Invalid blocked) {
    var finding = blocked.finding().orElseThrow();
    var files = blocked.source().map(bytes -> Map.of(blocked.path(), bytes)).orElse(Map.of());
    var explanation = new FindingContext(FindingContext.sources(files)).explain(finding);
    String location = "";
    if (finding.place() instanceof Place.Position at) {
      location = " (line " + at.line() + ", column " + at.column() + ")";
    }
    String reason = finding.code().text() + location + " " + explanation.summary();
    if (explanation.steps().isEmpty()) return reason;
    return reason + "  help: " + explanation.steps().getFirst().text();
  }

  /// Only the competing header gets a refusal here. Other invalid layouts retain their normal
  /// handling in undo preparation.
  private static Optional<WorldView.Invalid> conflict(Path root) {
    try {
      OpenedWorld.checkActivation(root);
      WorldLayout.checkOriginal(root);
      AcceptLock.checkPending(root);
      return Optional.empty();
    } catch (WorldView.Invalid blocked) {
      return Optional.of(blocked);
    }
  }

  /// Return the confirmation object and its digest. Host and client observations are separate.
  public static JsonObject preview(Path root, String assembly) throws EngineIoException {
    return review(root, assembly).result();
  }

  /// The target contains the generated files and the archive in addition to moved inputs.
  public static ConversionPreview review(Path root, String assembly) throws EngineIoException {
    try {
      var proposal = prepare(root, assembly);
      var result = envelope(proposal.root(), proposal.preview());
      var target = proposal.target();
      int created = target.generated().size() + 1;
      var after = Baseline.entries(target, proposal.inputs().entries(), proposal.archive());
      return new ConversionPreview(result, created, stagingBytes(after), Optional.empty());
    } catch (WorldView.Invalid blocked) {
      var result = blockedPreview(root, assembly, blocked);
      return new ConversionPreview(result, 0, 0, Optional.of(blocked));
    } catch (IOException failure) {
      throw new EngineIoException(".", "Preparing conversion", failure);
    }
  }

  /// Keep the preview envelope but offer no moves or restoration from an ambiguous tree.
  private static JsonObject blockedPreview(
      Path root, @Nullable String assembly, WorldView.Invalid blocked) {
    var findings = new Findings();
    String reason =
        assembly != null && originalHeaderFinding(blocked)
            ? headerReason(blocked)
            : Objects.requireNonNull(blocked.getMessage());
    findings.refuse(blocked.path(), reason);
    var fields = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    fields.put("format", new JsonInteger(2));
    fields.put("operation", new JsonString(assembly == null ? "undo" : "convert"));
    fields.put("root", new JsonString(root.toAbsolutePath().normalize().toString()));
    fields.put("assembly", assembly == null ? JsonNull.NULL : new JsonString(assembly));
    fields.put("inputs", new JsonObject(Map.of()));
    fields.put("moves", paths(List.of()));
    fields.put("create", paths(List.of()));
    fields.put("remove", paths(List.of()));
    fields.put("unchanged", paths(List.of()));
    fields.put(
        "archive",
        new JsonObject(
            Map.of("path", new JsonString(UndoArchive.ARCHIVE), "bytes", JsonNull.NULL)));
    fields.put("outputs", assembly == null ? new JsonObject(Map.of()) : outputs(assembly));
    fields.put("names", new JsonObject(Map.of()));
    fields.put("plan", new PlanCheck(Optional.empty()).summary());
    fields.put("warnings", findings.warnings());
    fields.put("refusals", findings.refusals());
    fields.put("undo", new JsonString("Undo is unavailable."));
    fields.put("block_writes", new JsonInteger(0));
    fields.put("server_changes", JsonBoolean.FALSE);
    describeConflict(root, fields);
    return envelope(root.toAbsolutePath(), new JsonObject(fields));
  }

  /// Header labels are descriptive only. A malformed input must never hide the refusal.
  private static void describeConflict(Path root, Map<String, JsonValue> fields) {
    try {
      var inputs = new ArrayList<ArchiveEntry>();
      for (String path : List.of("site.ae", "world.ae", ".ae-world/format.json", Baseline.PATH)) {
        if (Files.isRegularFile(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
          inputs.add(ArchiveEntry.inspect(root, path));
        }
      }
      fields.put("inputs", fingerprints(inputs));
      Path archive = root.resolve(UndoArchive.ARCHIVE);
      if (Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
        fields.put(
            "archive",
            new JsonObject(
                Map.of(
                    "path",
                    new JsonString(UndoArchive.ARCHIVE),
                    "bytes",
                    new JsonInteger(Files.size(archive)))));
      }
      if (Files.notExists(root.resolve("site.ae"), LinkOption.NOFOLLOW_LINKS)) {
        fields.put("world", JsonNull.NULL);
        fields.put("dimension", JsonNull.NULL);
        return;
      }
      var original = Headers.original("site.ae", Files.readAllBytes(root.resolve("site.ae")));
      fields.put("world", new JsonString(original.name()));
      fields.put("dimension", new JsonString(original.dimension()));
      if (fields.get("assembly") == JsonNull.NULL
          && CanonicalJson.read(Files.readAllBytes(root.resolve(".ae-world/format.json")))
              instanceof ReadResult.Accepted accepted
          && accepted.value() instanceof JsonObject format
          && format.members().get("legacy") instanceof JsonObject legacy
          && legacy.members().get("assembly") instanceof JsonString name) {
        fields.put("assembly", name);
      }
    } catch (IOException | IllegalArgumentException _) {
      fields.put("world", JsonNull.NULL);
      fields.put("dimension", JsonNull.NULL);
    }
  }

  /// Inputs and derived bytes belong to one observation of the source.
  record Proposal(
      Path root,
      SiteInventory inputs,
      Projection target,
      ArchiveEntry archive,
      PlanCheck plan,
      Optional<org.assemblyengine.engine.editor.EditorResult> source,
      JsonObject preview) {}

  /// Confirmations must use the same calculation under the operation lock.
  static Proposal prepare(Path directory, String assembly) throws IOException {
    Path absolute = directory.toAbsolutePath();
    if (!absolute.equals(absolute.normalize())
        || !Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)
        || absolute.getParent() == null) {
      throw new IOException("Expected a canonical and unambiguous source directory.");
    }
    Path root = absolute.toRealPath();
    OpenedWorld.checkActivation(root);
    WorldLayout.checkOriginal(root);
    AcceptLock.checkPending(root);
    if (Files.isRegularFile(root.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)
        && Files.notExists(root.resolve("site.ae"), LinkOption.NOFOLLOW_LINKS)) {
      OpenedWorld.checkFence(root);
      throw new WorldView.Invalid(
          "world.ae", "This folder is already a world. Run ae world inspect to see it.");
    }
    ElementScope.of(assembly);
    try (var ledgers = LedgerLocks.acquire(root)) {
      return prepare(root, assembly, List.of(), ledgers);
    }
  }

  /// The only exception to the exact input set is the lock created by this same operation.
  private static Proposal prepare(
      Path root, String assembly, List<String> temporary, LedgerLocks ledgers) throws IOException {
    WorldLayout.checkOriginal(root);
    var inputs = SiteInventory.original(root, assembly);
    ledgers.check(root, inputs.entries());
    inputs.omitTemporary(temporary);
    var findings = new Findings();
    for (String path : inputs.gaps()) {
      findings.warn(path, "Earlier job removed after a terminal solve refusal.");
    }
    for (String path : inputs.refusals()) {
      if (path.equals(IndexReader.PENDING)) {
        findings.refuse(path, "Finish the pending index update with ae 0.5.2 first.");
      } else {
        findings.refuse(path, "Conflicting path or unfinished operation.");
      }
    }
    Path sibling = root.resolveSibling("." + root.getFileName() + ".ae-conversion");
    if (!Files.notExists(sibling, LinkOption.NOFOLLOW_LINKS)) {
      findings.refuse(
          sibling.getFileName().toString(), "Interrupted operation. Run ae world recover.");
    }
    if (!Files.notExists(Completion.path(root), LinkOption.NOFOLLOW_LINKS)) {
      findings.refuse(
          Completion.path(root).getFileName().toString(),
          "Interrupted operation. Run ae world recover.");
    }
    var original = OpenedWorld.originalHeader(Files.readAllBytes(root.resolve("site.ae")));
    var target = new Projection(original, assembly, inputs.entries());
    target.retain(inputs.retained());
    var archive = UndoArchive.describe(root, inputs.entries());
    var legacy = new LegacyEvidence(root, assembly, inputs, findings);
    PlanCheck plan = new PlanCheck(Optional.empty());
    Optional<org.assemblyengine.engine.editor.EditorResult> source = Optional.empty();
    if (!findings.refused()) {
      source = Optional.of(SourceEvidence.read(root, assembly, inputs, target, legacy, findings));
      plan = PlanCheck.original(root, original.dimension(), inputs, findings);
    }
    legacy.publish(target, original.name(), archive.fingerprint().orElseThrow().text());
    Baseline.publish(target, inputs.entries(), archive, original.name());
    RepositoryRules.inspect(root, target, findings);
    findings.warn(
        ".", "Close other copies of ae. A separate copy can still change the same blocks.");
    var preview =
        object(root, assembly, original, inputs, target, archive, legacy.names(), plan, findings);
    return new Proposal(root, inputs, target, archive, plan, source, preview);
  }

  /// The stable facts cover the inputs and every destination, including empty directories.
  private static JsonObject object(
      Path root,
      String assembly,
      Headers.Original original,
      SiteInventory inputs,
      Projection target,
      ArchiveEntry archive,
      JsonObject names,
      PlanCheck plan,
      Findings findings) {
    var fields = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    fields.put("format", new JsonInteger(2));
    fields.put("operation", new JsonString("convert"));
    fields.put("root", new JsonString(root.toString()));
    fields.put("world", new JsonString(original.name()));
    fields.put("assembly", new JsonString(assembly));
    fields.put("dimension", new JsonString(original.dimension()));
    fields.put("inputs", fingerprints(inputs.entries()));
    fields.put("moves", moves(target.moves()));
    fields.put("create", created(target));
    fields.put("remove", paths(target.remove()));
    fields.put("unchanged", paths(target.unchanged()));
    fields.put(
        "archive",
        new JsonObject(
            Map.of(
                "path", new JsonString(archive.path()), "bytes", new JsonInteger(archive.size()))));
    fields.put("outputs", outputs(assembly));
    fields.put("names", names);
    fields.put("plan", plan.summary());
    fields.put("warnings", findings.warnings());
    fields.put("refusals", findings.refusals());
    fields.put(
        "undo",
        new JsonString(
            "Undo restores files only and ends at the first change to the world's files, including a design edit. Opening the world doesn't count."));
    fields.put("block_writes", new JsonInteger(0));
    fields.put("server_changes", JsonBoolean.FALSE);
    return new JsonObject(fields);
  }

  /// A directory is a present input with a null digest.
  static JsonObject fingerprints(List<ArchiveEntry> entries) {
    var files = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    for (var entry : entries) {
      files.put(
          entry.path(),
          entry
              .fingerprint()
              .<JsonValue>map(value -> new JsonString(value.text()))
              .orElse(JsonNull.NULL));
    }
    return new JsonObject(files);
  }

  static JsonArray paths(List<String> paths) {
    return new JsonArray(paths.stream().<JsonValue>map(JsonString::new).toList());
  }

  /// Each pair names the input and its intended destination in code point order.
  static JsonArray moves(Map<String, String> paths) {
    return new JsonArray(
        paths.entrySet().stream()
            .<JsonValue>map(entry ->
                new JsonArray(
                    List.of(new JsonString(entry.getKey()), new JsonString(entry.getValue()))))
            .toList());
  }

  /// Generated files and parent directories that have no original counterpart.
  private static JsonArray created(Projection target) {
    var paths = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(target.directories());
    paths.removeAll(target.moves().values());
    paths.addAll(target.generated().keySet());
    paths.add(UndoArchive.ARCHIVE);
    return paths(List.copyOf(paths));
  }

  /// The output locations a new command uses, even when its store is still empty.
  static JsonObject outputs(String assembly) {
    return new JsonObject(
        Map.of(
            "plans",
            new JsonString(".ae-world/plans"),
            "receipts",
            new JsonString(".ae-world/history/entries"),
            "snapshots",
            new JsonString(".ae-world/snapshots"),
            "reviews",
            new JsonString(".ae-world/reviews"),
            "solves",
            new JsonString(assembly + "/data/solved"),
            "ownership",
            new JsonString(".ae-world/ownership")));
  }

  /// Only the preview is hashed. Space and configured targets can change independently.
  static JsonObject envelope(Path root, JsonObject preview) {
    JsonValue available;
    try {
      available = new JsonInteger(Files.getFileStore(root.getParent()).getUsableSpace());
    } catch (IOException _) {
      available = JsonNull.NULL;
    }
    return new JsonObject(
        Map.of(
            "preview",
            preview,
            "fingerprint",
            new JsonString(Fingerprint.of(preview).text()),
            "server",
            servers(root),
            "free_bytes",
            available,
            "client_refusals",
            new JsonArray(List.of())));
  }

  /// Expose only configured names. A preview never connects to a server or includes a key.
  private static JsonValue servers(Path root) {
    Path path = root.resolve("servers.json");
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return JsonNull.NULL;
    try {
      var result = Servers.read(Files.readAllBytes(path));
      if (result instanceof Reading.Accepted<Servers.Accepted> read) {
        var names = new ArrayList<String>(read.value().servers().keySet());
        names.sort(CodePointOrder.INSTANCE);
        return paths(names);
      }
    } catch (IOException _) {
      return JsonNull.NULL;
    }
    return JsonNull.NULL;
  }
}
