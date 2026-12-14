package org.assemblyengine.build.fixtures;

import static org.assemblyengine.build.fixtures.ModeledOffer.hash;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Models preflight, replacement budgets and crash recovery without a worker or client.
public final class SolverStoreAcceptanceModel {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_FILES = 1024;
  private static final long MAX_FILE = 67_108_864;
  private static final long MAX_STORE = 268_435_456;
  static final String ENVELOPE = "new solved";
  private static final String PENDING = ".ae/solver-store-accept.pending/";
  private static final int JOURNAL_VERSION = 1;

  private SolverStoreAcceptanceModel() {}

  /// Directory entries sort alongside file digests so an empty directory affects store identity.
  private static String fingerprint(Map<String, String> files) {
    var manifest = new TreeMap<String, List<String>>();
    files.forEach((path, contents) -> {
      int slash = path.indexOf('/');
      if (slash >= 0) {
        String directory = path.substring(0, slash + 1);
        manifest.put(directory, Arrays.asList(directory, null));
      }
      if (!path.endsWith("/")) manifest.put(path, List.of(path, hash(contents)));
    });
    return hash(JSON.writeValueAsString(manifest.values()));
  }

  /// Computes each outcome from the supplied capture, filesystem description or transaction trace.
  static void check(JsonNode row, JsonNode context, OfferSchemas schemas) {
    JsonNode result =
        switch (row.path("phase").asString()) {
          case "accept" -> replay(row, context, schemas);
          case "read" -> read(row);
          case "entry" -> JSON.valueToTree(confined(row));
          case "overlay" -> JSON.valueToTree(fits(row));
          default -> throw new IllegalArgumentException("unknown acceptance fixture phase");
        };
    require(result.equals(row.path("expected")), "expected " + result);
  }

  /// Returns the outcome and site map independently of any expected fixture result.
  public static JsonNode replay(JsonNode row, JsonNode context, OfferSchemas schemas) {
    return new Transaction(row, context, schemas).run();
  }

  /// Answers captured reads without using the live file map.
  private static JsonNode read(JsonNode row) {
    JsonNode capture = row.path("capture");
    require(capture.isObject() && row.path("live").isObject(), "missing captured or live store");
    return switch (row.path("read").asString()) {
      case "names" ->
          JSON.valueToTree(capture.properties().stream().map(Map.Entry::getKey).sorted().toList());
      case "file" -> {
        require(row.path("name").isString(), "missing lookup name");
        yield capture.path(row.path("name").asString()).isMissingNode()
            ? JSON.getNodeFactory().nullNode()
            : capture.path(row.path("name").asString());
      }
      default -> throw new IllegalArgumentException("unknown store read");
    };
  }

  /// Rejects a linked ancestor or a linked or nonregular leaf.
  private static boolean confined(JsonNode row) {
    JsonNode ancestors = row.path("ancestors");
    require(
        ancestors.isArray() && ancestors.size() >= 3 && row.path("entry").isString(),
        "invalid store path fixture");
    if (!ancestors.valueStream().allMatch(node -> node.asString().equals("directory")))
      return false;
    return switch (row.path("entry").asString()) {
      case "directory" -> ancestors.size() == 3;
      case "regular" -> ancestors.size() <= 4;
      default -> false;
    };
  }

  /// Overlays proposed upserts onto the complete store, replacing rather than double counting.
  private static boolean fits(JsonNode row) {
    int count = row.path("count").intValue();
    long each = row.path("bytesEach").longValue();
    require(
        row.path("count").isIntegralNumber()
            && count > 0
            && count <= MAX_FILES
            && row.path("bytesEach").isIntegralNumber()
            && each >= 0
            && each <= MAX_FILE
            && count * each <= MAX_STORE
            && row.path("writes").isObject(),
        "invalid capture sizes");
    var sizes = new TreeMap<String, Long>();
    for (int i = 0; i < count; i++) sizes.put("n" + i, each);
    for (var entry : row.path("writes").properties()) {
      JsonNode size = entry.getValue();
      require(
          size.isIntegralNumber() && size.canConvertToLong() && size.longValue() >= 0,
          "invalid replacement size");
      if (size.longValue() > MAX_FILE) return false;
      sizes.put(entry.getKey(), size.longValue());
    }
    return sizes.size() <= MAX_FILES
        && sizes.values().stream().mapToLong(Long::longValue).sum() <= MAX_STORE;
  }

