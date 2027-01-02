package org.assemblyengine.cli;

import static org.assemblyengine.cli.AcceptanceMatrix.DATA;
import static org.assemblyengine.cli.AcceptanceMatrix.DESIGN;
import static org.assemblyengine.cli.AcceptanceMatrix.JOB;
import static org.assemblyengine.cli.AcceptanceMatrix.JOURNAL;
import static org.assemblyengine.cli.AcceptanceMatrix.JSON;
import static org.assemblyengine.cli.AcceptanceMatrix.SOLUTION;
import static org.assemblyengine.cli.AcceptanceMatrix.STORE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.build.fixtures.ModeledOffer;
import org.assemblyengine.build.fixtures.SolverStoreAcceptanceModel;
import org.assemblyengine.cli.AcceptanceMatrix.History;
import org.assemblyengine.cli.AcceptanceMatrix.Moves;
import org.assemblyengine.cli.AcceptanceMatrix.Scenario;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Materializes the fixture vocabulary on disk and compares both clients after each transaction.
record AcceptanceDiskReplay(PrivateStoreSite site, String capturedStore) {
  /// Runs a generated trace without carrying any site or worker state between cases.
  static void compare(Path temporary, Scenario scenario) throws IOException {
    compare(temporary, scenario, scenario.row());
  }

  static void compare(Path temporary, Scenario scenario, ObjectNode row) throws IOException {
    Path root = Files.createTempDirectory(temporary, "accept-").toRealPath();
    try {
      var initial = initial(scenario, row);
      for (var entry : initial.properties())
        install(root, entry.getKey(), entry.getValue().asString());

      var site = new PrivateStoreSite(root, Map.of());
      var replay = new AcceptanceDiskReplay(site, SolverStoreConformanceTest.liveFingerprint(site));
      replay.compare(scenario, row, initial);
    } finally {
      CaseFiles.delete(root);
    }
  }

  /// Both clients start with the same names and bytes, including untouched artifacts and the stable
  /// lock.
  private static ObjectNode initial(Scenario scenario, ObjectNode row) {
    var files = scenario.shape().initial();
    files.put(SOLUTION, "new solved").put(".ae/solver-store-accept.lock", "");
    for (var move : row.path("companions"))
      files.put(JOB + "/store/" + move.path("path").asString(), move.path("bytes").asString());
    if (row.has("previous")) files.put(DATA, row.path("previous").asString());
    return expanded(files);
  }

  /// Model snapshots are carried forward only on the model side; the host keeps its actual disk.
  private void compare(Scenario scenario, ObjectNode row, ObjectNode initial) throws IOException {
    var context =
        JSON.createObjectNode()
            .put("design", DESIGN)
            .put("element", "rail")
            .put("member", "answer")
            .put("component", PrivateStoreSite.COMPONENT)
            .put("job", JOB);
    context.set("initial", initial);
    var current = initial.deepCopy();
    if (scenario.history() != History.FRESH) current = preceding(scenario, row, context);

    if (row.has("listedDirectory"))
      Files.createDirectories(site.root().resolve(row.path("listedDirectory").asString()));
    for (var entry : row.path("pending").path("files").properties())
      install(site.root(), JOURNAL + "/" + entry.getKey(), entry.getValue().asString());
    stageChanges(current, row);
    if (row.has("linkAt") || row.has("renameAt")) moveEntry(current, row);
    context.set("current", current);
    for (var step : row.path("steps")) change(step.asString(), row);
    String outcome = attempt(row, History.ACCEPT);
    if (row.has("expectedOutcome")) assertEquals(row.path("expectedOutcome").asString(), outcome);
    compareResult(SolverStoreAcceptanceModel.replay(row, context, OfferEnvelope.SCHEMAS), outcome);
  }

  /// The first client's writes use normal staging and rollback or the checkpoint captured by its
  /// own install.
  private ObjectNode preceding(Scenario scenario, ObjectNode row, ObjectNode context)
      throws IOException {
    var previous =
        switch (scenario.shape()) {
          case FILE_AT_OWNER, OWNER_AT_FLAT -> Moves.READ_ONLY.offer();
          case NO_DATA, NO_STORES, NO_COMPONENT, EMPTY, FLAT, EMPTY_OWNER, OWNED, MIXED ->
              scenario.moves().offer();
        };
    if (row.has("previous")) previous.set("previous", row.get("previous"));
    var steps = (ArrayNode) previous.get("steps");
    steps.add("accept").add("data");
    if (!previous.path("companions").isEmpty()) steps.add("store");
    if (scenario.history() == History.ROLLBACK) steps.add("fail");
    else {
      steps.add("sync").add("commit");
      if (scenario.history() == History.UNDO) steps.add("undo");
    }
    var result = SolverStoreAcceptanceModel.replay(previous, context, OfferEnvelope.SCHEMAS);
    return compareResult(result, attempt(previous, scenario.history()));
  }

