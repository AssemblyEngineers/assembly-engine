package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Validates golden transcripts against source bytes, planner findings and snapshot relationships.
final class LspFixtures {
  static final String REQUIREMENTS = "contracts/lsp.ids";
  static final String FIXTURES = "engine/conformance/fixtures/lsp";
  private static final String GRAMMAR = "contracts/language.ebnf";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String URI = "file:///site/";
  // The most bytes of body a response may have.
  private static final int RESPONSE_BOUND = 64 * 1024 * 1024;
  private static final Pattern CITATION = Pattern.compile("R-LSP-[1-9][0-9]*");
  private static final Pattern SELECTOR = Pattern.compile("[0-9a-f]{1,64}");
  private static final Pattern CAUSE_WORD = Pattern.compile("\\b[a-z]+(?:_[a-z]+)+\\b");
  private static final String NON_ASCII =
      "\\x{A0}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}";
  private static final Pattern TOKEN =
      Pattern.compile(
          "#[\\t\\x20-\\x7E"
              + NON_ASCII
              + "]*"
              + "|\"(?:\\\\[\"\\\\]|[\\x20-\\x21\\x23-\\x5B\\x5D-\\x7E"
              + NON_ASCII
              + "])*+\"?"
              + "|[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)?"
              + "|-?[0-9]+(?:[./][0-9]+)?|[^ \\t\\r\\n]");
  private static final Comparator<String> ORDER = ReferenceJson::compareCodePoints;

  /// The external planning boundary, independent of the server whose examples are checked.
  interface Planner {
    JsonNode plan(Path site) throws IOException;
  }

  /// An accepted full-text overlay and its client version.
  private record Buffer(String text, int version) {}

  /// Rejections list stored inputs in this order, regardless of the request's member order.
  private enum ContextInput {
    SNAPSHOT("snapshot", ".ae/snapshots"),
    REGISTRY("registry", ".ae/registry");

    private final String member;
    private final String store;

    ContextInput(String member, String store) {
      this.member = member;
      this.store = store;
    }
  }

  /// The enclosure of cell triples or x-directed runs. Run lengths include the starting cell.
  private static final class CellBounds {
    private final long[] min = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
    private final long[] max = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};

    void includeCell(JsonNode at) {
      for (int axis = 0; axis < 3; axis++) {
        long coordinate = at.get(axis).asLong();
        include(axis, coordinate, coordinate);
      }
    }

    void includeRun(JsonNode run) {
      long x = run.path("x").asLong();
      long y = run.path("y").asLong();
      long z = run.path("z").asLong();
      include(0, x, x + (run.path("length").asLong() - 1));
      include(1, y, y);
      include(2, z, z);
    }