  /// The independently observed host reads, distinct from the captured preconditions.
  private record Inputs(
      Long version,
      String buffer,
      boolean bufferReadable,
      String unavailable,
      String unreadable,
      String unlistable,
      String linkAt,
      boolean legacyLink) {
    static Inputs from(JsonNode row) {
      var open = row.path("openBuffer");
      return new Inputs(
          ModeledOffer.version(open.path("version")),
          ModeledOffer.bytes(open, "text", null),
          open.path("readable").asBoolean(true),
          row.path("unavailable").asString(""),
          row.path("unreadable").asString(""),
          row.path("unlistable").asString(""),
          row.path("linkAt").asString(""),
          row.path("solvedDestinationLink").asBoolean() || row.has("link"));
    }
  }

  /// One lock holder, its durable marker, and site files as observed after running a trace.
  private static final class Transaction {
    private final JsonNode row;
    private final TreeMap<String, String> disk = new TreeMap<>();
    private final ModeledOffer capture;
    private final OfferSchemas schemas;
    private final Set<CanonicalOffer.Identity> retired;
    private final Inputs inputs;
    private final Map<String, String> staged = new TreeMap<>();
    private CanonicalOffer.Identity offer;
    private final String design, solved, storeRoot, job, element;
    private final List<String> changes = new ArrayList<>();
    private boolean durable;
    private final Map<String, String> originals = new TreeMap<>();
    private final List<String> created = new ArrayList<>();
    private State state = State.READY;
    private String result = "not_started";

    private Transaction(JsonNode row, JsonNode context, OfferSchemas schemas) {
      this.schemas = schemas;
      this.row = row;
      inputs = Inputs.from(row);
      design = context.path("design").asString();
      element = context.path("element").asString();
      solved = "data/solved/" + element + "." + context.path("member").asString();
      storeRoot = "data/stores/" + context.path("component").asString() + "/";
      job = context.path("job").asString();
      staged.put(job + "/solution", ModeledOffer.bytes(row, "solution", ENVELOPE));
      for (var move : row.path("companions"))
        staged.put(
            job + "/store/" + move.path("path").asString(),
            ModeledOffer.bytes(move, "staged", move.path("bytes").stringValue()));
      context
          .path("initial")
          .properties()
          .forEach(e -> disk.put(e.getKey(), e.getValue().asString()));
      if (row.path("emptyCapture").asBoolean()) liveStore().clear();
      if (row.has("unlistable")) {
        String path = row.path("unlistable").asString();
        if (!path.equals(".")
            && disk.keySet().stream().noneMatch(key -> key.startsWith(path + "/")))
          disk.put(path + "/", "directory");
      }
      capture = new ModeledOffer(job, design, solved, storeRoot, disk.get(design), inventory());
      retired = capture.retirement(row, schemas);

      // A second client keeps the capture but starts from the first client's resulting files.
      if (context.has("current")) {
        disk.clear();
        context
            .path("current")
            .properties()
            .forEach(e -> disk.put(e.getKey(), e.getValue().asString()));
      }
      if (row.has("listedDirectory"))
        disk.put(row.path("listedDirectory").asString() + "/", "directory");
      if (row.has("previous") && !context.has("current"))
        disk.put(solved, row.path("previous").asString());
      if (row.path("solvedDestinationLink").asBoolean()) disk.put(solved, "link to new solved");
      if (row.has("partialData")) disk.put(solved, row.path("partialData").asString());
      for (var entry : row.path("pending").path("files").properties()) {
        require(entry.getValue().isString(), "pending journal file must hold bytes");
        disk.put(PENDING + entry.getKey(), entry.getValue().asString());
      }
    }

    private enum State {
      READY,
      LOCKED,
      COMMITTED,
      INTERRUPTED,
      INTERRUPTED_COMMIT
    }