  /// Checks all paths, including intermediate directories and stray staging files, after restoring
  /// only the injected permissions.
  private ObjectNode compareResult(JsonNode result, String actualOutcome) throws IOException {
    var expected = expanded(result.path(1));
    var actual = new TreeMap<String, String>();
    try (var entries = Files.walk(site.root())) {
      for (var path : entries.filter(p -> !p.equals(site.root())).toList()) {
        String relative = fixtureName(site.root().relativize(path));
        if (Files.isSymbolicLink(path))
          actual.put(relative, "link:" + fixtureName(Files.readSymbolicLink(path)));
        else if (Files.isDirectory(path)) actual.put(relative + "/", "directory");
        else actual.put(relative, Files.readString(path));
      }
    }

    assertEquals(result.path(0).asString(), actualOutcome, "acceptance outcome");
    assertEquals(expected, JSON.valueToTree(actual), "complete site after " + actualOutcome);
    return expected;
  }

  /// The sparse map implies the parents of every file or directory.
  private static ObjectNode expanded(JsonNode sparse) {
    var full = JSON.createObjectNode();
    for (var entry : sparse.properties()) {
      full.set(entry.getKey(), entry.getValue());
      for (Path parent = Path.of(entry.getKey()).getParent();
          parent != null;
          parent = parent.getParent()) full.put(fixtureName(parent) + "/", "directory");
    }
    return full;
  }

  /// Fixtures separate the parts of a name with a slash on every system.
  private static String fixtureName(Path path) {
    return path.toString().replace('\\', '/');
  }

  /// Creates a fixture directory or installs the specified file bytes.
  private static void install(Path root, String name, String bytes) throws IOException {
    Path file = root.resolve(name);
    if (name.endsWith("/")) Files.createDirectories(file);
    else {
      Files.createDirectories(file.getParent());
      Files.writeString(file, bytes);
    }
  }

  /// Preserves the original tree under a new name and compares link entries without following them.
  private void moveEntry(ObjectNode current, JsonNode row) throws IOException {
    boolean link = row.has("linkAt");
    String name = row.path(link ? "linkAt" : "renameAt").asString();
    Path source = site.root().resolve(name);
    Path target =
        link
            ? site.root().resolve("backing")
            : source.resolveSibling(
                source.getFileName().toString().toUpperCase(java.util.Locale.ROOT));
    Path intermediate = Files.move(source, site.root().resolve("moving"));
    Files.move(intermediate, target);
    String renamed = fixtureName(site.root().relativize(target));
    for (String key : java.util.List.copyOf(current.propertyNames())) {
      if (key.equals(name) || key.startsWith(name + "/"))
        current.set(renamed + key.substring(name.length()), current.remove(key));
    }
    if (link) {
      Path relative = source.getParent().relativize(target);
      Files.createSymbolicLink(source, relative);
      current.put(name, "link:" + fixtureName(relative));
    }
  }

  /// Alter the live staging files without changing the offered fingerprints.
  private void stageChanges(ObjectNode current, JsonNode row) throws IOException {
    if (row.has("solution")) stage(current, SOLUTION, row.get("solution"));
    for (var move : row.path("companions"))
      if (move.has("staged"))
        stage(current, JOB + "/store/" + move.path("path").asString(), move.get("staged"));
  }

  /// Records a staging change in both independent starting states, never in the captured guards.
  private void stage(ObjectNode current, String path, JsonNode bytes) throws IOException {
    if (bytes.isNull()) {
      Files.delete(site.root().resolve(path));
      current.remove(path);
    } else {
      Files.writeString(site.root().resolve(path), bytes.asString());
      current.set(path, bytes);
    }
  }

  /// Apply external changes before the host takes its acceptance lock.
  private void change(String step, JsonNode row) throws IOException {
    String storeFile = STORE + row.path("modifiedPath").asString("");
    switch (step) {
      case "modify-design" -> install(site.root(), DESIGN, "external");
      case "modify-data" -> install(site.root(), DATA, "external");
      case "modify-store" -> install(site.root(), storeFile, "external");
      case "remove-design" -> Files.delete(site.root().resolve(DESIGN));
      case "remove-empty-component" -> Files.delete(site.store());
      case "remove-data" -> Files.delete(site.root().resolve(DATA));
      case "remove-store-file" -> Files.delete(site.root().resolve(storeFile));
      case "try-commit" -> {
        /* The host runs all numbered checks under its own lock. */
      }
      default -> throw new AssertionError(step);
    }
  }