    private void include(int axis, long first, long last) {
      min[axis] = Math.min(min[axis], first);
      max[axis] = Math.max(max[axis], last);
    }
  }

  private enum RunRelationship {
    VALID,
    OUT_OF_ORDER,
    MERGEABLE;

    static RunRelationship between(JsonNode previous, JsonNode next) {
      int row = compareRow(previous, next);
      long end = previous.path("x").asLong() + previous.path("length").asLong();
      if (row != 0) {
        return row > 0 ? OUT_OF_ORDER : VALID;
      }
      long start = next.path("x").asLong();
      if (end > start) {
        return OUT_OF_ORDER;
      }
      if (end == start
          && previous.path("role").equals(next.path("role"))
          && previous.path("block").equals(next.path("block"))
          && previous.path("takenBy").equals(next.path("takenBy"))) {
        return MERGEABLE;
      }
      return VALID;
    }

    private static int compareRow(JsonNode left, JsonNode right) {
      int y = Long.compare(left.path("y").asLong(), right.path("y").asLong());
      return y == 0 ? Long.compare(left.path("z").asLong(), right.path("z").asLong()) : y;
    }
  }

  /// The schema validators and grammar shared by every case.
  private record Contracts(
      ContractSchemas.Loaded elements,
      ContractSchemas.Loaded cells,
      ContractSchemas.Loaded status,
      ContractSchemas.Loaded context,
      Language language,
      Set<String> ids) {
    Contracts {
      ids = Set.copyOf(ids);
    }
  }

  /// Loads every schema a transcript's results are checked against, or reports why one cannot be.
  private static java.util.Optional<Contracts> contracts(Path repository, List<Finding> findings)
      throws IOException {
    var elements = ContractSchemas.load(repository, "lsp-elements.schema.json");
    var cells = ContractSchemas.load(repository, "lsp-element-cells.schema.json");
    var status = ContractSchemas.load(repository, "lsp-status.schema.json");
    var context = ContractSchemas.load(repository, "lsp-context.schema.json");
    for (var schema : List.of(elements, cells, status, context)) {
      findings.addAll(schema.findings());
      if (schema.loaded().isEmpty()) {
        return java.util.Optional.empty();
      }
    }
    return java.util.Optional.of(
        new Contracts(
            elements.loaded().orElseThrow(),
            cells.loaded().orElseThrow(),
            status.loaded().orElseThrow(),
            context.loaded().orElseThrow(),
            language(repository),
            requirementIds(repository)));
  }

  static Language language(Path repository) throws IOException {
    return new Language(
        Ebnf.read(Files.readString(repository.resolve(GRAMMAR), StandardCharsets.UTF_8)));
  }

  /// Reads the independent coverage inventory so a missing fixture cannot erase a requirement.
  static Set<String> requirementIds(Path repository) throws IOException {
    List<String> lines =
        Files.readAllLines(repository.resolve(REQUIREMENTS), StandardCharsets.UTF_8);
    if (lines.isEmpty()) {
      throw new IOException(REQUIREMENTS + " must declare at least one requirement ID");
    }
    var ids = new TreeSet<String>(ORDER);
    for (int i = 0; i < lines.size(); i++) {
      String id = lines.get(i);
      if (!CITATION.matcher(id).matches() || !ids.add(id)) {
        throw new IOException(
            REQUIREMENTS + ":" + (i + 1) + ": expected a unique LSP requirement ID");
      }
    }
    return Set.copyOf(ids);
  }

  /// The negotiated unit of an LSP position's character member.
  enum Encoding {
    UTF32,
    UTF16
  }

  private LspFixtures() {}

  /// Checks one transcript against the real contracts while a test supplies its planner boundary.
  static List<Finding> checkCase(Path repository, Path directory, Planner planner)
      throws IOException {
    var findings = new ArrayList<Finding>();
    var contracts = contracts(repository, findings);
    if (contracts.isPresent()) {
      new Session(repository, directory, contracts.orElseThrow(), planner, findings)
          .check(new TreeSet<>(ORDER));
    }
    return List.copyOf(findings);
  }

  /// Enumerates every fixture and refuses both an absent directory and an empty one.
  static List<Finding> check(Path repository, Planner planner) throws IOException {
    var findings = new ArrayList<Finding>();
    var loaded = contracts(repository, findings);
    if (loaded.isEmpty()) {
      return List.copyOf(findings);
    }
    Contracts contracts = loaded.orElseThrow();
    Set<String> ids = contracts.ids();
    Path root = FixtureRoots.resolve(repository, FIXTURES);
    List<Path> cases = Files.isDirectory(root) ? children(root) : List.of();
    if (cases.isEmpty()) {
      findings.add(new Finding(FIXTURES, 0, "the language server contract has no fixtures"));
      return List.copyOf(findings);
    }

    var cited = new TreeSet<String>(ORDER);
    findings.addAll(
        LspLifetimeFixtures.check(
            FixtureRoots.resolve(repository, "engine/conformance/fixtures/lsp-lifetime"),
            ids,
            cited));
    for (Path directory : cases) {
      if (!Files.isDirectory(directory)) {
        findings.add(new Finding(FIXTURES, 0, "only case directories are allowed"));
        continue;
      }
      new Session(repository, directory, contracts, planner, findings).check(cited);
    }
    for (String id : ids.stream().sorted(ORDER).toList()) {
      if (!cited.contains(id)) {
        findings.add(new Finding(REQUIREMENTS, 0, id + " is cited by no fixture"));
      }
    }
    return List.copyOf(findings);
  }

  /// Locate the token at the reported point, then follow a checked compound value to its end. The
  /// scanner treats strings and comments as units, even when they contain brackets.
  static int tokenEnd(String text, int from, JsonNode finding) {
    var tokens = TOKEN.matcher(text);
    while (tokens.find()) {
      if (tokens.start() > from) break;
      if (tokens.end() <= from) continue;
      int end = tokens.end();
      String token = tokens.group();
      if (!token.equals("[") && !token.equals("{")) return end;
      String code = finding.path("code").asString();
      String cause = finding.path("cause").asString();
      if (!code.equals("AE2004")
          && !(code.equals("AE2320") && cause.equals("no_roles"))
          && !(code.equals("AE2490") && cause.equals("no_names"))) return end;
      int depth = 1;
      while (tokens.find()) {
        switch (tokens.group()) {
          case "[", "{" -> depth++;
          case "]", "}" -> depth--;
          default -> {}
        }
        if (depth == 0) return tokens.end();
      }
      return end;
    }
    return from;
  }

  /// Reconstructs a session's buffers and independently projects each barrier's planner outcome.
  private static final class Session {
    private final Path repository;
    private final Path directory;
    private final Contracts contracts;
    private final Planner planner;
    private final List<Finding> findings;
    private final Map<String, Buffer> buffers = new TreeMap<>(ORDER);
    private final Map<String, JsonNode> requests = new TreeMap<>(ORDER);
    private final Map<String, JsonNode> errors = new TreeMap<>(ORDER);
    private final Map<String, JsonNode> diagnostics = new TreeMap<>(ORDER);
    private final Map<String, JsonNode> publishedDiagnostics = new TreeMap<>(ORDER);
    private final Set<String> resync = new TreeSet<>(ORDER);
    private JsonNode retained;
    private JsonNode currentFindings = JSON.createArrayNode();
    private Optional<JsonNode> currentFamilies = Optional.empty();
    // The findings of the compile, then those of open kits it does not hold.
    private JsonNode shownFindings = JSON.createArrayNode();
    private JsonNode catalog;
    private final Set<String> causes = new HashSet<>();
    private JsonNode currentLowered = JSON.createObjectNode();
    private JsonNode downgraded = JSON.createArrayNode();
    private JsonNode retainedLowered = JSON.createObjectNode();
    private String currentSnapshot;
    private boolean utf32;
    private boolean stale = true;
    private boolean initialized;
    private boolean initializeAccepted;
    private boolean shutdown;
    private boolean selectsSnapshot = true;
    private boolean selectsRegistry = true;
    private boolean statusOptIn;
    private boolean fixConfidence;
    private String hoverKind = "plaintext";
    private JsonNode client = JSON.createObjectNode();
    private int lastCompile;
    private int parseErrors;
    private int resyncNotifications;
    private Path disk;
    private Path effective;

    /// Creates one read-only transcript session and its independent planner boundary.
    Session(
        Path repository,
        Path directory,
        Contracts contracts,
        Planner planner,
        List<Finding> findings) {
      this.repository = repository;
      this.directory = directory;
      this.contracts = contracts;
      this.planner = planner;
      this.findings = findings;
    }

    /// Reads a case's messages and consumes all lines through explicit compile barriers.
    void check(Set<String> cited) throws IOException {
      if (!hasRequiredFiles()) {
        return;
      }
      recordCitations(cited);
      catalog = JSON.readTree(Files.readAllBytes(repository.resolve("contracts/findings.json")));
      for (JsonNode entry : catalog) {
        entry.path("causes").forEach(cause -> causes.add(cause.asString()));
      }
      JsonNode scenario = JSON.readTree(Files.readAllBytes(directory.resolve("scenario.json")));
      if (!scenario.path("base").isArray()
          || !scenario.path("turns").isArray()
          || scenario.path("turns").isEmpty()) {
        fail("scenario requires base and nonempty turns arrays");
        return;
      }
      selectsSnapshot = scenario.path("inputs").path("snapshot").asBoolean(true);
      selectsRegistry = scenario.path("inputs").path("registry").asBoolean(true);
      List<String> client =
          Files.readAllLines(directory.resolve("client.jsonl"), StandardCharsets.UTF_8);
      List<String> server =
          Files.readAllLines(directory.resolve("server.jsonl"), StandardCharsets.UTF_8);
      Path work = Files.createTempDirectory("ae-lsp-fixture-");
      disk = work.resolve("disk");
      Files.createDirectories(disk);
      try {
        for (JsonNode base : scenario.path("base")) {
          copy(
              FixtureRoots.resolve(repository, "engine/conformance/fixtures")
                  .resolve(base.asString()),
              disk,
              CopyMode.STORES);
        }
        copy(directory.resolve("site"), disk, CopyMode.ALL);
        replay(work, scenario.path("turns"), client, server);
      } finally {
        remove(work);
      }
    }

    private boolean hasRequiredFiles() {
      for (String file :
          List.of("case.txt", "scenario.json", "client.jsonl", "server.jsonl", "site")) {
        if (!Files.exists(directory.resolve(file))) {
          fail("missing " + file);
          return false;
        }
      }
      return true;
    }

    private void recordCitations(Set<String> cited) throws IOException {
      var matcher =
          CITATION.matcher(Files.readString(directory.resolve("case.txt"), StandardCharsets.UTF_8));
      if (!matcher.find()) {
        fail("case cites no requirement");
        return;
      }
      do {
        String id = matcher.group();
        if (!contracts.ids().contains(id)) {
          fail("unknown requirement " + id);
        }
        cited.add(id);
      } while (matcher.find());
    }

    /// A turn applies disk changes, then client messages, then the compile barrier and its replies.
    private void replay(Path work, JsonNode turns, List<String> client, List<String> server)
        throws IOException {
      int clientIndex = 0;
      int serverIndex = 0;
      for (JsonNode turn : turns) {
        if (!nonnegativeIntegers(turn.path("client"), turn.path("server"))) {
          fail("turn message counts must be nonnegative integers");
          return;
        }
        changeDisk(turn.path("disk"));
        int clientEnd = clientIndex + turn.path("client").asInt();
        int serverEnd = serverIndex + turn.path("server").asInt();
        if (clientEnd > client.size() || serverEnd > server.size()) {
          fail("turn consumes past the transcript");
          return;
        }
        for (; clientIndex < clientEnd; clientIndex++) {
          receive(client.get(clientIndex));
        }
        boolean compileBarrier = turn.path("compile").asBoolean();
        if (compileBarrier) {
          compile(work);
        }
        var published = new TreeMap<String, JsonNode>(ORDER);
        for (; serverIndex < serverEnd; serverIndex++) {
          send(server.get(serverIndex), published);
        }
        if (compileBarrier && resync.isEmpty()) {
          equal(
              expectedDiagnostics(),
              identities(published),
              "diagnostics differ from same-byte ae plan findings");
        }
      }
      if (clientIndex != client.size() || serverIndex != server.size()) {
        fail("turns leave unconsumed transcript lines");
      }
      if (!requests.isEmpty()) {
        fail("requests have no response: " + requests.keySet());
      }
      equal(parseErrors, resyncNotifications, "parse errors each require one resync notification");
    }

    /// Check both types before either conversion, which can fail for an out-of-range integer.
    private static boolean nonnegativeIntegers(JsonNode first, JsonNode second) {
      return first.isIntegralNumber()
          && second.isIntegralNumber()
          && first.asLong() >= 0
          && second.asLong() >= 0;
    }

    /// Applies file watcher changes without letting a fixture escape its temporary site.
    private void changeDisk(JsonNode changes) throws IOException {
      for (var entry : changes.properties()) {
        Path target = inside(disk, entry.getKey());
        if (entry.getValue().isNull()) {
          Files.deleteIfExists(target);
        } else {
          Files.createDirectories(target.getParent());
          Files.write(target, HexFormat.of().parseHex(entry.getValue().asString()));
        }
      }
    }

    /// Accepts valid full-text notifications and records request identities before checking
    /// replies.
    private void receive(String line) throws IOException {
      try {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        ReferenceJson.Json value = ReferenceJson.parse(bytes);
        if (!Arrays.equals(ReferenceJson.write(value), bytes)) {
          fail("client message is not canonical JSON");
        }
      } catch (ReferenceJson.Refused refused) {
        parseErrors++;
        resync.addAll(buffers.keySet());
        requests.put("null", JSON.createObjectNode().put("method", "parse-error"));
        errors.put("null", error(-32700, "Parse error"));
        return;
      }
      JsonNode message = JSON.readTree(line);
      String method = message.path("method").asString();
      JsonNode params = message.path("params");
      if (message.has("id")) {
        if (requests.put(message.path("id").toString(), message) != null) {
          fail("duplicate outstanding request id");
        }
        JsonNode error = dispatchError(message);
        if (error != null) {
          errors.put(message.path("id").toString(), error);
        }
      }

      switch (method) {
        case "initialize" -> {
          if (!errors.containsKey(message.path("id").toString())) {
            acceptCapabilities(params.path("capabilities"));
            selectContext(params.path("initializationOptions").path("ae").path("context"));
            initializeAccepted = true;
          }
        }
        case "initialized" -> initialized = true;
        case "ae/setContext" -> {
          // The server applies an accepted change before it answers, so a compile barrier after the
          // request already uses the new selection.
          if (initializeAccepted && !shutdown && contextError(params) == null) {
            selectContext(params);
          }
        }
        case "shutdown" -> {
          if (!errors.containsKey(message.path("id").toString())) {
            shutdown = true;
          }
        }
        case "$/cancelRequest" -> {
          String id = params.path("id").toString();
          if (requests.containsKey(id)) {
            errors.put(id, error(-32800, "Request cancelled"));
          }
        }
        case "textDocument/didOpen" -> open(params.path("textDocument"));
        case "textDocument/didChange" -> change(params);
        case "textDocument/didClose" -> {
          String path = path(params.path("textDocument").path("uri").asString());
          boolean held = buffers.remove(path) != null;
          resync.remove(path);
          stale |= held || !isKit(path);
        }
        case "textDocument/didSave" -> {
          String path = path(params.path("textDocument").path("uri").asString());
          stale |= buffers.containsKey(path) || !isKit(path);
        }
        case "workspace/didChangeWatchedFiles" -> stale = true;
        default -> {}
      }
    }

    private void acceptCapabilities(JsonNode capabilities) {
      client = capabilities;
      utf32 = false;
      for (var encoding : capabilities.path("general").path("positionEncodings")) {
        if ("utf-32".equals(encoding.asString())) utf32 = true;
      }
      statusOptIn = capabilities.path("experimental").path("ae").path("status").asBoolean(false);
      JsonNode requested = capabilities.path("experimental").path("ae").path("fixConfidence");
      fixConfidence = requested.isBoolean() && requested.asBoolean();
      hoverKind = "plaintext";
      for (var format : capabilities.path("textDocument").path("hover").path("contentFormat")) {
        if (format.asString().equals("markdown") || format.asString().equals("plaintext")) {
          hoverKind = format.asString();
          break;
        }
      }
    }

    private void selectContext(JsonNode context) {
      selectsSnapshot = select(context, "snapshot", selectsSnapshot);
      selectsRegistry = select(context, "registry", selectsRegistry);
    }

    /// Whether a context member leaves an input selected: absent keeps it, null clears it, and a
    /// selector selects it, since every case's stored directories hold one file each.
    private static boolean select(JsonNode context, String input, boolean current) {
      if (!context.has(input)) {
        return current;
      }
      return !context.path(input).isNull();
    }

    /// Holds an opened document's text, except that of a kit the server does not accept.
    private void open(JsonNode document) throws IOException {
      String path = path(document.path("uri").asString());
      if (isKit(path) && !isDataKit(path)) return;
      buffers.put(
          path, new Buffer(document.path("text").asString(), document.path("version").asInt()));
      stale = true;
    }

    /// Whether a kit is a data file of the site or of a locked library, which makes it a document.
    private boolean isDataKit(String path) throws IOException {
      Optional<String> library = libraryOf(path);
      String below = library.map(root -> path.substring(root.length() + 1)).orElse(path);
      return isKit(path)
          && below.startsWith("data/")
          && !below.startsWith("data/solved/")
          && (library.isPresent() || !below.startsWith("data/stores/"));
    }

    /// Rejects ranged and non-increasing changes without changing the accepted version map.
    private void change(JsonNode params) {
      String path = path(params.path("textDocument").path("uri").asString());
      Buffer before = buffers.get(path);
      JsonNode changes = params.path("contentChanges");
      int version = params.path("textDocument").path("version").asInt();
      if (before == null
          || version <= before.version()
          || changes.size() != 1
          || changes.get(0).has("range")
          || !changes.get(0).path("text").isString()) {
        return;
      }
      buffers.put(path, new Buffer(changes.get(0).path("text").asString(), version));
      resync.remove(path);
      stale = true;
    }

    /// Plans exactly the disk exception and accepted overlay bytes of the current version set.
    private void compile(Path work) throws IOException {
      if (!initialized || !resync.isEmpty()) {
        fail("compile barrier before initialization or resynchronization");
        return;
      }
      overlay(work.resolve("effective"));
      currentSnapshot = snapshot();
      // The planner stages a world. The independent transcript reader still needs the original
      // effective bytes for source positions, open kits and diagnostic ranges.
      Path planning = work.resolve("planning");
      remove(planning);
      copy(effective, planning, CopyMode.ALL);
      JsonNode planned = planner.plan(planning);
      currentFindings = planned.path("findings");
      // Before the findings are narrowed below, since one of them can say the lock does not load.
      currentFamilies = families(currentFindings);
      currentLowered = planned.path("lowered");
      downgraded = planned.path("downgraded");
      if (!selectsSnapshot || !selectsRegistry) {
        // Without both stored files only the checks that need neither run: the plan's findings of
        // reading, binding and form, and the unknown reads lowering would raise before any
        // lowerer, and nothing is lowered.
        ArrayNode sourceOnly = JSON.createArrayNode();
        for (JsonNode finding : currentFindings) {
          String code = finding.path("code").asString();
          boolean source =
              code.startsWith("AE1")
                  || code.startsWith("AE2")
                  || List.of("AE3001", "AE3002", "AE3480").contains(code)
                  || code.equals("AE3003")
                      && finding.path("cause").asString().equals("unknown_read");
          if (source) {
            sourceOnly.add(finding);
          }
        }
        currentFindings = sourceOnly;
        currentLowered = JSON.createObjectNode();
        downgraded = JSON.createArrayNode();
      }
      stale = !currentFindings.isEmpty();
      shownFindings = withOpenKits();
    }

    /// Copies the disk site and writes each accepted overlay over its file there.
    private void overlay(Path directory) throws IOException {
      effective = directory;
      remove(effective);
      copy(disk, effective, CopyMode.ALL);
      for (var entry : buffers.entrySet()) {
        Path target = inside(effective, entry.getKey());
        // A kit that is not on disk has no file for a member to name.
        if (isKit(entry.getKey()) && !Files.exists(target)) continue;
        if (!Files.exists(target) || validUtf8(Files.readAllBytes(target))) {
          Files.createDirectories(target.getParent());
          Files.writeString(target, entry.getValue().text(), StandardCharsets.UTF_8);
        }
      }
    }

    /// The findings an editor shows: the compile's, then those of each open kit the plan has none
    /// of, which is a kit no member names or one in a site whose plan stopped before reading kits.
    private ArrayNode withOpenKits() throws IOException {
      ArrayNode shown = JSON.createArrayNode();
      var planned = new TreeSet<String>(ORDER);
      for (JsonNode finding : currentFindings) {
        shown.add(finding);
        planned.add(finding.path("path").asString("site.ae"));
      }
      for (var entry : buffers.entrySet()) {
        String path = entry.getKey();
        if (!isKit(path) || planned.contains(path) || !isDataKit(path)) continue;
        kitFindings(path, entry.getValue()).forEach(shown::add);
      }
      return shown;
    }

    /// What the kit fixtures' reading of one open kit finds, in the shape the planner gives.
    private List<ObjectNode> kitFindings(String path, Buffer buffer) throws IOException {
      var reading = contracts.language().read(path, kitBytes(path, buffer));
      List<String> lines = KitSyntax.findings(reading);
      if (lines.isEmpty()) {
        lines = KitReference.findings(reading.source(), registry(), currentFamilies);
      }
      var found = new ArrayList<ObjectNode>();
      for (String line : lines) {
        String[] parts = line.split(" ", 5);
        String name = parts.length == 5 ? parts[4] : "";
        int colon = parts[3].indexOf(':');
        // The one grammar finding of the corpus that says more than the catalog's message.
        String message =
            parts[1].equals("nested_too_deep")
                ? "Lists and records nest at most 64 deep."
                : catalog.path(parts[0]).path("message").asString();
        ObjectNode finding = JSON.createObjectNode().put("code", parts[0]).put("cause", parts[1]);
        finding.put("path", path);
        finding.put("line", Integer.parseInt(parts[3].substring(0, colon)));
        finding.put("column", Integer.parseInt(parts[3].substring(colon + 1)));
        if (!name.isEmpty()) finding.put("name", name);
        for (String slot : List.of("{member}", "{type}", "{name}")) {
          message = message.replace(slot, name);
        }
        finding.put("message", message.replace("{cause}", parts[1]));
        found.add(finding);
      }
      return found;
    }

    /// The bytes a compile reads for an open kit: its effective file, or its text when it has none.
    private byte[] kitBytes(String path, Buffer buffer) throws IOException {
      Path file = inside(effective, path);
      return Files.exists(file)
          ? Files.readAllBytes(file)
          : buffer.text().getBytes(StandardCharsets.UTF_8);
    }

    /// What the block packs of the lock declare, by block id, as the compile reads them for a kit,
    /// or none when a finding of the lock or of a jar says that the lock does not load.
    private Optional<JsonNode> families(JsonNode findings) throws IOException {
      for (JsonNode finding : findings) {
        String path = finding.path("path").asString("");
        if (finding.path("code").asString().startsWith("AE8")
            && (path.equals("ae.lock")
                || path.startsWith(".ae/components/")
                || path.startsWith(".ae/libraries/"))) {
          return Optional.empty();
        }
      }

      ObjectNode families = JSON.createObjectNode();
      for (String jar : lockedJars(effective)) {
        try (var archive = new ZipFile(effective.resolve(jar).toFile())) {
          ZipEntry entry = archive.getEntry("families.json");
          if (entry == null) continue;
          try (var declared = archive.getInputStream(entry)) {
            families.setAll((ObjectNode) JSON.readTree(declared.readAllBytes()));
          }
        }
      }
      return Optional.of(families);
    }

    /// The path of each component jar that a site's lock names, relative to the site.
    private List<String> lockedJars(Path site) throws IOException {
      var jars = new ArrayList<String>();
      Path lock = site.resolve("ae.lock");
      if (Files.isRegularFile(lock)) {
        for (var component :
            JSON.readTree(Files.readAllBytes(lock)).path("components").properties()) {
          jars.add(
              ".ae/components/"
                  + component.getValue().asString().substring("sha256:".length())
                  + ".jar");
        }
      }
      return jars;
    }

    /// The registry dump the compile judges a kit against, when one is selected.
    private Optional<JsonNode> registry() throws IOException {
      Path store = effective.resolve(ContextInput.REGISTRY.store);
      if (!selectsRegistry || !Files.isDirectory(store)) return Optional.empty();
      try (Stream<Path> dumps = Files.list(store)) {
        Optional<Path> dump = dumps.findFirst();
        return dump.isPresent()
            ? Optional.of(JSON.readTree(Files.readAllBytes(dump.get())))
            : Optional.empty();
      }
    }

    /// Checks canonical server bytes, dispatch relationships, custom schemas and editor shapes.
    private void send(String line, Map<String, JsonNode> published) throws IOException {
      try {
        ReferenceJson.read(line.getBytes(StandardCharsets.UTF_8));
      } catch (ReferenceJson.Refused refused) {
        fail("server message is not canonical JSON: " + refused.getMessage());
        return;
      }
      JsonNode message = JSON.readTree(line);
      equal("2.0", message.path("jsonrpc").asString(), "JSON-RPC version");
      if (message.path("method").asString().equals("textDocument/publishDiagnostics")) {
        JsonNode params = message.path("params");
        String path = path(params.path("uri").asString());
        if (!published.isEmpty()
            && ORDER.compare(
                    published.keySet().stream().reduce((_, last) -> last).orElseThrow(), path)
                >= 0) {
          fail("diagnostic publications are not in path order");
        }
        if (published.put(path, params) != null) {
          fail("duplicate diagnostic publication in a compile");
        }
        publishedDiagnostics.put(params.path("uri").asString(), params.path("diagnostics"));
        if (!resync.isEmpty()) {
          fail("diagnostics published during resynchronization");
        }
        return;
      }
      if (message.path("method").asString().equals("ae/resync")) {
        resyncNotifications++;
        if (message.has("params")) {
          fail("resync has params");
        }
        return;
      }
      if (message.path("method").asString().equals("ae/status")) {
        if (!statusOptIn) {
          fail("status notification to a client that did not ask for one");
        }
        status(message.path("params"));
        return;
      }
      JsonNode request = requests.remove(message.path("id").toString());
      if (message.has("result") == message.has("error")) {
        fail("response requires exactly one of result and error");
      }
      if (request == null) {
        fail("response has no outstanding request");
        return;
      }
      response(request, message);
    }

    /// Separates transport, model and standard editor response checks by the requested method.
    private void response(JsonNode request, JsonNode response) throws IOException {
      String method = request.path("method").asString();
      JsonNode result = response.path("result");
      JsonNode expectedError = errors.remove(response.path("id").toString());
      if (expectedError == null
          && (method.startsWith("ae/") || method.startsWith("textDocument/"))) {
        expectedError = modelError(request);
      }
      if (expectedError != null) {
        equal(expectedError, response.path("error"), "request error");
        return;
      }
      if (response.has("error")) {
        if (method.equals("textDocument/rename")) {
          refusedRename(response.path("error"));
          return;
        }
        fail("request unexpectedly returned an error");
        return;
      }

      switch (method) {
        case "initialize" -> {
          JsonNode expected = capabilities(utf32 ? Encoding.UTF32 : Encoding.UTF16);
          renameProvider((ObjectNode) expected.path("capabilities"), client);
          equal(expected, result, "initialize capabilities");
        }
        case "shutdown" -> equal(true, result.isNull(), "shutdown result is null");
        case "ae/elements" -> elements(result);
        case "ae/elementCells" -> cells(request.path("params"), result);
        case "textDocument/formatting" -> formatting(request.path("params"), result);
        case "textDocument/completion" -> completion(result);
        case "textDocument/hover" -> {
          if (!result.isNull()) {
            equal(hoverKind, result.path("contents").path("kind").asString(), "hover content kind");
            range(result.path("range"));
          }
        }
        case "textDocument/documentSymbol" -> locations(result, "location");
        case "textDocument/definition", "textDocument/references" -> locations(result, "");
        case "textDocument/prepareRename" -> prepareRename(request, result);
        case "textDocument/rename" -> rename(request.path("params"), result);
        case "textDocument/codeAction" -> codeActions(request, result);
        case "ae/context" -> context(result);
        case "ae/setContext" -> {
          context(result);
          equal(selectsSnapshot, !result.path("snapshot").isNull(), "context snapshot selection");
          equal(selectsRegistry, !result.path("registry").isNull(), "context registry selection");
        }
        case "ae/status" -> status(result);
        default -> fail("unrecognized request received a successful response: " + method);
      }
      if (List.of(
              "textDocument/completion",
              "textDocument/hover",
              "textDocument/definition",
              "textDocument/references",
              "textDocument/documentSymbol")
          .contains(method)) {
        var editor =
            new LspEditorFixtures(
                new LspEditorFixtures.Inputs(
                    repository, effective == null ? disk : effective, contracts.language(), utf32));
        JsonNode expected =
            method.equals("textDocument/hover") ? diagnosticHover(request.path("params")) : null;
        if (expected == null) {
          expected = editor.answer(request);
        }
        if (method.equals("textDocument/hover")) {
          equal(
              hover(expected),
              hover(result),
              "hover differs from grammar, registrations and findings");
        } else {
          equal(expected, result, "editor result differs from grammar and registrations");
        }
      }
    }

    /// What a hover is about, compared without its prose: its range, and the name its title begins
    /// with followed by the type or owner the reference gives, or the finding's code and cause. The
    /// prose itself is the review corpus's to judge.
    private JsonNode hover(JsonNode hover) {
      if (hover.isNull()) {
        return hover;
      }
      String value = hover.path("contents").path("value").asString();
      String title =
          hoverKind.equals("markdown")
                  && hover.path("contents").path("kind").asString().equals("markdown")
              ? value.lines().skip(1).findFirst().orElse("")
              : value.lines().findFirst().orElse("");
      ObjectNode identity = JSON.createObjectNode();
      identity.set("range", hover.path("range"));
      int owner = title.lastIndexOf("  (");
      identity.put("head", title.split("[ :]", 2)[0]);
      identity.put(
          "type",
          title.contains(": ") && !title.contains(" <name> ")
              ? title.substring(title.indexOf(": ") + 2).split(" ", 2)[0]
              : "");
      identity.put(
          "owner",
          owner >= 0
              ? title.substring(owner + 3, title.length() - 1)
              : title.matches("[a-z][a-z0-9_]* \\([^)]*\\)")
                  ? title.substring(title.indexOf('(') + 1, title.length() - 1)
                  : "");
      identity.put("cause", title.matches("AE[0-9]{4} [a-z_]+") ? title.substring(7) : "");
      return identity;
    }

    /// Checks a rename: an element is written in one file, so the edit is for the requested
    /// document alone, and each replacement writes the new name.
    private void rename(JsonNode params, JsonNode result) {
      JsonNode changes = result.path("changes");
      JsonNode edits = changes.path(params.path("textDocument").path("uri").asString());
      if (changes.size() != 1 || !edits.isArray() || edits.isEmpty()) {
        fail("a rename does not edit the requested document alone");
        return;
      }
      for (JsonNode edit : edits) {
        range(edit.path("range"));
        equal(params.path("newName"), edit.path("newText"), "rename replacement text");
      }
    }

    /// Checks the shape of a refused rename. The model does not read local names, so it does not
    /// judge whether a rename is refused or why.
    private void refusedRename(JsonNode error) {
      equal(-32803, error.path("code").asInt(), "refused rename code");
      if (error.path("message").asString("").isEmpty() || error.has("data")) {
        fail("a refused rename says why in its message and carries no data");
      }
    }

    /// Checks the range a rename would replace, which a kit has none of.
    private void prepareRename(JsonNode request, JsonNode result) {
      if (ofKit(request)) equal(true, result.isNull(), "a kit offers no rename");
      if (!result.isNull()) range(result);
    }

    /// Checks code actions: quick fixes that each carry one diagnostic and an edit by URI.
    private void codeActions(JsonNode request, JsonNode result) {
      if (ofKit(request)) equal(0, result.size(), "a kit has no quick fix");
      if (!result.isArray()) {
        fail("code actions are not an array");
        return;
      }
      for (JsonNode action : result) {
        if (!action.path("title").isString()
            || !action.path("kind").asString().equals("quickfix")
            || action.path("diagnostics").size() != 1
            || !action.path("edit").path("changes").isObject()
            || !action.path("data").path("effect").isString()) {
          fail("a code action is not a described quick fix with one diagnostic and an edit");
          continue;
        }
        actionConfidence(request, action);
        for (var change : action.path("edit").path("changes").properties()) {
          if (!change.getKey().startsWith(URI)) {
            fail("a code action edits outside the site");
          }
          for (JsonNode edit : change.getValue()) {
            range(edit.path("range"));
            if (edit.has("sure")) fail("fix confidence belongs in action data, not the edit");
          }
        }
      }
    }

    /// A quick fix carries the published diagnostic and the confidence of its own fix.
    private void actionConfidence(JsonNode request, JsonNode action) {
      String uri = request.path("params").path("textDocument").path("uri").asString();
      JsonNode diagnostic = action.path("diagnostics").path(0);
      boolean published = false;
      for (JsonNode entry : publishedDiagnostics.getOrDefault(uri, JSON.createArrayNode())) {
        if (entry.equals(diagnostic)) published = true;
      }
      if (!published) fail("a code action does not carry its published diagnostic");
      JsonNode data = action.path("data");
      for (JsonNode fix : diagnostic.path("data").path("fixes")) {
        if (fix.path("title").equals(action.path("title"))
            && fix.path("effect").equals(data.path("effect"))
            && fix.path("sure").equals(data.path("sure"))) {
          return;
        }
      }
      fail("a code action does not match a diagnostic fix and its confidence");
    }

    /// Checks a context result against its schema.
    private void context(JsonNode result) {
      var violations = contracts.context().schema().validate(result);
      if (!violations.isEmpty()) {
        fail("context violates its schema: " + violations);
      }
    }

    /// Checks a status against its schema and the stored files the session selects.
    private void status(JsonNode status) {
      var violations = contracts.status().schema().validate(status);
      if (!violations.isEmpty()) {
        fail("status violates its schema: " + violations);
        return;
      }
      for (JsonNode check : status.path("checks")) {
        boolean world = check.path("name").asString().equals("world");
        boolean registry = check.path("name").asString().equals("registry");
        boolean needed = world ? selectsSnapshot && selectsRegistry : !registry || selectsRegistry;
        if (!needed && !check.path("state").asString().equals("unavailable")) {
          fail("a check that needs an unselected stored file is not unavailable: " + check);
        }
      }
    }

    /// Gives a finding's explanation precedence over the ordinary token hover.
    private JsonNode diagnosticHover(JsonNode params) throws IOException {
      String path = path(params.path("textDocument").path("uri").asString());
      String cursor = positionKey(params.path("position"));
      for (JsonNode finding : shownFindings) {
        if (!finding.path("path").asString("site.ae").equals(path)) {
          continue;
        }
        JsonNode range = diagnosticRange(path, finding);
        if (ORDER.compare(cursor, positionKey(range.path("start"))) >= 0
            && ORDER.compare(cursor, positionKey(range.path("end"))) < 0) {
          String title = finding.path("code").asString() + " " + finding.path("cause").asString();
          ObjectNode hover = JSON.createObjectNode();
          hover
              .putObject("contents")
              .put("kind", hoverKind)
              .put("value", hoverKind.equals("markdown") ? "```ae\n" + title : title);
          hover.set("range", range);
          return hover;
        }
      }
      return null;
    }

    /// Checks request lifecycle at receipt, before later notifications can advance its phase.
    private JsonNode dispatchError(JsonNode request) {
      String method = request.path("method").asString();
      if (shutdown) {
        return error(-32600, "Invalid Request");
      }
      if (method.equals("initialize")) {
        return initializeError(request.path("params"));
      }
      if (!initializeAccepted) {
        return error(-32002, "Server not initialized");
      }
      if (!List.of(
              "shutdown",
              "ae/elements",
              "ae/elementCells",
              "ae/context",
              "ae/setContext",
              "ae/status",
              "ae/workspace/kit",
              "textDocument/completion",
              "textDocument/hover",
              "textDocument/definition",
              "textDocument/references",
              "textDocument/prepareRename",
              "textDocument/rename",
              "textDocument/documentSymbol",
              "textDocument/formatting",
              "textDocument/codeAction")
          .contains(method)) {
        return error(-32601, "Method not found");
      }
      return null;
    }

    private JsonNode initializeError(JsonNode params) {
      if (initializeAccepted) {
        return error(-32600, "Invalid Request");
      }
      JsonNode folders = params.path("workspaceFolders");
      String root =
          folders.isArray() && folders.size() == 1
              ? folders.get(0).path("uri").asString()
              : params.path("rootUri").asString();
      if (folders.isArray() && folders.size() != 1 || !root.equals("file:///site")) {
        return error(-32602, "Invalid params");
      }
      JsonNode context = params.path("initializationOptions").path("ae").path("context");
      for (ContextInput input : ContextInput.values()) {
        JsonNode value = context.path(input.member);
        if (hasSelector(value) && (!value.isString() || selectorDigits(value.asString()) == null)) {
          return error(-32602, "Invalid params");
        }
      }
      return null;
    }

    private static boolean hasSelector(JsonNode value) {
      return !value.isMissingNode() && !value.isNull();
    }

    private static String selectorDigits(String text) {
      String digits = text.startsWith("sha256:") ? text.substring(7) : text;
      return SELECTOR.matcher(digits).matches() ? digits : null;
    }

    /// The error `ae/setContext` gives, worked out from the stored files on disk: invalid params
    /// for a malformed request, a rejection naming each selector that matches no file or several,
    /// and none for a request it accepts.
    private JsonNode contextError(JsonNode params) throws IOException {
      if (!params.isObject() || !(params.has("snapshot") || params.has("registry"))) {
        return error(-32602, "Invalid params");
      }
      ArrayNode problems = JSON.createArrayNode();
      for (ContextInput input : ContextInput.values()) {
        JsonNode value = params.path(input.member);
        if (!hasSelector(value)) {
          continue;
        }
        String digits = selectorDigits(value.asString());
        if (!value.isString() || digits == null) {
          return error(-32602, "Invalid params");
        }
        List<String> candidates = contextCandidates(disk.resolve(input.store), digits);
        if (candidates.size() != 1) {
          ObjectNode problem = problems.addObject();
          problem
              .put("input", input.member)
              .put("selector", digits)
              .put("cause", candidates.isEmpty() ? "unknown" : "ambiguous");
          ArrayNode list = problem.putArray("candidates");
          candidates.forEach(list::add);
        }
      }
      if (problems.isEmpty()) {
        return null;
      }
      ObjectNode rejected =
          JSON.createObjectNode().put("code", -32803).put("message", "Context rejected");
      rejected.putObject("data").set("problems", problems);
      return rejected;
    }

    private static List<String> contextCandidates(Path directory, String digits)
        throws IOException {
      var candidates = new TreeSet<String>(ORDER);
      if (Files.isDirectory(directory)) {
        try (Stream<Path> files = Files.list(directory)) {
          files
              .map(file -> file.getFileName().toString())
              .filter(name -> name.startsWith(digits) && name.endsWith(".json"))
              .forEach(name -> candidates.add(name.substring(0, name.length() - 5)));
        }
      }
      return List.copyOf(candidates);
    }

    /// Verifies model selection errors against retained identity rather than trusting error JSON.
    private JsonNode modelError(JsonNode request) throws IOException {
      String method = request.path("method").asString();
      if (method.equals("ae/context")) {
        return request.has("params") ? error(-32602, "Invalid params") : null;
      }
      if (method.equals("ae/setContext")) {
        return contextError(request.path("params"));
      }
      if (!resync.isEmpty()) {
        return error(-32801, "Content modified");
      }
      if (method.equals("ae/status")) {
        return request.has("params") ? error(-32602, "Invalid params") : null;
      }
      if (method.startsWith("textDocument/")) {
        return documentError(method, request.path("params"));
      }
      if (method.equals("ae/workspace/kit")) {
        return kitSizeError(request);
      }
      return method.equals("ae/elementCells") ? elementCellsError(request.path("params")) : null;
    }

    /// The error of a kit request whose answer is longer than a response may be, computed from the
    /// kit of its text, or null for an answer that can be sent.
    private JsonNode kitSizeError(JsonNode request) {
      var kits = new ServeKits(contracts.language(), utf32, new HashSet<>());
      Optional<JsonNode> result =
          kits.answer("ae/workspace/kit", request.path("params")).flatMap(ServeKits.Answer::result);
      if (result.isEmpty()) {
        return null;
      }
      ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0");
      response.set("id", request.path("id"));
      response.set("result", result.orElseThrow());
      if (JSON.writeValueAsBytes(response).length <= RESPONSE_BOUND) {
        return null;
      }
      ObjectNode refused = JSON.createObjectNode().put("code", -32803);
      refused.put("message", "Response too large").putObject("data").put("limit", RESPONSE_BOUND);
      return refused;
    }

    private JsonNode documentError(String method, JsonNode params) throws IOException {
      String uri = params.path("textDocument").path("uri").asString();
      if (!uri.startsWith(URI)) {
        return error(-32602, "Invalid params");
      }
      if (isKit(path(uri))) {
        return kitError(method, params, path(uri));
      }
      Path document = inside(effective == null ? disk : effective, path(uri));
      if (!Files.isRegularFile(document)) {
        return error(-32602, "Invalid params");
      }
      if (List.of(
              "textDocument/documentSymbol", "textDocument/formatting", "textDocument/codeAction")
          .contains(method)) {
        return null;
      }
      return positionError(
          Files.readString(document, StandardCharsets.UTF_8), params.path("position"));
    }

    /// A kit is answered when it is a data file of the site or of a locked library and its text is
    /// open. Formatting a library's kit is answered open or not, since it has no edit either way.
    private JsonNode kitError(String method, JsonNode params, String path) throws IOException {
      boolean open = isDataKit(path) && buffers.containsKey(path);
      if (method.equals("textDocument/formatting")) {
        boolean answered = open || (isDataKit(path) && libraryOf(path).isPresent());
        return answered ? null : error(-32602, "Invalid params");
      }
      if (!open) return error(-32602, "Invalid params");
      if (method.equals("textDocument/documentSymbol")
          || method.equals("textDocument/codeAction")) {
        return null;
      }
      JsonNode invalid = positionError(buffers.get(path).text(), params.path("position"));
      if (invalid != null || !method.equals("textDocument/rename")) return invalid;
      // A rename of a kit answers as one at a place with no name does.
      return error(-32803, "Only a name that is local to an element can be renamed.");
    }

    private static boolean ofKit(JsonNode request) {
      return isKit(request.path("params").path("textDocument").path("uri").asString());
    }

    private JsonNode positionError(String text, JsonNode position) {
      boolean valid =
          nonnegativeIntegers(position.path("line"), position.path("character"))
              && validPosition(
                  text, position.path("line").asLong(), position.path("character").asLong());
      return valid ? null : error(-32602, "Invalid params");
    }

    /// The directory of the locked library that holds a path, or empty for a path of the site.
    private Optional<String> libraryOf(String path) throws IOException {
      return lockedLibraries().stream().filter(root -> path.startsWith(root + "/")).findFirst();
    }

    /// Lines must exist. A character beyond the end of an existing line is clamped by the editor.
    private boolean validPosition(String text, long line, long character) {
      int start = 0;
      for (long i = 0; i < line; i++) {
        int next = text.indexOf('\n', start);
        if (next < 0) {
          return false;
        }
        start = next + 1;
      }
      int newline = text.indexOf('\n', start);
      int end = newline < 0 ? text.length() : newline;
      if (utf32 || character == 0 || character >= end - start) {
        return true;
      }
      int offset = start + (int) character;
      return !(Character.isHighSurrogate(text.charAt(offset - 1))
          && Character.isLowSurrogate(text.charAt(offset)));
    }

    private JsonNode elementCellsError(JsonNode params) {
      if (retained == null || !retained.path("snapshot").equals(params.path("snapshot"))) {
        return error(-32801, "Content modified");
      }
      for (JsonNode element : retained.path("elements")) {
        if (matchesElement(element, params)) {
          return element.path("lowered").asBoolean()
              ? null
              : error(-32602, "Element was not lowered");
        }
      }
      return error(-32602, "Unknown element");
    }

    private static boolean matchesElement(JsonNode element, JsonNode params) {
      return element.path("path").equals(params.path("path"))
          && element.path("range").path("start").equals(params.path("start"));
    }

    /// Verifies bound-snapshot identity and preserves previous model bytes on syntax or bind
    /// failure.
    private void elements(JsonNode result) throws IOException {
      var violations = contracts.elements().schema().validate(result);
      violations.forEach(e -> fail("elements schema: " + e));
      if (!violations.isEmpty()) {
        return;
      }
      boolean bindFailed = false;
      for (JsonNode finding : currentFindings) {
        String code = finding.path("code").asString();
        bindFailed |= code.startsWith("AE1") || code.startsWith("AE2") || code.startsWith("AE8");
      }
      if (currentSnapshot == null || bindFailed) {
        ObjectNode expected =
            retained == null ? JSON.createObjectNode() : (ObjectNode) retained.deepCopy();
        if (retained == null) {
          expected.set("elements", JSON.createArrayNode());
          expected.set("versions", JSON.createObjectNode());
          expected.putNull("snapshot");
        }
        expected.put("stale", true);
        equal(expected, result, "retained bound model");
        return;
      }

      equal(currentSnapshot, result.path("snapshot").asString(), "snapshot digest");
      equal(versions(), result.path("versions"), "bound versions");
      equal(stale, result.path("stale").asBoolean(), "bound stale status");
      equal(true, currentLowered.path("_bound").asBoolean(), "lowering oracle bound the site");
      var metadata = JSON.createArrayNode();
      String previous = "";
      for (JsonNode element : result.path("elements")) {
        String key =
            element.path("path").asString()
                + ":"
                + positionKey(element.path("range").path("start"));
        if (ORDER.compare(previous, key) >= 0) {
          fail("elements are not in source order");
        }
        previous = key;
        range(element.path("range"));
        checkElement(element);
        ObjectNode entry = metadata.addObject();
        for (String field : List.of("path", "name", "kind", "component", "range")) {
          entry.set(field, element.path(field));
        }
      }
      var editor =
          new LspEditorFixtures(
              new LspEditorFixtures.Inputs(repository, effective, contracts.language(), utf32));
      equal(editor.elementMetadata(), metadata, "bound element metadata");
      retained = result.deepCopy();
      retainedLowered = currentLowered.deepCopy();
    }

    private void checkElement(JsonNode element) throws IOException {
      if (checkElementSource(element)) {
        checkLoweredElement(element);
      }
    }

    /// Bounds failures prevent reading the block, while declaration failures still permit checking
    /// its reported lowering against the oracle.
    private boolean checkElementSource(JsonNode element) throws IOException {
      String path = element.path("path").asString();
      Path source = inside(effective, path);
      if (!Files.isRegularFile(source)) {
        fail("element source does not exist");
        return false;
      }
      var reading = contracts.language().read(path, Files.readAllBytes(source));
      String text = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
      JsonNode range = element.path("range");
      int from = offset(text, range.path("start"));
      int to = offset(text, range.path("end"));
      if (from < 0 || to > text.length() || from > to) {
        fail("element range is outside its source");
        return false;
      }
      String block = text.substring(from, to);
      if (!block.startsWith(element.path("kind").asString() + " " + element.path("name").asString())
          || !block.endsWith("}")) {
        fail("element range does not cover its declared block");
      }
      if (reading.source().tree().isEmpty()) {
        fail("bound element does not parse");
      }
      return true;
    }

    private void checkLoweredElement(JsonNode element) {
      JsonNode lowered = currentLowered.path(element.path("name").asString());
      if (lowered.isMissingNode()) {
        fail("bound element is absent from lowering oracle");
        return;
      }
      equal(lowered.path("lowered"), element.path("lowered"), "element lowering status");
      var bounds = new CellBounds();
      for (JsonNode cell : lowered.path("cells")) {
        bounds.includeCell(cell.path("at"));
      }
      if (lowered.path("cells").isEmpty()) {
        equal(false, element.has("box"), "empty lowering has no box");
      } else if (!element.has("box")) {
        fail("lowered cells require a box");
      } else {
        compareBox(bounds, element.path("box"), "lowered cell");
      }
      if (element.has("box")) {
        for (int axis = 0; axis < 3; axis++) {
          if (element.path("box").path("min").get(axis).asLong()
              > element.path("box").path("max").get(axis).asLong()) {
            fail("element has an inverted box");
          }
        }
      }
    }

    private void compareBox(CellBounds bounds, JsonNode box, String label) {
      for (int axis = 0; axis < 3; axis++) {
        equal(bounds.min[axis], box.path("min").get(axis).asLong(), label + " minimum");
        equal(bounds.max[axis], box.path("max").get(axis).asLong(), label + " maximum");
      }
    }

    /// Validates same-snapshot runs, their order, maximality and exact enclosing box.
    private void cells(JsonNode params, JsonNode result) {
      var violations = contracts.cells().schema().validate(result);
      violations.forEach(e -> fail("cells schema: " + e));
      if (!violations.isEmpty()) {
        return;
      }
      if (retained == null) {
        fail("cells succeed without a bound snapshot");
        return;
      }
      equal(retained.path("snapshot"), params.path("snapshot"), "requested snapshot");
      equal(retained.path("snapshot"), result.path("snapshot"), "cell snapshot");
      equal(retained.path("versions"), result.path("versions"), "cell versions");
      equal(stale, result.path("stale").asBoolean(), "cell stale status");
      JsonNode selected = null;
      for (JsonNode element : retained.path("elements")) {
        if (matchesElement(element, params)) {
          selected = element;
        }
      }
      if (selected == null || !selected.path("lowered").asBoolean()) {
        fail("cells succeed for an unknown or unlowered element");
        return;
      }
      JsonNode runs = result.path("runs");
      if (checkRuns(runs, selected)) {
        verifyPlannedCells(selected, runs);
      }
    }

    /// Stop before expansion when a fixture exceeds the per-run limit.
    private boolean checkRuns(JsonNode runs, JsonNode element) {
      JsonNode previous = null;
      var bounds = new CellBounds();
      for (JsonNode run : runs) {
        if (run.path("length").asLong() > 1 << 20) {
          fail("fixture expands more than one million cells in a run");
          return false;
        }
        if (previous != null) {
          switch (RunRelationship.between(previous, run)) {
            case OUT_OF_ORDER -> fail("cell runs overlap or are out of order");
            case MERGEABLE -> fail("cell runs are not maximal");
            case VALID -> {}
          }
        }
        bounds.includeRun(run);
        previous = run;
      }
      if (previous == null) {
        equal(false, element.has("box"), "empty element has no box");
      } else {
        compareBox(bounds, element.path("box"), "cell");
      }
      return true;
    }

    /// Compares expanded runs with the element's independently lowered cells.
    private void verifyPlannedCells(JsonNode element, JsonNode runs) {
      var actual = new TreeMap<String, String>(ORDER);
      for (JsonNode run : runs) {
        for (long x = run.path("x").asLong();
            x < run.path("x").asLong() + run.path("length").asLong();
            x++) {
          actual.put(
              x + ":" + run.path("y").asLong() + ":" + run.path("z").asLong(),
              run.path("role").asString() + ":" + run.path("block").asString(""));
        }
      }
      var expected = new TreeMap<String, String>(ORDER);
      for (JsonNode cell : retainedLowered.path(element.path("name").asString()).path("cells")) {
        JsonNode at = cell.path("at");
        String role = cell.path("role").asString();
        String block = cell.path("block").asString("");
        expected.put(
            at.get(0).asLong() + ":" + at.get(1).asLong() + ":" + at.get(2).asLong(),
            role + ":" + block);
      }
      equal(expected, actual, "cell roles and blocks differ from the lowering oracle");
    }

    /// Computes canonical formatting with the grammar reader rather than a server formatter.
    private void formatting(JsonNode params, JsonNode result) throws IOException {
      String path = path(params.path("textDocument").path("uri").asString());
      if (isKit(path) && libraryOf(path).isPresent()) {
        equal(JSON.createArrayNode(), result, "a locked library's kit has no edit");
        return;
      }
      byte[] bytes =
          isKit(path)
              ? buffers.get(path).text().getBytes(StandardCharsets.UTF_8)
              : Files.readAllBytes(inside(effective == null ? disk : effective, path));
      var parsed = contracts.language().read(path, bytes);
      // A kit has a canonical form whenever it matches the grammar, a design file only without a
      // finding.
      boolean formats =
          isKit(path) ? parsed.source().tree().isPresent() : parsed.findings().isEmpty();
      ArrayNode expected = JSON.createArrayNode();
      if (formats) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        ObjectNode edit = expected.addObject();
        edit.set("range", span(text, 0, text.length()));
        edit.put(
            "newText",
            isKit(path)
                ? TunedCanonical.kit(parsed.source())
                : TunedCanonical.canonical(parsed.source()).text());
      }
      equal(expected, result, "canonical formatting");
    }

    /// Declared fields and choices have sort keys. Other items are ordered by label.
    private void completion(JsonNode result) {
      equal(false, result.path("isIncomplete").asBoolean(true), "completion completeness");
      if (!result.path("items").isArray()) {
        fail("completion items are not an array");
      }
      String previous = "";
      boolean declared = result.path("items").path(0).has("sortText");
      for (JsonNode item : result.path("items")) {
        String key = item.path(declared ? "sortText" : "label").asString();
        if (!item.path("label").isString()
            || !item.path("kind").isIntegralNumber()
            || !item.path("detail").isString()
            || ORDER.compare(previous, key) >= 0
            || (declared ? !declaredCompletion(item) : item.size() != 3)) {
          fail("invalid completion shape or order");
        }
        previous = key;
      }
    }

    private static boolean declaredCompletion(JsonNode item) {
      int kind = item.path("kind").asInt();
      var data = item.path("data");
      return item.path("sortText").isString()
          && data.isObject()
          && (kind == 10 && data.path("required").isBoolean() || kind == 20)
          && (item.has("documentation")
              ? item.size() == 6 && item.path("documentation").isString()
              : item.size() == 5);
    }

    /// Validates ordered location arrays, including the location held by each document symbol.
    private void locations(JsonNode result, String member) {
      if (!result.isArray()) {
        fail("navigation or symbols result is not an array");
        return;
      }
      String previous = "";
      for (JsonNode item : result) {
        JsonNode location = member.isEmpty() ? item : item.path(member);
        String key =
            location.path("uri").asString()
                + ":"
                + positionKey(location.path("range").path("start"));
        if (!location.path("uri").asString().startsWith(URI) || ORDER.compare(previous, key) >= 0) {
          fail("invalid navigation URI or order");
        }
        range(location.path("range"));
        previous = key;
      }
    }

    /// Reduces published diagnostics to the finding each carries, after checking that each holds a
    /// well-formed explanation: the identity is compared with the plan, while the explanation's
    /// prose is the review corpus's to judge.
    private Map<String, JsonNode> identities(Map<String, JsonNode> published) {
      var reduced = new TreeMap<String, JsonNode>(ORDER);
      published.forEach((path, params) -> {
        ObjectNode copy = (ObjectNode) params.deepCopy();
        ArrayNode diagnostics = JSON.createArrayNode();
        for (JsonNode diagnostic : params.path("diagnostics")) {
          explanation(diagnostic);
          ObjectNode identity = (ObjectNode) diagnostic.deepCopy();
          identity.remove(List.of("message", "relatedInformation"));
          ObjectNode data = (ObjectNode) identity.path("data");
          data.remove(
              List.of(
                  "category",
                  "primaryLabel",
                  "compile",
                  "context",
                  "facts",
                  "steps",
                  "details",
                  "fixes",
                  "references",
                  "root"));
          diagnostics.add(identity);
        }
        copy.set("diagnostics", diagnostics);
        reduced.put(path, copy);
      });
      return reduced;
    }

    /// Checks that one diagnostic's explanation members have the shapes the contract gives them.
    private void explanation(JsonNode diagnostic) {
      JsonNode data = diagnostic.path("data");
      explanationHeader(diagnostic.path("message"), data);
      primaryLabel(diagnostic, data);
      for (String list : List.of("facts", "steps", "details", "fixes", "references")) {
        if (!data.path(list).isArray()) {
          fail("diagnostic data has no " + list + " array");
        }
      }
      explanationCells(data);
      explanationEntries(data, diagnostic.path("code").asString().equals("AE1001"));
      catalogBackground(diagnostic.path("code").asString(), data.path("details"));
      JsonNode root = data.path("root");
      if (!root.isNull()
          && !(root.path("code").isString() && root.path("uri").asString().startsWith(URI))) {
        fail("a root is neither null nor a finding with a location");
      }
    }

    /// A captured point has a label, even at EOF. The fallback is the summary without the step.
    private void primaryLabel(JsonNode diagnostic, JsonNode data) {
      if (!data.path("line").isIntegralNumber()
          || !data.path("column").isIntegralNumber()
          || data.path("cause").asString().equals("invalid_encoding")) {
        if (data.has("primaryLabel")) fail("a diagnostic without a source has a primary label");
        return;
      }
      String summary = diagnostic.path("message").asString("");
      JsonNode steps = data.path("steps");
      if (!steps.isEmpty()) {
        String suffix = "\n" + steps.get(0).path("text").asString();
        if (summary.endsWith(suffix)) {
          summary = summary.substring(0, summary.length() - suffix.length());
        }
      }
      String expected =
          diagnostic.path("code").asString().equals("AE2005")
              ? "This name is used more than once."
              : summary;
      if (!data.path("primaryLabel").isString()
          || !expected.equals(data.path("primaryLabel").asString())) {
        fail("a diagnostic has a missing or incorrect primary label");
      }
    }

    /// The last detail is the catalog background. Only its cause terms change spelling, not
    /// identifiers such as design_set or the catalog message used for the identity comparison.
    private void catalogBackground(String code, JsonNode details) {
      String background = catalog.path(code).path("explanation").asString("");
      if (background.isEmpty()) return;
      String expected =
          CAUSE_WORD
              .matcher(background.replace("nested_too_deep", "excessive nesting"))
              .replaceAll(word ->
                  causes.contains(word.group()) ? word.group().replace('_', ' ') : word.group());
      equal(expected, details.path(details.size() - 1).asString(""), "catalog background");
    }

    private void explanationHeader(JsonNode messageNode, JsonNode data) {
      String message = messageNode.asString("");
      JsonNode steps = data.path("steps");
      if (message.isBlank() || !messageNode.isString()) {
        fail("a diagnostic has no explanation message");
      }
      if (!steps.isEmpty() && !message.endsWith("\n" + steps.get(0).path("text").asString())) {
        fail("a diagnostic message does not end with its first step");
      }
      if (!List.of("source", "input", "component", "environment", "engine")
          .contains(data.path("category").asString())) {
        fail("a diagnostic has no valid category");
      }
      if (!data.path("compile").isIntegralNumber()
          || data.path("compile").asInt() < 1
          || data.path("compile").asInt() < lastCompile
          || !data.path("context").isIntegralNumber()
          || data.path("context").asInt() < 0) {
        fail("a diagnostic does not name its compile and context");
      }
      // A malformed diagnostic cannot lower the compile number required of later publications.
      lastCompile = Math.max(lastCompile, data.path("compile").asInt());
    }

    private void explanationCells(JsonNode data) {
      if (!data.path("cells").isArray() || !data.path("cellsOmitted").isIntegralNumber()) {
        fail("diagnostic data has no cells array and count of cells left out");
      }
      for (JsonNode cell : data.path("cells")) {
        if (!cell.isArray()
            || cell.size() != 3
            || !cell.get(0).isIntegralNumber()
            || !cell.get(1).isIntegralNumber()
            || !cell.get(2).isIntegralNumber()) {
          fail("a cell is not an array of three integers");
        }
      }
    }

    private void explanationEntries(JsonNode data, boolean syntax) {
      for (JsonNode fact : data.path("facts")) {
        if (fact.size() != 2 || !fact.path("name").isString() || !fact.path("value").isString()) {
          fail("a fact is not a name and a value");
        }
      }
      for (JsonNode fix : data.path("fixes")) {
        if (!fix.path("title").isString()
            || !fix.path("effect").isString()
            || !fix.path("preferred").isBoolean()) {
          fail("a fix has no title, effect or preference");
        }
        if (fixConfidence && syntax) {
          JsonNode sure = fix.path("sure");
          if (!sure.isString() || !List.of("certain", "likely").contains(sure.asString())) {
            fail("a syntax fix has no valid confidence");
          }
        } else if (fix.has("sure")) {
          fail("unexpected fix confidence");
        }
      }
    }

    /// Projects the planner's exact ordered findings and clears documents no longer diagnosed.
    private Map<String, JsonNode> expectedDiagnostics() throws IOException {
      var next = new TreeMap<String, JsonNode>(ORDER);
      for (JsonNode finding : shownFindings) {
        String path = finding.path("path").asString("site.ae");
        ObjectNode params = (ObjectNode) next.computeIfAbsent(path, this::publication);
        ObjectNode diagnostic = ((ArrayNode) params.path("diagnostics")).addObject();
        diagnostic.put("code", finding.path("code").asString());
        diagnostic.put("source", "ae");
        boolean warning =
            catalog
                .path(finding.path("code").asString())
                .path("severity")
                .asString()
                .equals("warning");
        for (JsonNode downgrade : downgraded) {
          warning |=
              downgrade.path("code").equals(finding.path("code"))
                  && downgrade.path("cause").equals(finding.path("cause"))
                  && downgrade.path("element").equals(finding.path("name"));
        }
        diagnostic.put("severity", warning ? 2 : 1);
        ObjectNode data = diagnostic.putObject("data");
        data.put("cause", finding.path("cause").asString());
        if (finding.path("code").asString().equals("AE2003")) {
          data.set("member", finding.path("name"));
        } else {
          data.putNull("member");
        }
        for (String position : List.of("line", "column")) {
          data.set(position, finding.has(position) ? finding.path(position) : JSON.nullNode());
        }
        data.set("name", finding.has("name") ? finding.path("name") : JSON.nullNode());
        data.put("catalogMessage", finding.path("message").asString());
        data.set("cells", finding.has("cells") ? finding.path("cells") : JSON.createArrayNode());
        data.put("cellsOmitted", finding.path("cells_omitted").asInt(0));
        diagnostic.set("range", diagnosticRange(path, finding));
      }
      for (String old : diagnostics.keySet()) {
        next.computeIfAbsent(old, this::publication);
      }
      diagnostics.clear();
      next.forEach((path, params) -> {
        if (!params.path("diagnostics").isEmpty()) {
          diagnostics.put(path, params);
        }
      });
      return next;
    }

    /// Builds the per-document envelope with a version only for an accepted open buffer.
    private JsonNode publication(String path) {
      ObjectNode params = JSON.createObjectNode().put("uri", URI + path);
      params.putArray("diagnostics");
      Buffer buffer = buffers.get(path);
      if (buffer != null) {
        params.put("version", buffer.version());
      }
      return params;
    }

    /// Extends a finding point through its grammar token while preserving the finding's own place.
    private JsonNode diagnosticRange(String path, JsonNode finding) throws IOException {
      if (!finding.has("line") || !finding.has("column")) {
        return span("", 0, 0);
      }
      // Only a kit that is not on disk has findings and no effective file.
      byte[] bytes =
          isKit(path) && buffers.containsKey(path)
              ? kitBytes(path, buffers.get(path))
              : Files.readAllBytes(inside(effective, path));
      if (!validUtf8(bytes)) {
        return span("", 0, 0);
      }
      String text = new String(bytes, StandardCharsets.UTF_8);
      String[] lines = text.split("\n", -1);
      int line = finding.path("line").asInt() - 1;
      int column = finding.path("column").asInt() - 1;
      int from = 0;
      for (int i = 0; i < line; i++) {
        from += lines[i].length() + 1;
      }
      from +=
          lines[line].offsetByCodePoints(
              0, Math.min(column, lines[line].codePointCount(0, lines[line].length())));
      return span(text, from, tokenEnd(text, from, finding));
    }

    /// Hashes actual effective and disk inputs with the open versions, including absent inputs.
    private String snapshot() throws IOException {
      var records = new TreeMap<String, JsonNode>(ORDER);
      List<String> files;
      try (Stream<Path> paths = Files.walk(effective)) {
        files = paths.filter(Files::isRegularFile).map(p -> relative(effective, p)).toList();
      }
      List<String> libraries = recordLockedInputs(records);
      recordDesignInputs(records, files, libraries);
      for (String path : versions().propertyNames()) {
        input(records, "disk", path, disk);
      }
      input(records, "lock", "ae.lock", disk);
      for (String path : files) {
        recordStoredInput(records, path, libraries);
      }
      // The editor also supplies referenced files that are absent from the directory walk.
      var editor =
          new LspEditorFixtures(
              new LspEditorFixtures.Inputs(repository, effective, contracts.language(), utf32));
      for (String path : editor.dataFiles()) {
        input(records, "data", path, dataRoot(path));
      }
      ObjectNode identity = JSON.createObjectNode();
      identity.set("inputs", JSON.valueToTree(records.values()));
      identity.set("versions", versions());
      return digest(canonical(identity));
    }

    /// The disk lock selects the library roots and names component jars even when they are absent.
    private List<String> recordLockedInputs(Map<String, JsonNode> records) throws IOException {
      List<String> libraries = lockedLibraries();
      for (String jar : lockedJars(disk)) {
        input(records, "jar", jar, disk);
      }
      return libraries;
    }

    /// The directory of each library the disk lock names, relative to the site.
    private List<String> lockedLibraries() throws IOException {
      var libraries = new ArrayList<String>();
      Path lock = disk.resolve("ae.lock");
      if (Files.isRegularFile(lock)) {
        for (var library : JSON.readTree(Files.readAllBytes(lock)).path("libraries").properties()) {
          libraries.add(
              ".ae/libraries/" + library.getValue().asString().substring("sha256:".length()));
        }
      }
      return libraries;
    }

    private void recordDesignInputs(
        Map<String, JsonNode> records, List<String> files, List<String> libraries)
        throws IOException {
      for (String path : Language.files(files, libraries)) {
        if (!LspEditorFixtures.excludedInput(path)) {
          input(records, "design", path, effective);
        }
      }
      if (!files.contains("site.ae")) {
        input(records, "design", "site.ae", effective);
      }
    }

    private void recordStoredInput(
        Map<String, JsonNode> records, String path, List<String> libraries) throws IOException {
      if (!LspEditorFixtures.excludedInput(path)
          && (path.startsWith("data/")
              || libraries.stream().anyMatch(library -> path.startsWith(library + "/data/")))) {
        input(records, "data", path, dataRoot(path));
      } else if (path.startsWith(ContextInput.SNAPSHOT.store + "/") && selectsSnapshot) {
        input(records, "snapshot", path, disk);
      } else if (path.startsWith(ContextInput.REGISTRY.store + "/") && selectsRegistry) {
        input(records, "registry", path, disk);
      }
    }

    /// Where a data file's compiled bytes are: a kit's open text is in the effective site.
    private Path dataRoot(String path) {
      return isKit(path) ? effective : disk;
    }

    private ObjectNode versions() {
      ObjectNode versions = JSON.createObjectNode();
      buffers.forEach((path, buffer) -> versions.put(path, buffer.version()));
      return versions;
    }

    /// Builds a negotiated, half-open range from UTF-16 string offsets.
    private JsonNode span(String text, int from, int to) {
      ObjectNode range = JSON.createObjectNode();
      range.set("start", position(text, from));
      range.set("end", position(text, to));
      return range;
    }

    /// Converts an absolute string offset to the negotiated line and character units.
    private JsonNode position(String text, int offset) {
      int line = 0;
      int start = 0;
      for (int i = 0; i < offset; i++) {
        if (text.charAt(i) == '\n') {
          line++;
          start = i + 1;
        }
      }
      return JSON.createObjectNode()
          .put("line", line)
          .put("character", utf32 ? text.codePointCount(start, offset) : offset - start);
    }

    /// Converts a valid negotiated position back to an absolute source offset.
    private int offset(String text, JsonNode position) {
      int start = 0;
      for (int line = 0; line < position.path("line").asInt(); line++) {
        int next = text.indexOf('\n', start);
        if (next < 0) {
          return text.length() + 1;
        }
        start = next + 1;
      }
      int count = position.path("character").asInt();
      return utf32 ? text.offsetByCodePoints(start, count) : start + count;
    }

    /// Rejects reversed or structurally incomplete ranges.
    private void range(JsonNode range) {
      if (!range.path("start").path("line").isIntegralNumber()
          || !range.path("end").path("line").isIntegralNumber()
          || ORDER.compare(positionKey(range.path("start")), positionKey(range.path("end"))) > 0) {
        fail("invalid half-open range");
      }
    }

    private void equal(Object expected, Object actual, String message) {
      if (!expected.equals(actual)) {
        fail(message + "; expected " + expected + ", got " + actual);
      }
    }

    private void fail(String message) {
      findings.add(new Finding(FIXTURES + "/" + directory.getFileName(), 0, message));
    }
  }

  /// The initialization subset clients can rely on without optional protocol representations.
  static JsonNode capabilities(Encoding encoding) {
    ObjectNode result = JSON.createObjectNode();
    ObjectNode caps = result.putObject("capabilities");
    caps.put("positionEncoding", encoding == Encoding.UTF32 ? "utf-32" : "utf-16");
    caps.putObject("textDocumentSync").put("openClose", true).put("change", 1).put("save", true);
    caps.putObject("completionProvider");
    for (String name :
        List.of(
            "hoverProvider",
            "definitionProvider",
            "referencesProvider",
            "documentSymbolProvider",
            "documentFormattingProvider")) {
      caps.put(name, true);
    }
    caps.put("renameProvider", true);
    caps.putObject("codeActionProvider").putArray("codeActionKinds").add("quickfix");
    caps.putObject("experimental")
        .putObject("ae")
        .put("protocol", 1)
        .put("context", true)
        .put("status", true)
        .put("diagnosticDetails", true)
        .put("fixConfidence", true);
    return result;
  }

  /// Describes rename with its options to a client that states
  /// `textDocument.rename.prepareSupport`, which the protocol requires for that form.
  static void renameProvider(ObjectNode capabilities, JsonNode client) {
    JsonNode stated = client.path("textDocument").path("rename").path("prepareSupport");
    if (stated.isBoolean() && stated.asBoolean()) {
      capabilities.putObject("renameProvider").put("prepareProvider", true);
    }
  }

  private static JsonNode error(int code, String message) {
    return JSON.createObjectNode().put("code", code).put("message", message);
  }

  private static String positionKey(JsonNode position) {
    return String.format(
        java.util.Locale.ROOT,
        "%010d:%010d",
        position.path("line").asInt(),
        position.path("character").asInt());
  }

  private static String path(String uri) {
    return uri.startsWith(URI) ? uri.substring(URI.length()) : "unsupported-uri";
  }

  static boolean isKit(String path) {
    return path.endsWith(".aekit");
  }

  /// The bytes a compile reads for an open kit that has a file: its text, unless the file is not
  /// UTF-8.
  static byte[] openKitBytes(byte[] file, String text) {
    return validUtf8(file) ? text.getBytes(StandardCharsets.UTF_8) : file;
  }

  private static String relative(Path root, Path file) {
    return root.relativize(file).toString().replace('\\', '/');
  }

  /// Resolves only relative fixture paths confined to their temporary site.
  private static Path inside(Path root, String path) throws IOException {
    Path target = root.resolve(path).normalize();
    if (!target.startsWith(root) || Path.of(path).isAbsolute()) {
      throw new IOException("fixture path escapes its site: " + path);
    }
    return target;
  }

  /// Adds an input's digest or an explicit absence marker in deterministic kind/path order.
  private static void input(Map<String, JsonNode> records, String kind, String path, Path root)
      throws IOException {
    ObjectNode record = JSON.createObjectNode().put("kind", kind).put("path", path);
    Path file = inside(root, path);
    var bytes = FixtureInputBytes.read(file, path);
    if (bytes.isPresent()) {
      record.put("digest", digest(bytes.orElseThrow()));
    } else {
      record.putNull("digest");
    }
    records.put(kind + ":" + path, record);
  }

  /// Serializes a fingerprint input with the independent canonical JSON writer.
  private static byte[] canonical(JsonNode node) throws IOException {
    try {
      return ReferenceJson.write(ReferenceJson.parse(JSON.writeValueAsBytes(node)));
    } catch (ReferenceJson.Refused refused) {
      throw new IOException("fixture identity is not a JSON value", refused);
    }
  }

  private static String digest(byte[] bytes) {
    return ReferenceJson.fingerprint(bytes).substring("sha256:".length());
  }

  /// Tests raw disk bytes before deciding whether a decoded overlay may replace them.
  private static boolean validUtf8(byte[] bytes) {
    try {
      StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes));
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  /// Whether a base contributes stored inputs only or a case contributes its complete site.
  private enum CopyMode {
    STORES,
    ALL
  }

  /// Copies fixture inputs into temporary storage, decoding explicit raw-byte source files.
  private static void copy(Path from, Path to, CopyMode mode) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path source : paths.filter(Files::isRegularFile).toList()) {
        String path = relative(from, source);
        if (mode == CopyMode.STORES
            && !(path.equals("ae.lock")
                || path.startsWith(".ae/components/")
                || path.startsWith(".ae/snapshots/")
                || path.startsWith(".ae/registry/"))) {
          continue;
        }
        boolean hex = path.endsWith(".hex");
        Path target = inside(to, hex ? path.substring(0, path.length() - 4) : path);
        Files.createDirectories(target.getParent());
        if (hex) {
          Files.write(
              target,
              HexFormat.of()
                  .parseHex(
                      Files.readString(source, StandardCharsets.UTF_8).replaceAll("\\s", "")));
        } else {
          Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }

  private static List<Path> children(Path path) throws IOException {
    try (Stream<Path> files = Files.list(path)) {
      return files.sorted(Comparator.comparing(p -> p.getFileName().toString(), ORDER)).toList();
    }
  }

  /// Removes only the temporary tree allocated for this fixture session.
  private static void remove(Path path) throws IOException {
    if (!Files.exists(path)) {
      return;
    }
    try (Stream<Path> files = Files.walk(path)) {
      for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(file);
      }
    }
  }
}