    private enum Refusal {
      RETIRED("retired"),
      INVALID_SOURCE("invalid_source"),
      VERSION_MODIFIED("version_modified"),
      DESIGN_MODIFIED("design_modified"),
      BUFFER_MODIFIED("buffer_modified"),
      DESTINATION_MODIFIED("destination_modified"),
      STORE_MODIFIED("store_modified"),
      GUARD_MISMATCH("guard_mismatch"),
      STAGED_MODIFIED("staged_modified");

      private final String outcome;

      Refusal(String outcome) {
        this.outcome = outcome;
      }
    }

    private JsonNode run() {
      JsonNode steps = row.path("steps");
      require(steps.isArray() && !steps.isEmpty(), "missing acceptance steps");
      for (var step : steps) step(step.asString());
      require(
          state != State.LOCKED && state != State.INTERRUPTED && state != State.INTERRUPTED_COMMIT,
          "trace did not finish acceptance or recovery");
      return JSON.valueToTree(List.of(result, disk));
    }

    private void step(String step) {
      switch (step) {
        case "accept" -> begin();
        case "try-commit" -> {
          begin();
          if (state == State.LOCKED) {
            writes().forEach(this::change);
            step("sync");
            step("commit");
          }
        }
        case "data", "store" -> change(step);
        case "sync" -> {
          require(
              state == State.LOCKED && changes.equals(writes()), "not all destinations installed");
          durable = true;
        }
        case "commit" -> {
          require(state == State.LOCKED && durable, "commit before files are durable");
          state = State.COMMITTED;
          result = "accepted";
        }
        case "undo" -> {
          require(state == State.COMMITTED, "undo without a committed checkpoint");
          restoreOriginals();
          result = "undone";
        }
        case "fail" -> rollback();
        case "crash" -> {
          require(state == State.LOCKED || state == State.COMMITTED, "crash without a transaction");
          state = state == State.COMMITTED ? State.INTERRUPTED_COMMIT : State.INTERRUPTED;
        }
        case "recover" -> {
          if (state == State.INTERRUPTED) rollback();
          if (state == State.INTERRUPTED_COMMIT) state = State.COMMITTED;
        }
        case "compete" ->
            require(state == State.LOCKED, "second accept was not blocked by the lock");
        case "discard" ->
            require(state != State.LOCKED, "discard while the client still holds the lock");
        case "modify-design" -> disk.put(design, "external");
        case "modify-data" -> disk.put(solved, "external");
        case "remove-design" -> disk.remove(design);
        case "remove-data" -> disk.remove(solved);
        case "remove-store-file" -> disk.remove(storeRoot + row.path("modifiedPath").asString());
        case "remove-empty-component" -> disk.remove(storeRoot);
        case "restore-data" -> {
          if (row.has("previous")) disk.put(solved, row.path("previous").asString());
          else disk.remove(solved);
        }
        case "replace-store-root" -> {
          disk.remove(storeRoot);
          liveStore().clear();
          disk.put(storeRoot.substring(0, storeRoot.length() - 1), "external");
        }
        case "modify-store" -> {
          require(state == State.READY, "store changed during the transaction");
          disk.put(storeRoot + row.path("modifiedPath").asString(), "external");
        }
        default -> throw new IllegalArgumentException("unknown acceptance step");
      }
    }

    private void begin() {
      require(
          state == State.READY || state == State.COMMITTED,
          "accept before recovery or lock release");
      boolean failedRecovery = cannotRecoverPending();
      if (row.has("recovery")) {
        require(
            row.path("recovery").asString().equals(failedRecovery ? "failed" : "complete"),
            "host recovery outcome disagrees");
      }
      if (failedRecovery) {
        result = "pending_journal";
        return;
      }

      if (unavailable("operations")) {
        result = "unsupported";
        return;
      }
      CanonicalOffer decoded;
      try {
        decoded = capture.decode(row, schemas);
      } catch (IllegalArgumentException malformed) {
        result = "unsupported";
        return;
      }
      offer = decoded.identity();

      Optional<Refusal> refusal = preflight(decoded);
      if (refusal.isPresent()) {
        result = refusal.get().outcome;
        return;
      }
      lockDestinations();
    }