  /// Remove actual read permission for filesystem inputs; host metadata suppliers fail only when
  /// consulted.
  private String attempt(JsonNode row, History action) throws IOException {
    var offer = wire(row);
    String denied = row.path("unlistable").asString(row.path("unreadable").asString(""));
    if (row.has("pending") && !row.path("pending").path("readable").asBoolean())
      denied = JOURNAL + "/manifest";
    if (denied.isEmpty()) return apply(row, action, offer);
    Path target = site.root().resolve(denied);
    assumeTrue(
        target.getFileSystem().supportedFileAttributeViews().contains("posix"),
        "The case makes a file unreadable with Unix file permissions.");
    Set<PosixFilePermission> original = Files.getPosixFilePermissions(target);
    try {
      Files.setPosixFilePermissions(
          target,
          PosixFilePermissions.fromString(Files.isDirectory(target) ? "-wx------" : "---------"));
      assertFalse(Files.isReadable(target), "test process bypasses POSIX permissions");
      return apply(row, action, offer);
    } finally {
      Files.setPosixFilePermissions(target, original);
    }
  }

  /// Uses the same disk host as the worker-based examples; only a deliberately failed sync
  /// represents rollback.
  private String apply(JsonNode row, History action, OfferEnvelope offer) throws IOException {
    var view = view(row, offer);
    var syncFailure = new IOException("injected sync failure");
    SolverStoreConformanceTest.FileSync sync =
        action == History.ROLLBACK
            ? path -> {
              throw syncFailure;
            }
            : SolverStoreConformanceTest::syncFile;
    try {
      var checkpoint =
          SolverStoreConformanceTest.applyProposal(
              site, site.root().resolve(SOLUTION), offer, view, sync);
      if (action == History.UNDO) {
        checkpoint.undo();
        return "undone";
      }
      return "accepted";
    } catch (IOException refusal) {
      if (refusal.getSuppressed().length != 0) throw refusal;
      return syncFailure.equals(refusal) ? "rolled_back" : refusal.getMessage();
    }
  }

  /// A host with lazy metadata reads can fail even an otherwise memory-only check.
  private SolverStoreConformanceTest.DesignView view(JsonNode row, OfferEnvelope offer)
      throws IOException {
    var open = row.path("openBuffer");
    var retired = retirement(row, offer);
    Long version =
        open.path("version").isIntegralNumber() ? open.path("version").longValue() : null;
    String text = open.path("text").asString("");
    boolean readable = open.path("readable").asBoolean(true);
    String unavailable = row.path("unavailable").asString("");

    return new SolverStoreConformanceTest.DesignView(
        () -> {
          if (!readable) throw new IOException("buffer unavailable");
          return text;
        },
        () -> available(unavailable, "version", version),
        () -> available(unavailable, "retirement", retired),
        this::manifestAbsentOrReadableVersionOne,
        operations -> available(unavailable, "operations", operations),
        guards -> available(unavailable, "guards", guards));
  }

  /// Register a separate capture before acceptance; an undecodable result has no identity to
  /// retire.
  private Set<org.assemblyengine.build.fixtures.CanonicalOffer.Identity> retirement(
      JsonNode row, OfferEnvelope offer) throws IOException {
    if (row.has("retiredOffer") || row.path("retired").asBoolean()) {
      try {
        var prior = row.has("retiredOffer") ? wire(row.get("retiredOffer")) : offer;
        return Set.of(OfferDecoder.decode(site.root(), prior).identity());
      } catch (IOException unsupported) {
        return Set.of();
      }
    }
    if (row.path("noRetirementRecord").asBoolean()) return Set.of();
    var other = Moves.NO_STORE.offer().put("previous", "other guard");
    return Set.of(OfferDecoder.decode(site.root(), wire(other)).identity());
  }

  /// Checks only manifest readability and version; this disk fixture does not replay a journal.
  private boolean manifestAbsentOrReadableVersionOne() throws IOException {
    return Files.notExists(site.root().resolve(JOURNAL))
        || Files.readString(site.root().resolve(JOURNAL + "/manifest")).equals("1");
  }

  private static <T> T available(String unavailable, String input, T value) throws IOException {
    if (input.equals(unavailable)) throw new IOException("input unavailable");
    return value;
  }

  /// Project the capture into wire operations before touching the live inputs.
  private OfferEnvelope wire(JsonNode row) {
    var transport =
        row.path("standalone").asBoolean()
            ? OfferEnvelope.Transport.STANDALONE
            : OfferEnvelope.Transport.SERVE;
    var capture = new ModeledOffer(JOB, DESIGN, DATA, STORE, "old design", capturedStore);
    var result = capture.wire(row);
    relocate(result.path("edit").path("documentChanges"));
    return new OfferEnvelope(transport, result);
  }

  /// Relocates only URI fields, preserving malformed values for the host to inspect.
  private void relocate(JsonNode changes) {
    for (var op : changes) {
      relocateUris(op);
      for (var move : op.path("files")) relocateUris(move);
    }
  }

  private void relocateUris(JsonNode value) {
    if (value instanceof ObjectNode object) {
      for (String key : java.util.List.of("oldUri", "newUri", "designUri"))
        if (object.path(key).isString())
          object.put(
              key,
              object.get(key).stringValue().replace("/site/", site.root().toUri().getRawPath()));
    }
  }
}
