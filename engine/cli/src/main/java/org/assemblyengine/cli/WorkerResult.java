package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;

/// Value-only acceptance facts carried across worker replacement for a completed job.
final class WorkerResult {
  static final String INVALID_STORE = "invalid solver store";

  private static final String STORE_MODIFIED = "store_modified";
  private static final int STAGED_CHUNK_BYTES = 1_048_576;
  private static final Set<OpenOption> NEW_ARTIFACT =
      Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);

  private WorkerResult() {}

  /// Whether the result itself is retained in the job directory.
  enum Retention {
    LIVE,
    SAVED
  }

  /// The retained generation, its binding when already read, and the effective text at one result
  /// request's take. Acceptance reads an absent binding from the retained checkpoint when needed.
  ///
  /// @param designs the text of design files read at the take, by path; a design file that is not
  ///   among them is read when the request is answered
  record Request(
      Delivery.Retained retained,
      Optional<ToolBinding> binding,
      Optional<ToolText.Current> current,
      Map<String, byte[]> staged,
      Map<String, ToolText.Current> designs) {
    /// A request against the store as it is on disk.
    Request(
        Delivery.Retained retained,
        Optional<ToolBinding> binding,
        Optional<ToolText.Current> current) {
      this(retained, binding, current, Map.of(), Map.of());
    }
  }

  /// What a job's success leaves: the facts acceptance needs and the design files its edits
  /// rewrite.
  record Done(JsonObject acceptance, List<DesignOffer> designs) {
    /// Copies the files.
    Done {
      designs = List.copyOf(designs);
    }
  }

  /// Binds one companion name to the exact bytes written to its job artifact.
  private record Companion(String name, String fingerprint) {
    private static Companion read(JsonValue value) {
      var companion = (JsonObject) value;
      return new Companion(text(companion, "name"), text(companion, "fingerprint"));
    }

    private JsonObject wire() {
      return new JsonObject(
          Map.of("name", new JsonString(name), "fingerprint", new JsonString(fingerprint)));
    }

    /// Projects one companion move using absolute file URIs.
    private JsonObject move(Path staged, Path target) {
      return new JsonObject(
          Map.of(
              "path",
              new JsonString(name),
              "oldUri",
              fileUri(staged.resolve(name)),
              "newUri",
              fileUri(target.resolve(name)),
              "fingerprint",
              new JsonString(fingerprint)));
    }
  }

  /// Retains the store guard and the fingerprints of the captured design and staged artifacts.
  record StoreAcceptance(
      String component,
      String fingerprint,
      String designFingerprint,
      String solutionFingerprint,
      List<Companion> companions) {

    static Optional<StoreAcceptance> read(JsonObject acceptance) {
      return Optional.ofNullable(acceptance.members().get("store"))
          .map(JsonObject.class::cast)
          .map(StoreAcceptance::decode);
    }

    /// Restores the guarded moves independently of the worker that captured the store.
    private static StoreAcceptance decode(JsonObject store) {
      var companions = (JsonArray) Objects.requireNonNull(store.members().get("companions"));
      return new StoreAcceptance(
          text(store, "component"),
          text(store, "fingerprint"),
          text(store, "designFingerprint"),
          text(store, "solutionFingerprint"),
          companions.elements().stream().map(Companion::read).toList());
    }

    /// Encodes the facts needed after a worker replacement.
    JsonObject wire() {
      var files = new JsonArray(companions.stream().<JsonValue>map(Companion::wire).toList());
      return new JsonObject(
          Map.of(
              "component", new JsonString(component),
              "fingerprint", new JsonString(fingerprint),
              "designFingerprint", new JsonString(designFingerprint),
              "solutionFingerprint", new JsonString(solutionFingerprint),
              "companions", files));
    }

    /// The acceptance guard checks current bytes, not the solver's immutable capture.
    String refusal(Path site, Map<String, byte[]> staged) {
      try {
        String current = SolverStore.fingerprint(site, component, staged);
        return fingerprint.equals(current) ? "" : STORE_MODIFIED;
      } catch (IOException | IllegalArgumentException _) {
        return STORE_MODIFIED;
      }
    }

    /// Groups the ordered companion moves under the registering component's guarded root.
    JsonObject edit(Path site, String file) {
      String directory = "data/stores/" + component;
      Path staged = site.resolve(companionPrefix(file));
      Path target = site.resolve(directory);
      var moves =
          companions.stream().<JsonValue>map(companion -> companion.move(staged, target)).toList();

      return new JsonObject(
          Map.of(
              "kind", new JsonString("solverStore"),
              "directory", new JsonString(directory),
              "fingerprint", new JsonString(fingerprint),
              "designFingerprint", new JsonString(designFingerprint),
              "solutionFingerprint", new JsonString(solutionFingerprint),
              "files", new JsonArray(moves)));
    }
  }

  /// Stages the complete envelope, retaining the destination precondition from the pinned binding.
  /// The design edits are checked first, so that a refused solution stages nothing.
  ///
  /// @param component the solver's component
  /// @param open the text of each document that was open when the solve started, which the design
  ///   edits are judged with
  /// @throws IllegalArgumentException when the solution is refused, with why
  static Done done(
      Path site,
      String job,
      ToolBinding binding,
      String name,
      String component,
      WorkerProblem problem,
      Solution solution,
      Map<String, EditorResult.Source> open)
      throws IOException {
    var companions = solution.storeFiles();
    var store = problem.storeFor(companions);

    var facts = binding.facts();
    var element =
        facts.elements().stream()
            .filter(value -> value.name().equals(name))
            .findFirst()
            .orElseThrow();
    byte[] context = problem.context(solution.member());
    ByteBuffer data = solution.data();
    byte[] payload = new byte[data.remaining()];
    data.get(payload);
    byte[] envelope = Engine.solvedEnvelope(context, payload);
    var solutionFingerprint = Fingerprint.of(envelope);
    String file = ".ae/jobs/" + job + "/solution";
    String destination = "data/solved/" + name + "." + solution.member().text();
    byte[] source = Objects.requireNonNull(binding.sources().get(element.start().path())).bytes();
    String designFingerprint = Fingerprint.of(source).text();
    var previous =
        facts.inputs().orElseThrow().stream()
            .filter(input -> input.kind().equals("data") && input.path().equals(destination))
            .findFirst()
            .flatMap(EditorResult.Input::digest);
    var designs = DesignOffer.of(site, binding, problem, name, component, solution, envelope, open);
    List<Companion> staged = stageGuarded(site, file, envelope, companions);

    var accepted = new LinkedHashMap<String, JsonValue>();
    accepted.put("element", new JsonString(name));
    accepted.put("path", new JsonString(element.start().path()));
    accepted.put("designFingerprint", new JsonString(designFingerprint));
    accepted.put("member", new JsonString(solution.member().text()));
    accepted.put(
        "previousFingerprint",
        previous
            .<JsonValue>map(digest -> new JsonString("sha256:" + digest))
            .orElse(JsonNull.NULL));
    accepted.put("solutionFingerprint", new JsonString(solutionFingerprint.text()));
    accepted.put("file", new JsonString(file));
    if (store.isPresent()) {
      var capture = store.orElseThrow();
      var guard =
          new StoreAcceptance(
              capture.component(),
              capture.fingerprint(),
              designFingerprint,
              solutionFingerprint.text(),
              staged);
      accepted.put("store", guard.wire());
    }
    if (!designs.isEmpty()) {
      var files = designs.stream().<JsonValue>map(DesignOffer::retained).toList();
      accepted.put(DesignOffer.ACCEPTANCE, new JsonArray(files));
    }
    return new Done(new JsonObject(accepted), designs);
  }

  /// Writes staged artifacts through directory handles so a changed path cannot redirect bytes.
  private static List<Companion> stageGuarded(
      Path site, String file, byte[] envelope, List<StoreFile> files) throws IOException {
    Path relative = Path.of(file);
    Path jobPath = Objects.requireNonNull(relative.getParent(), "solution needs a job directory");
    Path job = Objects.requireNonNull(jobPath.getFileName(), "job directory needs a name");
    Path name = Objects.requireNonNull(relative.getFileName(), "solution needs a file name");
    Path realSite = site.toRealPath();
    try (var directory = CompanionDirectory.openJob(realSite, job)) {
      List<Companion> companions =
          files.isEmpty()
              ? List.of()
              : stageCompanions(realSite.resolve(jobPath), directory, files);
      writeStaged(directory, name, ByteBuffer.wrap(envelope));
      return companions;
    }
  }

  /// Creates the companion directory only after all ancestors have been opened without links.
  private static List<Companion> stageCompanions(
      Path path, StoreDirectory job, List<StoreFile> files) throws IOException {
    Path child = Path.of(CompanionDirectory.NAME);
    if (stagedEntry(job, child).isPresent()) throw new FileAlreadyExistsException(child.toString());

    job.createChild(path, child);
    try (var directory = job.child(child)) {
      if (!directory.isEmpty()) throw new IOException("companion directory is not empty");
      var owned = files.stream().flatMap(file -> file.name().owner().stream()).findFirst();
      if (owned.isEmpty()) return writeCompanions(directory, directory, files);
      var owner = Path.of(owned.orElseThrow().text());
      directory.createChild(path.resolve(child), owner);
      try (var scoped = directory.child(owner)) {
        if (!scoped.isEmpty()) throw new IOException("owned companion directory is not empty");
        return writeCompanions(directory, scoped, files);
      }
    }
  }

  /// Checks a staging entry without mistaking a dangling symbolic link for a missing entry.
  private static Optional<BasicFileAttributes> stagedEntry(StoreDirectory directory, Path name)
      throws IOException {
    try {
      return Optional.of(directory.attributes(name));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    }
  }

  /// Hashes the same immutable bytes written to each companion, then orders their retained facts.
  private static List<Companion> writeCompanions(
      StoreDirectory directory, StoreDirectory scoped, List<StoreFile> files) throws IOException {
    var companions = new ArrayList<Companion>(files.size());
    var digest = SolverStore.sha256();
    for (var file : files) {
      ByteBuffer bytes = file.data();
      digest.update(bytes.mark());
      var name = file.name();
      writeStaged(
          name.owner().isPresent() ? scoped : directory, Path.of(name.filename()), bytes.reset());
      companions.add(new Companion(name.path(), SolverStore.finishFingerprint(digest)));
    }

    companions.sort(Comparator.comparing(Companion::name, CodePointOrder.INSTANCE));
    return companions;
  }

  /// Bounds the temporary buffer that channel writes may need for heap-backed bytes.
  static void writeStaged(StoreDirectory directory, Path file, ByteBuffer data) throws IOException {
    int end = data.limit();
    try (var channel = directory.channel(file, NEW_ARTIFACT)) {
      while (data.position() < end) {
        int offset = data.position();
        data.limit(offset + Math.min(end - offset, STAGED_CHUNK_BYTES));
        channel.write(data);
      }
    }
  }

  /// Lists the retained artifacts and diagnostics, excluding the worker's own result metadata.
  static JsonArray files(Path site, String job, Retention retention) throws IOException {
    Path directory = site.resolve(".ae/jobs").resolve(job);
    Path log = directory.resolve("worker.log");
    Path result = directory.resolve("result.json");
    Path review = directory.resolve("review.json");
    boolean saved = retention == Retention.SAVED;

    try (var paths = Files.walk(directory)) {
      return new JsonArray(
          paths
              .filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
              .filter(path ->
                  !path.equals(log) && !(saved && (path.equals(result) || path.equals(review))))
              .map(path -> site.relativize(path).toString().replace('\\', '/'))
              .sorted(CodePointOrder.INSTANCE)
              .<JsonValue>map(JsonString::new)
              .toList());
    }
  }

  private static String companionPrefix(String file) {
    return file.substring(0, file.lastIndexOf('/') + 1) + CompanionDirectory.NAME + "/";
  }

  /// Re-evaluates acceptance against the state captured when this particular result was taken.
  static JsonObject response(Path site, JsonObject record, Delivery.Retained retained)
      throws IOException {
    var current = takenText(site, record, retained);
    return response(site, record, new Request(retained, Optional.empty(), current));
  }

  /// Re-evaluates a standalone solve's acceptance against the checkpoint it solved, whose binding
  /// the solve already holds.
  static JsonObject response(
      Path site, JsonObject record, Delivery.Retained retained, ToolBinding binding)
      throws IOException {
    return response(site, record, retained, binding, Map.of(), Map.of());
  }

  /// Re-evaluates a solve of a run that solves every pending element, whose store and design files
  /// are those on disk with what earlier jobs of the run staged standing in place.
  static JsonObject response(
      Path site,
      JsonObject record,
      Delivery.Retained retained,
      ToolBinding binding,
      Map<String, byte[]> staged,
      Map<String, ToolText.Current> designs)
      throws IOException {
    Optional<ToolText.Current> current =
        record.members().get("acceptance") instanceof JsonObject facts
            ? Optional.ofNullable(designs.get(text(facts, "path")))
            : Optional.empty();
    if (current.isEmpty()) current = takenText(site, record, retained);
    return response(
        site, record, new Request(retained, Optional.of(binding), current, staged, designs));
  }

  /// The effective text of the accepted element's file at this take, when the record has
  /// acceptance.
  private static Optional<ToolText.Current> takenText(
      Path site, JsonObject record, Delivery.Retained retained) throws IOException {
    JsonValue acceptance = record.members().get("acceptance");
    return acceptance instanceof JsonObject facts
            && !SurveyOffer.offers(facts)
            && retained.load().isPresent()
        ? ToolText.read(site, text(facts, "path"), retained.load().orElseThrow().current())
        : Optional.empty();
  }

  /// Projects a waiting result using text captured at take, even if the solve ends later.
  static JsonObject response(Path site, JsonObject record, Request request) throws IOException {
    var result = new LinkedHashMap<>(record.members());
    JsonValue value = result.remove("acceptance");
    if (!(value instanceof JsonObject acceptance)) return new JsonObject(result);
    if (SurveyOffer.offers(acceptance)) {
      return SurveyOffer.response(site, result, acceptance, request);
    }
    String refusal = refusal(acceptance, request);
    if (!refusal.isEmpty()) return refused(result, refusal);
    var files = designFiles(site, acceptance, request);
    if (files.isEmpty()) return refused(result, "content_modified");
    var store = StoreAcceptance.read(acceptance);
    if (store.isPresent()) {
      String storeRefusal = store.orElseThrow().refusal(site, request.staged());
      if (!storeRefusal.isEmpty()) return refused(result, storeRefusal);
    }

    String destination =
        "data/solved/" + text(acceptance, "element") + "." + text(acceptance, "member");
    var changes = new ArrayList<JsonValue>();
    changes.add(
        new JsonObject(
            Map.of(
                "kind",
                new JsonString("solvedFile"),
                "oldUri",
                fileUri(site.resolve(text(acceptance, "file"))),
                "newUri",
                fileUri(site.resolve(destination)),
                "designUri",
                fileUri(site.resolve(text(acceptance, "path"))),
                "version",
                request.current().orElseThrow().version(),
                "designFingerprint",
                Objects.requireNonNull(acceptance.members().get("designFingerprint")),
                "previousFingerprint",
                Objects.requireNonNull(acceptance.members().get("previousFingerprint")),
                "solutionFingerprint",
                Objects.requireNonNull(acceptance.members().get("solutionFingerprint")))));
    store.ifPresent(guard -> changes.add(guard.edit(site, text(acceptance, "file"))));
    changes.addAll(files.orElseThrow());
    result.put("edit", new JsonObject(Map.of("documentChanges", new JsonArray(changes))));
    return new JsonObject(result);
  }

  /// The `designFile` entries of an offer, in code point order of path, or empty when the text of
  /// one of the files is no longer the captured one or a file to create exists.
  static Optional<List<JsonValue>> designFiles(Path site, JsonObject acceptance, Request request)
      throws IOException {
    var entries = new ArrayList<JsonValue>();
    for (var file : DesignOffer.Retained.read(acceptance)) {
      String path = file.path();
      var load = request.retained().load();
      JsonValue version = JsonNull.NULL;
      if (file.fingerprint().isEmpty()) {
        boolean open =
            load.isPresent() && ToolText.open(path, load.orElseThrow().current()).isPresent();
        if (open || Files.exists(site.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
          return Optional.empty();
        }
      } else {
        var taken = Optional.ofNullable(request.designs().get(path));
        if (taken.isEmpty() && load.isPresent()) {
          taken = designText(site, path, load.orElseThrow().current());
        }
        if (taken.isEmpty()
            || !Fingerprint.of(taken.orElseThrow().source().bytes())
                .text()
                .equals(file.fingerprint().orElseThrow())) return Optional.empty();
        version = taken.orElseThrow().version();
      }
      entries.add(
          new JsonObject(
              Map.of(
                  "kind",
                  new JsonString("designFile"),
                  "uri",
                  fileUri(site.resolve(path)),
                  "version",
                  version,
                  "fingerprint",
                  file.fingerprint().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL),
                  "edits",
                  file.edits())));
    }
    return Optional.of(entries);
  }

  /// The effective text of a design file, or none when no document is open for it and there is no
  /// file.
  private static Optional<ToolText.Current> designText(
      Path site, String path, Delivery.Current current) throws IOException {
    var open = ToolText.open(path, current);
    if (open.isPresent() || !Files.isRegularFile(site.resolve(path))) return open;
    return ToolText.read(site, path, current);
  }

  /// The effective text of every captured design file at a result request's take, since the files
  /// that a running solve will edit are not known until it ends.
  static Map<String, ToolText.Current> designs(
      Path site, ToolBinding binding, Delivery.Retained retained) throws IOException {
    var texts = new LinkedHashMap<String, ToolText.Current>();
    if (retained.load().isEmpty()) return texts;
    for (String path : binding.sources().keySet()) {
      designText(site, path, retained.load().orElseThrow().current())
          .ifPresent(text -> texts.put(path, text));
    }
    return texts;
  }

  /// Encodes the named file, without consulting the entry currently occupying its path.
  static JsonString fileUri(Path file) {
    String path = file.toAbsolutePath().toString().replace(java.io.File.separatorChar, '/');
    String escaped =
        java.net.URLEncoder.encode(path, java.nio.charset.StandardCharsets.UTF_8)
            .replace("%2F", "/")
            .replace("+", "%20");
    return new JsonString((path.startsWith("/") ? "file://" : "file:///") + escaped);
  }

  static JsonObject refused(Map<String, JsonValue> result, String reason) {
    result.put("refused", new JsonObject(Map.of("reason", new JsonString(reason))));
    return new JsonObject(result);
  }

  /// Captures the target's effective text before a running result begins waiting.
  static Optional<ToolText.Current> current(
      Path site, ToolBinding binding, String name, Delivery.Retained retained) throws IOException {
    var target =
        binding.facts().elements().stream()
            .filter(element -> element.name().equals(name))
            .findFirst()
            .orElseThrow();
    return retained.load().isPresent()
        ? ToolText.read(site, target.start().path(), retained.load().orElseThrow().current())
        : Optional.empty();
  }

  /// Applies the acceptance refusal order without reloading authoring code or recompiling text.
  private static String refusal(JsonObject acceptance, Request request) {
    String path = text(acceptance, "path");
    var load = request.retained().load();
    // A binding the caller holds is the one this checkpoint reads to, and reading a large
    // checkpoint again costs as much memory as the whole capture.
    var binding =
        request.binding().or(() -> load.flatMap(Delivery.Load::checkpoint).map(ToolBinding::read));
    if (load.isPresent() && load.orElseThrow().current().syntax().contains(path)) return "syntax";
    if (binding.flatMap(ToolBinding::metadata).stream()
        .anyMatch(metadata ->
            metadata.libraries().keySet().stream().anyMatch(root -> path.startsWith(root + "/"))))
      return "locked_library";
    if (binding.isEmpty()
        || binding.orElseThrow().facts().elements().stream()
            .noneMatch(element -> element.name().equals(text(acceptance, "element"))))
      return "unknown_element";
    if (request.current().isEmpty()
        || !Fingerprint.of(request.current().orElseThrow().source().bytes())
            .text()
            .equals(text(acceptance, "designFingerprint"))) return "content_modified";
    return "";
  }

  static String text(JsonObject object, String name) {
    return ((JsonString) Objects.requireNonNull(object.members().get(name))).value();
  }
}