    // The first refusal wins. In particular, retirement uses the decoded identity before
    // checking its binding, and only an offer with matching guards reaches the staged reads.
    private Optional<Refusal> preflight(CanonicalOffer decoded) {
      CanonicalOffer.Identity identity = decoded.identity();
      if (unavailable("retirement") || retired.contains(identity)) {
        return Optional.of(Refusal.RETIRED);
      }
      if (!pathsBound(decoded)) {
        return Optional.of(Refusal.INVALID_SOURCE);
      }
      CanonicalOffer.Solved file = identity.solved();
      Optional<Refusal> refusal = solvedRefusal(file);
      if (refusal.isPresent()) {
        return refusal;
      }
      if (identity.store().isPresent()) {
        refusal = storeRefusal(file, identity.store().orElseThrow());
        if (refusal.isPresent()) {
          return refusal;
        }
      }
      if (!stagedMatches(file.move())
          || companions(identity).stream().anyMatch(c -> !stagedMatches(c.move()))) {
        return Optional.of(Refusal.STAGED_MODIFIED);
      }
      return Optional.empty();
    }

    private boolean pathsBound(CanonicalOffer decoded) {
      CanonicalOffer.Identity identity = decoded.identity();
      CanonicalOffer.Solved file = identity.solved();
      Optional<CanonicalOffer.Store> store = identity.store();
      return !decoded.traversal()
          && !inputs.legacyLink()
          && job.equals(".ae/jobs/" + identity.job())
          && file.move().source().equals(job + "/solution")
          && file.move().destination().equals(solved)
          && file.design().equals(design)
          && !hasVariant("data")
          && !hasVariant("data/solved")
          && (store.isEmpty() || !hasVariant("data/stores"))
          && fileBound(file.design())
          && movePathsBound(file.move())
          && store.map(this::storePathsBound).orElse(true);
    }

    private boolean storePathsBound(CanonicalOffer.Store store) {
      return (store.directory() + "/").equals(storeRoot)
          && parentsBound(storeRoot)
          && companionsBound(store.files());
    }

    private Optional<Refusal> solvedRefusal(CanonicalOffer.Solved file) {
      Long version = inputs.version();
      if (unavailable("version") || !Objects.equals(version, file.version())) {
        return Optional.of(Refusal.VERSION_MODIFIED);
      }
      if (unreadable(file.design())
          || !file.designFingerprint().equals(hash(disk.get(file.design())))) {
        return Optional.of(Refusal.DESIGN_MODIFIED);
      }
      if (version != null
          && (!inputs.bufferReadable()
              || !file.designFingerprint().equals(hash(inputs.buffer())))) {
        return Optional.of(Refusal.BUFFER_MODIFIED);
      }
      if (unreadable(solved)
          || !Objects.equals(hash(disk.get(solved)), file.previousFingerprint())) {
        return Optional.of(Refusal.DESTINATION_MODIFIED);
      }
      return Optional.empty();
    }

    private Optional<Refusal> storeRefusal(CanonicalOffer.Solved file, CanonicalOffer.Store store) {
      if (liveStore().keySet().stream().anyMatch(path -> unreadable(path) || !canListParent(path))
          || !store.fingerprint().equals(inventory())) {
        return Optional.of(Refusal.STORE_MODIFIED);
      }
      if (unavailable("guards")
          || !file.designFingerprint().equals(store.designFingerprint())
          || !file.move().fingerprint().equals(store.solutionFingerprint())) {
        return Optional.of(Refusal.GUARD_MISMATCH);
      }
      return Optional.empty();
    }

    private void lockDestinations() {
      originals.clear();
      created.clear();
      remember(offer.solved().move().destination());
      for (var move : companions(offer)) {
        companionDirectory(move).ifPresent(this::remember);
        remember(move.move().destination());
      }
      changes.clear();
      durable = false;
      state = State.LOCKED;
    }

    private void remember(String path) {
      if (disk.containsKey(path)) originals.put(path, disk.get(path));
      else created.add(path);
    }

    private boolean unavailable(String input) {
      return input.equals(inputs.unavailable());
    }

    private boolean unreadable(String path) {
      return path.equals(inputs.unreadable());
    }

    private boolean canListParent(String path) {
      String parent = inputs.unlistable();
      return !parent.equals(".") && !path.startsWith(parent + "/");
    }

