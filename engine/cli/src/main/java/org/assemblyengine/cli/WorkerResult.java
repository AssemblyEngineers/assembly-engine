package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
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
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;

/// Value-only acceptance facts carried across worker replacement for a completed job.
final class WorkerResult {
  static final String INVALID_STORE = "invalid solver store";

  /// The member of a retained acceptance that lists the solved files after the first.
  private static final String OTHER_MEMBERS = "others";

  private static final String STORE_MODIFIED = "store_modified";
  private static final int STAGED_CHUNK_BYTES = 1_048_576;
  static final Set<OpenOption> NEW_ARTIFACT =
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
  record Done(JsonObject acceptance, List<DesignOffer> designs, JsonObject reviewAnswers) {
    /// Copies the files.
    Done {
      designs = List.copyOf(designs);
    }
  }

  /// Binds one companion name to the exact bytes written to its job artifact.
  record Companion(String name, String fingerprint) {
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
    JsonObject edit(Path site, String file, String element) {
      String directory = WorkerBinding.visibleData(element, "data/stores/" + component);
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

  /// Stages the complete envelope of each solved member the solution answers for, retaining the
  /// destination preconditions from the pinned binding. The design edits are checked first, so that
  /// a refused solution stages nothing.
  ///
  /// @param component the solver's component
  /// @param open the text of each document that was open when the solve started, which the design
  ///   edits are judged with
  /// @throws IllegalArgumentException when the solution is refused, with why, or when not all of
  ///   its files can be staged
  static Done done(
      JobPaths jobs,
      String job,
      ToolBinding binding,
      String name,
      String component,
      WorkerProblem problem,
      Solution solution,
      Map<String, EditorResult.Source> open)
      throws IOException {
    problem.checkValues(solution);
    var companions = solution.storeFiles();
    var store = problem.storeFor(companions);

    var facts = binding.facts();
    var element =
        facts.elements().stream()
            .filter(value -> value.name().equals(name))
            .findFirst()
            .orElseThrow();
    problem.prepareLinks(solution.edits());
    var proposed = proposed(name, problem, solution);
    byte[] source = Objects.requireNonNull(binding.sources().get(element.start().path())).bytes();
    String designFingerprint = Fingerprint.of(source).text();
    var designs =
        DesignOffer.of(
            jobs.root(), binding, problem, name, component, proposed, solution.edits(), open);
    var links = problem.linkEvidence();
    if (problem.linkProposal().isPresent()) {
      // Binding the printed additions determines the continuing answer for every solved member.
      proposed = proposed(name, problem, solution);
    }
    var current = problem.currentInputs();
    var view = problem.proposedEvidence();
    var review = problem.reviewAnswers();
    var ownership = review.members().get("ownership");
    boolean guardedOwnership =
        ownership instanceof JsonObject answers
            && (answers.members().containsKey("originalBlocks")
                || answers.members().containsKey(WholeOwnership.KEY));
    var newElementProtections = problem.newElementProtectionEvidence();
    if (current.isPresent()
        || links.isPresent()
        || view.isPresent()
        || guardedOwnership
        || newElementProtections.isPresent()) {
      refuseUnreadable(name, facts, proposed);
    }
    List<Companion> staged = stage(jobs, job, proposed, companions);

    var accepted = new LinkedHashMap<String, JsonValue>();
    var values =
        proposed.stream()
            .map(file -> Engine.solvedValues(file.envelope().bytes()))
            .flatMap(Optional::stream)
            .<JsonValue>map(record -> record.encode())
            .toList();
    if (!values.isEmpty()) accepted.put("publishedValues", new JsonArray(values));
    if (guardedOwnership) accepted.put("ownership", ownership);
    links.ifPresent(evidence -> accepted.put("links", evidence));
    view.ifPresent(evidence -> accepted.put("proposed", evidence));
    current.ifPresent(evidence -> accepted.put("currentInputs", evidence));
    newElementProtections.ifPresent(rows -> accepted.put("protectionsForNewElement", rows));
    accepted.put("element", new JsonString(name));
    accepted.put("path", new JsonString(element.start().path()));
    accepted.put("designFingerprint", new JsonString(designFingerprint));
    var first = retained(facts, name, jobs.relative(job), proposed, 0);
    accepted.putAll(first.members());
    var others = new ArrayList<JsonValue>();
    for (int index = 1; index < proposed.size(); index++) {
      others.add(retained(facts, name, jobs.relative(job), proposed, index));
    }
    if (!others.isEmpty()) accepted.put(OTHER_MEMBERS, new JsonArray(others));
    if (store.isPresent()) {
      var capture = store.orElseThrow();
      var guard =
          new StoreAcceptance(
              capture.component(),
              capture.fingerprint(),
              designFingerprint,
              text(first, "solutionFingerprint"),
              staged);
      accepted.put("store", guard.wire());
    }
    if (!designs.isEmpty()) {
      var files = designs.stream().<JsonValue>map(DesignOffer::retained).toList();
      accepted.put(DesignOffer.ACCEPTANCE, new JsonArray(files));
    }
    return new Done(new JsonObject(accepted), designs, review);
  }

  /// A served job may have started on an unreadable previous answer. A guarded replacement must
  /// preserve it, even if the solver never read its history.
  private static void refuseUnreadable(
      String name, ToolBinding.Facts facts, List<DesignRewrite.SolvedFile> proposed) {
    var data = facts.authoring().orElseThrow().data();
    for (var file : proposed) {
      var previous = data.get(WorkerBinding.visibleData(name, file.path()));
      if (previous == null) continue;
      try {
        Engine.solvedPayload(previous.bytes(), file.member());
      } catch (IllegalStateException invalid) {
        throw new IllegalArgumentException(
            name + " has unreadable solved file " + file.path(), invalid);
      }
    }
  }

  /// The solved files a solution proposes: that of its first member, then those of the others in
  /// code point order of their names, which is the order of the offer.
  private static List<DesignRewrite.SolvedFile> proposed(
      String element, WorkerProblem problem, Solution solution) {
    var proposed = new ArrayList<DesignRewrite.SolvedFile>();
    proposed.add(proposed(element, problem, solution.member(), solution.data()));
    solution.others().stream()
        .sorted(Comparator.comparing(other -> other.member().text(), CodePointOrder.INSTANCE))
        .forEach(other -> proposed.add(proposed(element, problem, other.member(), other.data())));
    return proposed;
  }

  /// One solved file, whose envelope records the context of this solve for its member.
  private static DesignRewrite.SolvedFile proposed(
      String element, WorkerProblem problem, Name member, ByteBuffer data) {
    byte[] context = problem.context(member);
    byte[] payload = new byte[data.remaining()];
    data.get(payload);
    return new DesignRewrite.SolvedFile(
        member.text(),
        destination(element, member.text()),
        new EditorResult.Source(problem.envelope(member, context, payload)));
  }

  static String destination(String element, String member) {
    return "data/solved/" + WorkerBinding.local(element) + "." + member;
  }

  /// The name of a solved file in the job directory. The first keeps the name a solution of one
  /// member has, and the others add their member so that no two share one.
  private static String stagedName(List<DesignRewrite.SolvedFile> proposed, int index) {
    return index == 0 ? "solution" : "solution." + proposed.get(index).member();
  }

  /// What a retained acceptance keeps of one solved file.
  private static JsonObject retained(
      ToolBinding.Facts facts,
      String element,
      String directory,
      List<DesignRewrite.SolvedFile> proposed,
      int index) {
    var file = proposed.get(index);
    var previous =
        facts.inputs().orElseThrow().stream()
            .filter(input ->
                input.kind().equals("data")
                    && input.path().equals(WorkerBinding.visibleData(element, file.path())))
            .findFirst()
            .flatMap(EditorResult.Input::digest);
    return new JsonObject(
        Map.of(
            "member",
            new JsonString(file.member()),
            "previousFingerprint",
            previous
                .<JsonValue>map(digest -> new JsonString("sha256:" + digest))
                .orElse(JsonNull.NULL),
            "solutionFingerprint",
            new JsonString(Fingerprint.of(file.envelope().bytes()).text()),
            "file",
            new JsonString(directory + stagedName(proposed, index))));
  }

  /// Writes staged artifacts through directory handles so a changed path cannot redirect bytes. A
  /// solution is offered whole or not at all, so when one of its files cannot be written, what this
  /// job wrote is removed and the solution is refused, which fails the job and not its worker.
  static List<Companion> stage(
      Path site, String job, List<DesignRewrite.SolvedFile> proposed, List<StoreFile> files)
      throws IOException {
    return stage(JobPaths.original(site), job, proposed, files);
  }

  /// Keep the pinned filesystem path and the visible result in the same job namespace.
  static List<Companion> stage(
      JobPaths jobs, String job, List<DesignRewrite.SolvedFile> proposed, List<StoreFile> files)
      throws IOException {
    String staging = files.isEmpty() ? stagedName(proposed, 0) : CompanionDirectory.NAME;
    try (var directory = CompanionDirectory.openJob(jobs, Path.of(job))) {
      Path jobPath = jobs.directory(job).toRealPath();
      var staged = new StagedArtifacts(directory);
      try {
        List<Companion> companions =
            files.isEmpty() ? List.of() : stageCompanions(jobPath, directory, staged, files);
        for (int index = 0; index < proposed.size(); index++) {
          staging = stagedName(proposed, index);
          var envelope = ByteBuffer.wrap(proposed.get(index).envelope().bytes());
          staged.write(directory, Path.of(staging), envelope);
        }
        return companions;
      } catch (IOException failed) {
        staged.remove(failed);
        throw failed;
      }
    } catch (IOException failed) {
      throw new IllegalArgumentException("cannot stage " + staging, failed);
    }
  }

  /// Creates the companion directory only after all ancestors have been opened without links.
  private static List<Companion> stageCompanions(
      Path path, StoreDirectory job, StagedArtifacts staged, List<StoreFile> files)
      throws IOException {
    Path child = Path.of(CompanionDirectory.NAME);
    if (job.entry(child).isPresent()) throw new FileAlreadyExistsException(child.toString());

    job.createChild(path, child);
    staged.made(child);
    try (var directory = job.child(child)) {
      if (!directory.isEmpty()) throw new IOException("companion directory is not empty");
      var owned = files.stream().flatMap(file -> file.name().owner().stream()).findFirst();
      if (owned.isEmpty()) return writeCompanions(staged, directory, directory, files);
      var owner = Path.of(owned.orElseThrow().text());
      directory.createChild(path.resolve(child), owner);
      staged.made(child.resolve(owner));
      try (var scoped = directory.child(owner)) {
        if (!scoped.isEmpty()) throw new IOException("owned companion directory is not empty");
        return writeCompanions(staged, directory, scoped, files);
      }
    }
  }

  /// Hashes the same immutable bytes written to each companion, then orders their retained facts.
  private static List<Companion> writeCompanions(
      StagedArtifacts staged,
      StoreDirectory directory,
      StoreDirectory scoped,
      List<StoreFile> files)
      throws IOException {
    var companions = new ArrayList<Companion>(files.size());
    var digest = SolverStore.sha256();
    for (var file : files) {
      ByteBuffer bytes = file.data();
      digest.update(bytes.mark());
      var name = file.name();
      staged.write(
          name.owner().isPresent() ? scoped : directory,
          Path.of(CompanionDirectory.NAME).resolve(name.path()),
          bytes.reset());
      companions.add(new Companion(name.path(), SolverStore.finishFingerprint(digest)));
    }

    companions.sort(Comparator.comparing(Companion::name, CodePointOrder.INSTANCE));
    return companions;
  }

  /// Writes a new file of a job directory through its handle.
  static void writeStaged(StoreDirectory directory, Path file, ByteBuffer data) throws IOException {
    try (var channel = directory.channel(file, NEW_ARTIFACT)) {
      write(channel, data);
    }
  }

  /// Bounds the temporary buffer that channel writes may need for heap-backed bytes.
  static void write(SeekableByteChannel channel, ByteBuffer data) throws IOException {
    int end = data.limit();
    while (data.position() < end) {
      int offset = data.position();
      data.limit(offset + Math.min(end - offset, STAGED_CHUNK_BYTES));
      channel.write(data);
    }
  }

  /// Lists the retained artifacts and diagnostics, excluding the worker's own result metadata.
  static JsonArray files(JobPaths jobs, String job, Retention retention) throws IOException {
    Path directory = jobs.directory(job);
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
              .map(path -> jobs.root().relativize(path).toString().replace('\\', '/'))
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
    // World offers carry a binding-table check even for ordinary jobs.
    boolean checked = text(acceptance, "element").contains(".") || SolveGuard.required(acceptance);
    Path offerSite = checked ? site.toRealPath() : site;
    var files = designFiles(offerSite, acceptance, request);
    if (files.isEmpty()) return refused(result, "content_modified");
    var store = StoreAcceptance.read(acceptance);
    if (store.isPresent()) {
      String storeRefusal =
          store
              .orElseThrow()
              .refusal(WorkerBinding.dataRoot(site, text(acceptance, "element")), request.staged());
      if (!storeRefusal.isEmpty()) return refused(result, storeRefusal);
    }

    var version = request.current().orElseThrow().version();
    result.put("edit", edit(offerSite, acceptance, version, files.orElseThrow()));
    if (acceptance.members().get("guard") instanceof JsonString fingerprint) {
      return guarded(site, result, fingerprint, request);
    }
    return new JsonObject(result);
  }

  /// A served result can be taken again after another file was added or an unrelated buffer
  /// changed. Recheck its conditions on the current site, using the selection and buffers at this
  /// take. A failed check must not disclose a usable edit.
  private static JsonObject guarded(
      Path site, Map<String, JsonValue> result, JsonString fingerprint, Request request) {
    try {
      var load = request.retained().load().orElseThrow();
      var binding = ToolBinding.read(load.checkpoint().orElseThrow());
      var jobs = JobPaths.captured(site, binding);
      var listed = SolveEvidence.listing(new JsonObject(result), jobs);
      var offer = SolveReview.project(listed, new Fingerprint(fingerprint.value()));
      var selectors = selectors(binding);
      var open = ToolText.buffers(load.current());
      return SolveAcceptance.prepare(jobs, selectors, new SolveReviewRequest(List.of(offer), open))
          .getFirst();
    } catch (IOException
        | IllegalArgumentException
        | IllegalStateException
        | java.util.NoSuchElementException invalid) {
      result.put("edit", JsonNull.NULL);
      return refused(result, "content_modified");
    }
  }

  /// Recompile with the selections of the pinned binding at start and at result take.
  static EditorInputs selectors(ToolBinding binding) {
    var inputs = binding.facts().inputs().orElseThrow();
    return new EditorInputs(selection(inputs, "snapshot"), selection(inputs, "registry"));
  }

  /// One selected stored file is identified by the digest of its checked bytes. Absence is
  /// explicit, so this never substitutes another snapshot or registry found on disk.
  private static Optional<DigestPrefix> selection(List<EditorResult.Input> inputs, String kind) {
    var values = inputs.stream().filter(input -> input.kind().equals(kind)).toList();
    if (values.isEmpty()) return Optional.empty();
    if (values.size() != 1) throw new IllegalArgumentException("ambiguous " + kind);
    return Optional.of(new DigestPrefix(values.getFirst().digest().orElseThrow()));
  }

  /// Reconstructs the exact change list from retained facts, both at take and at acceptance.
  static JsonObject edit(
      Path site, JsonObject acceptance, JsonValue version, List<JsonValue> files) {
    var changes = new ArrayList<JsonValue>();
    for (var member : members(acceptance))
      changes.add(solvedFile(site, acceptance, member, version));
    StoreAcceptance.read(acceptance)
        .ifPresent(guard ->
            changes.add(guard.edit(site, text(acceptance, "file"), text(acceptance, "element"))));
    changes.addAll(files);
    return new JsonObject(Map.of("documentChanges", new JsonArray(changes)));
  }

  /// Lists the first solved member followed by each additional member in its retained order.
  static List<JsonObject> members(JsonObject acceptance) {
    var members = new ArrayList<JsonObject>();
    members.add(acceptance);
    if (acceptance.members().get(OTHER_MEMBERS) instanceof JsonArray others) {
      for (JsonValue other : others.elements()) members.add((JsonObject) other);
    }
    return members;
  }

  /// One `solvedFile` entry. Its file, member and fingerprints are those of one solved file, and
  /// the guard on the design text is that of the whole acceptance.
  private static JsonObject solvedFile(
      Path site, JsonObject acceptance, JsonObject solved, JsonValue version) {
    String element = text(acceptance, "element");
    String destination =
        WorkerBinding.visibleData(element, destination(element, text(solved, "member")));
    return new JsonObject(
        Map.of(
            "kind",
            new JsonString("solvedFile"),
            "oldUri",
            fileUri(site.resolve(text(solved, "file"))),
            "newUri",
            fileUri(site.resolve(destination)),
            "designUri",
            fileUri(site.resolve(text(acceptance, "path"))),
            "version",
            version,
            "designFingerprint",
            Objects.requireNonNull(acceptance.members().get("designFingerprint")),
            "previousFingerprint",
            Objects.requireNonNull(solved.members().get("previousFingerprint")),
            "solutionFingerprint",
            Objects.requireNonNull(solved.members().get("solutionFingerprint"))));
  }

  /// The `designFile` entries of an offer, in code point order of path, or empty when the text of
  /// one of the files is no longer the captured one or a file to create exists.
  static Optional<List<JsonValue>> designFiles(Path site, JsonObject acceptance, Request request)
      throws IOException {
    return designFiles(site, acceptance, Documents.at(request));
  }

  /// A missing editor view cannot authorize a replacement of captured text.
  record Documents(
      Optional<Map<String, ToolText.Current>> open,
      Map<String, ToolText.Current> taken,
      List<String> syntax) {
    /// Keep the syntax findings and open versions from the same result request.
    static Documents at(Request request) {
      var current = request.retained().load().map(Delivery.Load::current);
      return new Documents(
          current.map(ToolText::buffers),
          request.designs(),
          current.map(Delivery.Current::syntax).orElse(List.of()));
    }
  }

  /// A check supplies the open texts directly. A worker can also have earlier texts from the take.
  static Optional<List<JsonValue>> designFiles(
      Path site, JsonObject acceptance, Documents documents) throws IOException {
    var open = documents.open();
    var entries = new ArrayList<JsonValue>();
    for (var file : DesignOffer.Retained.read(acceptance)) {
      String path = file.path();
      JsonValue version = JsonNull.NULL;
      if (file.fingerprint().isEmpty()) {
        if (open.map(buffers -> buffers.containsKey(path)).orElse(false)
            || Files.exists(site.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
          return Optional.empty();
        }
      } else {
        var taken = Optional.ofNullable(documents.taken().get(path));
        if (taken.isEmpty() && open.isPresent()) {
          taken = designText(site, path, open.orElseThrow());
        }
        if (taken.isEmpty()
            || !Fingerprint.of(taken.orElseThrow().source().bytes())
                .text()
                .equals(file.fingerprint().orElseThrow())) return Optional.empty();
        version = taken.orElseThrow().version();
      }
      entries.add(designFile(site, file, version));
    }
    return Optional.of(entries);
  }

  /// The change for the current version of a retained design file.
  static JsonObject designFile(Path site, DesignOffer.Retained file, JsonValue version) {
    return new JsonObject(
        Map.of(
            "kind", new JsonString("designFile"),
            "uri", fileUri(site.resolve(file.path())),
            "version", version,
            "fingerprint", file.fingerprint().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL),
            "edits", file.edits()));
  }

  /// The effective text of a design file, or none when no document is open for it and there is no
  /// file.
  private static Optional<ToolText.Current> designText(
      Path site, String path, Map<String, ToolText.Current> buffers) throws IOException {
    var open = Optional.ofNullable(buffers.get(path));
    if (open.isPresent() || !Files.isRegularFile(site.resolve(path))) return open;
    return ToolText.readClosed(site, path);
  }

  /// The effective text of every captured design file at a result request's take, since the files
  /// that a running solve will edit are not known until it ends.
  static Map<String, ToolText.Current> designs(
      Path site, ToolBinding binding, Delivery.Retained retained) throws IOException {
    var texts = new LinkedHashMap<String, ToolText.Current>();
    if (retained.load().isEmpty()) return texts;
    var buffers = ToolText.buffers(retained.load().orElseThrow().current());
    for (String path : binding.sources().keySet()) {
      designText(site, path, buffers).ifPresent(text -> texts.put(path, text));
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