    private Map<String, String> liveStore() {
      // The inventory includes owner directories, not the component root itself.
      return disk.subMap(storeRoot, false, storeRoot + Character.MAX_VALUE, false);
    }

    private boolean stagedMatches(CanonicalOffer.Move move) {
      return !unreadable(move.source())
          && move.fingerprint().equals(hash(staged.get(move.source())));
    }

    private String inventory() {
      var files = new TreeMap<String, String>();
      liveStore().forEach((key, value) -> files.put(key.substring(storeRoot.length()), value));
      return fingerprint(files);
    }

    private static List<CanonicalOffer.Companion> companions(CanonicalOffer.Identity identity) {
      return identity.store().map(CanonicalOffer.Store::files).orElse(List.of());
    }

    /// Disk keys preserve listed names, including ancestors of files and empty directories.
    private boolean hasVariant(String boundary) {
      int end = boundary.length();
      for (String path : disk.keySet()) {
        if (path.length() < end || path.length() > end && path.charAt(end) != '/') continue;
        if (!path.startsWith(boundary)
            && path.regionMatches(true, 0, boundary, 0, end)
            && path.chars().limit(end).allMatch(c -> c < 128)) return true;
      }
      return false;
    }

    private boolean fileBound(String path) {
      if (path.equals(inputs.linkAt())) return false;
      String child = disk.ceilingKey(path + "/");
      return (child == null || !child.startsWith(path + "/")) && parentsBound(path);
    }

    private boolean movePathsBound(CanonicalOffer.Move move) {
      return fileBound(move.destination()) && fileBound(move.source());
    }

    private boolean parentsBound(String path) {
      if (!canListParent(path)) return false;
      for (int end = path.indexOf('/'); end >= 0; end = path.indexOf('/', end + 1)) {
        if (disk.containsKey(path.substring(0, end))) return false;
      }
      return true;
    }

    private boolean companionsBound(List<CanonicalOffer.Companion> companions) {
      String previous = "";
      for (var move : companions) {
        String path = move.name();
        int slash = path.indexOf('/');
        String name = path.substring(slash + 1);
        if ((slash >= 0 && !path.substring(0, slash).equals(element))
            || name.length() > 128
            || !name.matches("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?")
            || previous.compareTo(path) >= 0
            || !movePathsBound(move.move())
            || !move.move().source().equals(job + "/store/" + path)
            || !move.move().destination().equals(storeRoot + path)) return false;
        previous = path;
      }
      return true;
    }

    private Optional<String> companionDirectory(CanonicalOffer.Companion move) {
      int separator = move.name().indexOf('/');
      return separator < 0
          ? Optional.empty()
          : Optional.of(storeRoot + move.name().substring(0, separator + 1));
    }

    /// Distinguishes no journal from a journal the reader cannot recover.
    private boolean cannotRecoverPending() {
      String manifest = disk.get(PENDING + "manifest");
      if (manifest == null)
        return disk.keySet().stream().anyMatch(path -> path.startsWith(PENDING));
      var readable = row.path("pending").path("readable");
      require(readable.isBoolean(), "pending journal readability is missing");
      return !readable.booleanValue() || !Integer.toString(JOURNAL_VERSION).equals(manifest);
    }

    private void change(String key) {
      var writes = writes();
      require(
          state == State.LOCKED
              && changes.size() < writes.size()
              && writes.get(changes.size()).equals(key),
          "out-of-order write");
      changes.add(key);
      if (key.equals("data")) {
        install(offer.solved().move());
      } else {
        for (var move : companions(offer)) {
          companionDirectory(move).ifPresent(path -> disk.put(path, "directory"));
          install(move.move());
        }
      }
    }

    private void install(CanonicalOffer.Move move) {
      disk.put(move.destination(), staged.get(move.source()));
    }

    private List<String> writes() {
      return companions(offer).isEmpty() ? List.of("data") : List.of("data", "store");
    }

    private void rollback() {
      require(
          state == State.LOCKED || state == State.INTERRUPTED,
          "rollback without an uncommitted journal");
      restoreOriginals();
      result = "rolled_back";
    }

    private void restoreOriginals() {
      created.reversed().forEach(disk::remove);
      disk.putAll(originals);
      state = State.READY;
    }
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }
}
