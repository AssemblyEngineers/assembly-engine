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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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
  private static final Pattern CITATION = Pattern.compile("R-LSP-[1-9][0-9]*");
  private static final Comparator<String> ORDER = ReferenceJson::compareCodePoints;

  /// The external planning boundary, independent of the server whose examples are checked.
  interface Planner {
    JsonNode plan(Path site) throws IOException;
  }

  /// An accepted full-text overlay and its client version.
  private record Buffer(String text, int version) {}

  /// The schema validators and grammar shared by every case.
  private record Contracts(ContractSchemas.Loaded elements, ContractSchemas.Loaded cells, ContractSchemas.Loaded status,
      ContractSchemas.Loaded context, Language language, Set<String> ids) {
    Contracts {
      ids = Set.copyOf(ids);
    }
  }

  /// Loads every schema a transcript's results are checked against, or reports why one cannot be.
  private static java.util.Optional<Contracts> contracts(Path repository, List<Finding> findings) throws IOException {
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
    return java.util.Optional.of(new Contracts(elements.loaded().orElseThrow(), cells.loaded().orElseThrow(),
        status.loaded().orElseThrow(), context.loaded().orElseThrow(), language(repository), requirementIds(repository)));
  }

  static Language language(Path repository) throws IOException {
    return new Language(Ebnf.read(Files.readString(repository.resolve(GRAMMAR), StandardCharsets.UTF_8)));
  }

  /// Reads the independent coverage inventory so a missing fixture cannot erase a requirement.
  static Set<String> requirementIds(Path repository) throws IOException {
    List<String> lines = Files.readAllLines(repository.resolve(REQUIREMENTS), StandardCharsets.UTF_8);
    if (lines.isEmpty()) {
      throw new IOException(REQUIREMENTS + " must declare at least one requirement ID");
    }
    var ids = new TreeSet<String>(ORDER);
    for (int i = 0; i < lines.size(); i++) {
      String id = lines.get(i);
      if (!CITATION.matcher(id).matches() || !ids.add(id)) {
        throw new IOException(REQUIREMENTS + ":" + (i + 1) + ": expected a unique LSP requirement ID");
      }
    }
    return Set.copyOf(ids);
  }

  /// The negotiated unit of an LSP position's character member.
  enum Encoding { UTF32, UTF16 }

  private LspFixtures() {}

  /// Checks one transcript against the real contracts while a test supplies its planner boundary.
  static List<Finding> checkCase(Path repository, Path directory, Planner planner) throws IOException {
    var findings = new ArrayList<Finding>();
    var contracts = contracts(repository, findings);
    if (contracts.isPresent()) {
      new Session(repository, directory, contracts.orElseThrow(), planner, findings).check(new TreeSet<>(ORDER));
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
    findings.addAll(LspLifetimeFixtures.check(FixtureRoots.resolve(repository, "engine/conformance/fixtures/lsp-lifetime"), ids, cited));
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
    private final Set<String> resync = new TreeSet<>(ORDER);
    private JsonNode retained;
    private JsonNode currentFindings = JSON.createArrayNode();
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
    private String hoverKind = "plaintext";
    private int lastCompile;
    private int parseErrors;
    private int resyncNotifications;
    private Path disk;
    private Path effective;

    /// Creates one read-only transcript session and its independent planner boundary.
    Session(Path repository, Path directory, Contracts contracts, Planner planner, List<Finding> findings) {
      this.repository = repository;
      this.directory = directory;
      this.contracts = contracts;
      this.planner = planner;
      this.findings = findings;
    }

    /// Reads a case's messages and consumes all lines through explicit compile barriers.
    void check(Set<String> cited) throws IOException {
      for (String file : List.of("case.txt", "scenario.json", "client.jsonl", "server.jsonl", "site")) {
        if (!Files.exists(directory.resolve(file))) {
          fail("missing " + file);
          return;
        }
      }
      var matcher = CITATION.matcher(Files.readString(directory.resolve("case.txt"), StandardCharsets.UTF_8));
      while (matcher.find()) {
        String id = matcher.group();
        if (!contracts.ids().contains(id)) {
          fail("unknown requirement " + id);
        }
        cited.add(id);
      }
      if (!CITATION.matcher(Files.readString(directory.resolve("case.txt"), StandardCharsets.UTF_8)).find()) {
        fail("case cites no requirement");
      }

      JsonNode scenario = JSON.readTree(Files.readAllBytes(directory.resolve("scenario.json")));
      if (!scenario.path("base").isArray() || !scenario.path("turns").isArray() || scenario.path("turns").isEmpty()) {
        fail("scenario requires base and nonempty turns arrays");
        return;
      }
      selectsSnapshot = scenario.path("inputs").path("snapshot").asBoolean(true);
      selectsRegistry = scenario.path("inputs").path("registry").asBoolean(true);
      List<String> client = Files.readAllLines(directory.resolve("client.jsonl"), StandardCharsets.UTF_8);
      List<String> server = Files.readAllLines(directory.resolve("server.jsonl"), StandardCharsets.UTF_8);
      Path work = Files.createTempDirectory("ae-lsp-fixture-");
      disk = work.resolve("disk");
      Files.createDirectories(disk);
      try {
        for (JsonNode base : scenario.path("base")) {
          copy(FixtureRoots.resolve(repository, "engine/conformance/fixtures").resolve(base.asString()), disk, CopyMode.STORES);
        }
        copy(directory.resolve("site"), disk, CopyMode.ALL);
        int ci = 0;
        int si = 0;
        for (JsonNode turn : scenario.path("turns")) {
          if (!turn.path("client").isIntegralNumber() || !turn.path("server").isIntegralNumber() || turn.path("client").asLong() < 0 || turn.path("server").asLong() < 0) {
            fail("turn message counts must be nonnegative integers");
            return;
          }
          changeDisk(turn.path("disk"));
          int clientEnd = ci + turn.path("client").asInt();
          int serverEnd = si + turn.path("server").asInt();
          if (clientEnd > client.size() || serverEnd > server.size()) {
            fail("turn consumes past the transcript");
            return;
          }
          for (; ci < clientEnd; ci++) {
            receive(client.get(ci));
          }
          if (turn.path("compile").asBoolean()) {
            compile(work);
          }
          var published = new TreeMap<String, JsonNode>(ORDER);
          for (; si < serverEnd; si++) {
            send(server.get(si), published);
          }
          if (turn.path("compile").asBoolean() && resync.isEmpty()) {
            equal(expectedDiagnostics(), identities(published), "diagnostics differ from same-byte ae plan findings");
          }
        }
        if (ci != client.size() || si != server.size()) {
          fail("turns leave unconsumed transcript lines");
        }
        if (!requests.isEmpty()) {
          fail("requests have no response: " + requests.keySet());
        }
        equal(parseErrors, resyncNotifications, "parse errors each require one resync notification");
      } finally {
        remove(work);
      }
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

    /// Accepts valid full-text notifications and records request identities before checking replies.
    private void receive(String line) throws IOException {
      try {
        ReferenceJson.Json value = ReferenceJson.parse(line.getBytes(StandardCharsets.UTF_8));
        if (!Arrays.equals(ReferenceJson.write(value), line.getBytes(StandardCharsets.UTF_8))) {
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
            utf32 = params.path("capabilities").path("general").path("positionEncodings").toString().contains("utf-32");
            statusOptIn = params.path("capabilities").path("experimental").path("ae").path("status").asBoolean(false);
            hoverKind = "plaintext";
            for (JsonNode format : params.path("capabilities").path("textDocument").path("hover").path("contentFormat")) {
              if (format.asString().equals("markdown") || format.asString().equals("plaintext")) {
                hoverKind = format.asString();
                break;
              }
            }
            JsonNode context = params.path("initializationOptions").path("ae").path("context");
            selectsSnapshot = select(context, "snapshot", selectsSnapshot);
            selectsRegistry = select(context, "registry", selectsRegistry);
            initializeAccepted = true;
          }
        }
        case "initialized" -> initialized = true;
        case "ae/setContext" -> {
          // The server applies an accepted change before it answers, so a compile barrier after the
          // request already uses the new selection.
          if (initializeAccepted && !shutdown && contextError(params) == null) {
            selectsSnapshot = select(params, "snapshot", selectsSnapshot);
            selectsRegistry = select(params, "registry", selectsRegistry);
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
        case "textDocument/didOpen" -> {
          JsonNode doc = params.path("textDocument");
          buffers.put(path(doc.path("uri").asString()), new Buffer(doc.path("text").asString(), doc.path("version").asInt()));
          stale = true;
        }
        case "textDocument/didChange" -> change(params);
        case "textDocument/didClose" -> {
          String path = path(params.path("textDocument").path("uri").asString());
          buffers.remove(path);
          resync.remove(path);
          stale = true;
        }
        case "textDocument/didSave", "workspace/didChangeWatchedFiles" -> stale = true;
        default -> { }
      }
    }

    /// Whether a context member leaves an input selected: absent keeps it, null clears it, and a
    /// selector selects it, since every case's stored directories hold one file each.
    private static boolean select(JsonNode context, String input, boolean current) {
      if (!context.has(input)) {
        return current;
      }
      return !context.path(input).isNull();
    }

    /// Rejects ranged and non-increasing changes without changing the accepted version map.
    private void change(JsonNode params) {
      String path = path(params.path("textDocument").path("uri").asString());
      Buffer before = buffers.get(path);
      JsonNode changes = params.path("contentChanges");
      int version = params.path("textDocument").path("version").asInt();
      if (before == null || version <= before.version() || changes.size() != 1 || changes.get(0).has("range") || !changes.get(0).path("text").isString()) {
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
      effective = work.resolve("effective");
      remove(effective);
      copy(disk, effective, CopyMode.ALL);
      for (var entry : buffers.entrySet()) {
        Path target = inside(effective, entry.getKey());
        if (!Files.exists(target) || validUtf8(Files.readAllBytes(target))) {
          Files.createDirectories(target.getParent());
          Files.writeString(target, entry.getValue().text(), StandardCharsets.UTF_8);
        }
      }
      currentSnapshot = snapshot();
      JsonNode planned = planner.plan(effective);
      currentFindings = planned.path("findings");
      currentLowered = planned.path("lowered");
      downgraded = planned.path("downgraded");
      if (!selectsSnapshot || !selectsRegistry) {
        // Without both stored files only the checks that need neither run: the plan's findings of
        // reading, binding and form, and the unknown reads lowering would raise before any
        // lowerer, and nothing is lowered.
        ArrayNode sourceOnly = JSON.createArrayNode();
        for (JsonNode finding : currentFindings) {
          String code = finding.path("code").asString();
          boolean source = code.startsWith("AE1") || code.startsWith("AE2")
              || List.of("AE3001", "AE3002", "AE3480").contains(code)
              || code.equals("AE3003") && finding.path("cause").asString().equals("unknown_read");
          if (source) {
            sourceOnly.add(finding);
          }
        }
        currentFindings = sourceOnly;
        currentLowered = JSON.createObjectNode();
        downgraded = JSON.createArrayNode();
      }
      stale = !currentFindings.isEmpty();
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
        if (!published.isEmpty() && ORDER.compare(published.keySet().stream().reduce((_, last) -> last).orElseThrow(), path) >= 0) {
          fail("diagnostic publications are not in path order");
        }
        if (published.put(path, params) != null) {
          fail("duplicate diagnostic publication in a compile");
        }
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
      if (expectedError == null && (method.startsWith("ae/") || method.startsWith("textDocument/"))) {
        expectedError = modelError(request);
      }
      if (expectedError != null) {
        equal(expectedError, response.path("error"), "request error");
        return;
      }
      if (response.has("error")) {
        fail("request unexpectedly returned an error");
        return;
      }

      switch (method) {
        case "initialize" -> equal(capabilities(utf32 ? Encoding.UTF32 : Encoding.UTF16), result, "initialize capabilities");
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
        case "textDocument/codeAction" -> codeActions(result);
        case "ae/context" -> context(result);
        case "ae/setContext" -> {
          context(result);
          equal(selectsSnapshot, !result.path("snapshot").isNull(), "context snapshot selection");
          equal(selectsRegistry, !result.path("registry").isNull(), "context registry selection");
        }
        case "ae/status" -> status(result);
        default -> fail("unrecognized request received a successful response: " + method);
      }
      if (List.of("textDocument/completion", "textDocument/hover", "textDocument/definition", "textDocument/references", "textDocument/documentSymbol").contains(method)) {
        var editor = new LspEditorFixtures(new LspEditorFixtures.Inputs(repository, effective == null ? disk : effective, contracts.language(), utf32));
        JsonNode expected = method.equals("textDocument/hover") ? diagnosticHover(request.path("params")) : null;
        if (expected == null) {
          expected = editor.answer(request);
        }
        if (method.equals("textDocument/hover")) {
          equal(hover(expected), hover(result), "hover differs from grammar, registrations and findings");
        } else {
          equal(expected, result, "editor result differs from grammar and registrations");
        }
      }
    }

    /// What a hover is about, compared without its prose: its range, and the name its title
    /// begins with followed by the type or owner the reference gives, or the finding's code and
    /// cause. The prose itself is the review corpus's to judge.
    private JsonNode hover(JsonNode hover) {
      if (hover.isNull()) {
        return hover;
      }
      String value = hover.path("contents").path("value").asString();
      String title = hoverKind.equals("markdown") && hover.path("contents").path("kind").asString().equals("markdown")
          ? value.lines().skip(1).findFirst().orElse("")
          : value.lines().findFirst().orElse("");
      ObjectNode identity = JSON.createObjectNode();
      identity.set("range", hover.path("range"));
      int owner = title.lastIndexOf("  (");
      identity.put("head", title.split("[ :]", 2)[0]);
      identity.put("type", title.contains(": ") && !title.contains(" <name> ") ? title.substring(title.indexOf(": ") + 2).split(" ", 2)[0] : "");
      identity.put("owner", owner >= 0 ? title.substring(owner + 3, title.length() - 1) : title.matches("[a-z][a-z0-9_]* \\([^)]*\\)") ? title.substring(title.indexOf('(') + 1, title.length() - 1) : "");
      identity.put("cause", title.matches("AE[0-9]{4} [a-z_]+") ? title.substring(7) : "");
      return identity;
    }

    /// Checks code actions: quick fixes that each carry one diagnostic and an edit by URI.
    private void codeActions(JsonNode result) {
      if (!result.isArray()) {
        fail("code actions are not an array");
        return;
      }
      for (JsonNode action : result) {
        if (!action.path("title").isString() || !action.path("kind").asString().equals("quickfix")
            || action.path("diagnostics").size() != 1 || !action.path("edit").path("changes").isObject()
            || !action.path("data").path("effect").isString()) {
          fail("a code action is not a described quick fix with one diagnostic and an edit");
        }
        for (var change : action.path("edit").path("changes").properties()) {
          if (!change.getKey().startsWith(URI)) {
            fail("a code action edits outside the site");
          }
          for (JsonNode edit : change.getValue()) {
            range(edit.path("range"));
          }
        }
      }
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
      for (JsonNode finding : currentFindings) {
        if (!finding.path("path").asString("site.ae").equals(path)) {
          continue;
        }
        JsonNode range = diagnosticRange(path, finding);
        if (ORDER.compare(cursor, positionKey(range.path("start"))) >= 0 && ORDER.compare(cursor, positionKey(range.path("end"))) < 0) {
          String title = finding.path("code").asString() + " " + finding.path("cause").asString();
          ObjectNode hover = JSON.createObjectNode();
          hover.putObject("contents").put("kind", hoverKind).put("value", hoverKind.equals("markdown") ? "```ae\n" + title : title);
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
        if (initializeAccepted) {
          return error(-32600, "Invalid Request");
        }
        JsonNode params = request.path("params");
        JsonNode folders = params.path("workspaceFolders");
        String root = folders.isArray() && folders.size() == 1 ? folders.get(0).path("uri").asString() : params.path("rootUri").asString();
        if (folders.isArray() && folders.size() != 1 || !root.equals("file:///site")) {
          return error(-32602, "Invalid params");
        }
        JsonNode context = params.path("initializationOptions").path("ae").path("context");
        for (String input : List.of("snapshot", "registry")) {
          JsonNode value = context.path(input);
          String digits = value.asString("").startsWith("sha256:") ? value.asString().substring(7) : value.asString("");
          if (context.has(input) && !value.isNull() && !(value.isString() && digits.matches("[0-9a-f]{1,64}"))) {
            return error(-32602, "Invalid params");
          }
        }
        return null;
      }
      if (!initializeAccepted) {
        return error(-32002, "Server not initialized");
      }
      if (!List.of("shutdown", "ae/elements", "ae/elementCells", "ae/context", "ae/setContext", "ae/status", "textDocument/completion", "textDocument/hover", "textDocument/definition", "textDocument/references", "textDocument/documentSymbol", "textDocument/formatting", "textDocument/codeAction").contains(method)) {
        return error(-32601, "Method not found");
      }
      return null;
    }

    /// The error `ae/setContext` gives, worked out from the stored files on disk: invalid params for
    /// a malformed request, a rejection naming each selector that matches no file or several, and
    /// none for a request it accepts.
    private JsonNode contextError(JsonNode params) throws IOException {
      if (!params.isObject() || !(params.has("snapshot") || params.has("registry"))) {
        return error(-32602, "Invalid params");
      }
      ArrayNode problems = JSON.createArrayNode();
      for (String input : List.of("snapshot", "registry")) {
        JsonNode value = params.path(input);
        if (!params.has(input) || value.isNull()) {
          continue;
        }
        String text = value.asString();
        String digits = text.startsWith("sha256:") ? text.substring(7) : text;
        if (!value.isString() || !digits.matches("[0-9a-f]{1,64}")) {
          return error(-32602, "Invalid params");
        }
        Path directory = disk.resolve(input.equals("snapshot") ? ".ae/snapshots" : ".ae/registry");
        var candidates = new TreeSet<String>(ORDER);
        if (Files.isDirectory(directory)) {
          try (Stream<Path> files = Files.list(directory)) {
            files.map(file -> file.getFileName().toString())
                .filter(name -> name.startsWith(digits) && name.endsWith(".json"))
                .forEach(name -> candidates.add(name.substring(0, name.length() - 5)));
          }
        }
        if (candidates.size() != 1) {
          ObjectNode problem = problems.addObject();
          problem.put("input", input).put("selector", digits).put("cause", candidates.isEmpty() ? "unknown" : "ambiguous");
          ArrayNode list = problem.putArray("candidates");
          candidates.forEach(list::add);
        }
      }
      if (problems.isEmpty()) {
        return null;
      }
      ObjectNode rejected = JSON.createObjectNode().put("code", -32803).put("message", "Context rejected");
      rejected.putObject("data").set("problems", problems);
      return rejected;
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
        JsonNode params = request.path("params");
        String uri = params.path("textDocument").path("uri").asString();
        if (!uri.startsWith(URI) || !Files.isRegularFile(inside(effective == null ? disk : effective, path(uri)))) {
          return error(-32602, "Invalid params");
        }
        if (!List.of("textDocument/documentSymbol", "textDocument/formatting", "textDocument/codeAction").contains(method)) {
          JsonNode position = params.path("position");
          if (!position.path("line").isIntegralNumber() || !position.path("character").isIntegralNumber() || position.path("line").asLong() < 0 || position.path("character").asLong() < 0) {
            return error(-32602, "Invalid params");
          }
          String text = Files.readString(inside(effective == null ? disk : effective, path(uri)), StandardCharsets.UTF_8);
          long line = position.path("line").asLong();
          int start = 0;
          for (long i = 0; i < line; i++) {
            int next = text.indexOf('\n', start);
            if (next < 0) {
              return error(-32602, "Invalid params");
            }
            start = next + 1;
          }
          int newline = text.indexOf('\n', start);
          int end = newline < 0 ? text.length() : newline;
          long character = position.path("character").asLong();
          if (!utf32 && character < end - start) {
            int offset = start + (int) character;
            if (offset > start && Character.isHighSurrogate(text.charAt(offset - 1)) && Character.isLowSurrogate(text.charAt(offset))) {
              return error(-32602, "Invalid params");
            }
          }
        }
      }
      if (!method.equals("ae/elementCells")) {
        return null;
      }
      JsonNode params = request.path("params");
      if (retained == null || !retained.path("snapshot").equals(params.path("snapshot"))) {
        return error(-32801, "Content modified");
      }
      for (JsonNode element : retained.path("elements")) {
        if (element.path("path").equals(params.path("path")) && element.path("range").path("start").equals(params.path("start"))) {
          return element.path("lowered").asBoolean() ? null : error(-32602, "Element was not lowered");
        }
      }
      return error(-32602, "Unknown element");
    }

    /// Verifies bound-snapshot identity and preserves previous model bytes on syntax or bind failure.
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
        ObjectNode expected = retained == null ? JSON.createObjectNode() : (ObjectNode) retained.deepCopy();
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
        String key = element.path("path").asString() + ":" + positionKey(element.path("range").path("start"));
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
      var editor = new LspEditorFixtures(new LspEditorFixtures.Inputs(repository, effective, contracts.language(), utf32));
      equal(editor.elementMetadata(), metadata, "bound element metadata");
      retained = result.deepCopy();
      retainedLowered = currentLowered.deepCopy();
    }

    /// Ties an element's name, kind and complete block range to the grammar's parsed source tree.
    private void checkElement(JsonNode element) throws IOException {
      String path = element.path("path").asString();
      Path source = inside(effective, path);
      if (!Files.isRegularFile(source)) {
        fail("element source does not exist");
        return;
      }
      var reading = contracts.language().read(path, Files.readAllBytes(source));
      String text = new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
      JsonNode range = element.path("range");
      int from = offset(text, range.path("start"));
      int to = offset(text, range.path("end"));
      if (from < 0 || to > text.length() || from > to) {
        fail("element range is outside its source");
        return;
      }
      String block = text.substring(from, to);
      if (!block.startsWith(element.path("kind").asString() + " " + element.path("name").asString()) || !block.endsWith("}")) {
        fail("element range does not cover its declared block");
      }
      if (reading.source().tree().isEmpty()) {
        fail("bound element does not parse");
      }
      JsonNode lowered = currentLowered.path(element.path("name").asString());
      if (lowered.isMissingNode()) {
        fail("bound element is absent from lowering oracle");
        return;
      }
      equal(lowered.path("lowered"), element.path("lowered"), "element lowering status");
      long[] min = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
      long[] max = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
      for (JsonNode cell : lowered.path("cells")) {
        for (int axis = 0; axis < 3; axis++) {
          long at = cell.path("at").get(axis).asLong();
          min[axis] = Math.min(min[axis], at);
          max[axis] = Math.max(max[axis], at);
        }
      }
      if (lowered.path("cells").isEmpty()) {
        equal(false, element.has("box"), "empty lowering has no box");
      } else if (!element.has("box")) {
        fail("lowered cells require a box");
      } else {
        for (int axis = 0; axis < 3; axis++) {
          equal(min[axis], element.path("box").path("min").get(axis).asLong(), "lowered cell minimum");
          equal(max[axis], element.path("box").path("max").get(axis).asLong(), "lowered cell maximum");
        }
      }
      if (element.has("box")) {
        for (int axis = 0; axis < 3; axis++) {
          if (element.path("box").path("min").get(axis).asLong() > element.path("box").path("max").get(axis).asLong()) {
            fail("element has an inverted box");
          }
        }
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
        if (element.path("path").equals(params.path("path")) && element.path("range").path("start").equals(params.path("start"))) {
          selected = element;
        }
      }
      if (selected == null || !selected.path("lowered").asBoolean()) {
        fail("cells succeed for an unknown or unlowered element");
        return;
      }
      JsonNode previous = null;
      long[] min = {Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE};
      long[] max = {Long.MIN_VALUE, Long.MIN_VALUE, Long.MIN_VALUE};
      for (JsonNode run : result.path("runs")) {
        if (run.path("length").asLong() > 1 << 20) {
          fail("fixture expands more than one million cells in a run");
          return;
        }
        if (previous != null) {
          int row = compareRow(previous, run);
          long end = previous.path("x").asLong() + previous.path("length").asLong();
          if (row > 0 || row == 0 && end > run.path("x").asLong()) {
            fail("cell runs overlap or are out of order");
          }
          if (row == 0 && end == run.path("x").asLong() && previous.path("role").equals(run.path("role")) && previous.path("block").equals(run.path("block"))) {
            fail("cell runs are not maximal");
          }
        }
        long[] at = {run.path("x").asLong(), run.path("y").asLong(), run.path("z").asLong()};
        for (int axis = 0; axis < 3; axis++) {
          min[axis] = Math.min(min[axis], at[axis]);
          max[axis] = Math.max(max[axis], at[axis] + (axis == 0 ? run.path("length").asLong() - 1 : 0));
        }
        previous = run;
      }
      if (previous == null) {
        equal(false, selected.has("box"), "empty element has no box");
      } else {
        for (int axis = 0; axis < 3; axis++) {
          equal(min[axis], selected.path("box").path("min").get(axis).asLong(), "cell minimum");
          equal(max[axis], selected.path("box").path("max").get(axis).asLong(), "cell maximum");
        }
      }
      verifyPlannedCells(selected, result.path("runs"));
    }

    /// Compares expanded runs with the element's independently lowered cells.
    private void verifyPlannedCells(JsonNode element, JsonNode runs) {
      var actual = new TreeMap<String, String>(ORDER);
      for (JsonNode run : runs) {
        for (long x = run.path("x").asLong(); x < run.path("x").asLong() + run.path("length").asLong(); x++) {
          actual.put(x + ":" + run.path("y").asLong() + ":" + run.path("z").asLong(), run.path("role").asString() + ":" + run.path("block").asString(""));
        }
      }
      var expected = new TreeMap<String, String>(ORDER);
      for (JsonNode cell : retainedLowered.path(element.path("name").asString()).path("cells")) {
        JsonNode at = cell.path("at");
        String role = cell.path("role").asString();
        String block = cell.path("block").asString("");
        expected.put(at.get(0).asLong() + ":" + at.get(1).asLong() + ":" + at.get(2).asLong(), role + ":" + block);
      }
      equal(expected, actual, "cell roles and blocks differ from the lowering oracle");
    }

    /// Computes canonical formatting with the grammar reader rather than a server formatter.
    private void formatting(JsonNode params, JsonNode result) throws IOException {
      String path = path(params.path("textDocument").path("uri").asString());
      byte[] bytes = Files.readAllBytes(inside(effective == null ? disk : effective, path));
      var parsed = contracts.language().read(path, bytes);
      ArrayNode expected = JSON.createArrayNode();
      if (parsed.findings().isEmpty()) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        ObjectNode edit = expected.addObject();
        edit.set("range", span(text, 0, text.length()));
        edit.put("newText", TunedCanonical.canonical(parsed.source()).text());
      }
      equal(expected, result, "canonical formatting");
    }

    /// Requires the intentionally small completion wire shape and deterministic item order.
    private void completion(JsonNode result) {
      equal(false, result.path("isIncomplete").asBoolean(true), "completion completeness");
      if (!result.path("items").isArray()) {
        fail("completion items are not an array");
      }
      String previous = "";
      for (JsonNode item : result.path("items")) {
        String label = item.path("label").asString();
        if (item.size() != 3 || !item.path("kind").isIntegralNumber() || !item.path("detail").isString() || ORDER.compare(previous, label) >= 0) {
          fail("invalid completion shape or order");
        }
        previous = label;
      }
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
        String key = location.path("uri").asString() + ":" + positionKey(location.path("range").path("start"));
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
          data.remove(List.of("category", "compile", "context", "facts", "steps", "details", "fixes", "references", "root"));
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
      String message = diagnostic.path("message").asString("");
      JsonNode steps = data.path("steps");
      if (message.isBlank() || !diagnostic.path("message").isString()) {
        fail("a diagnostic has no explanation message");
      }
      if (!steps.isEmpty() && !message.endsWith("\n" + steps.get(0).path("text").asString())) {
        fail("a diagnostic message does not end with its first step");
      }
      if (!List.of("source", "input", "component", "environment", "engine").contains(data.path("category").asString())) {
        fail("a diagnostic has no valid category");
      }
      if (!data.path("compile").isIntegralNumber() || data.path("compile").asInt() < 1 || data.path("compile").asInt() < lastCompile
          || !data.path("context").isIntegralNumber() || data.path("context").asInt() < 0) {
        fail("a diagnostic does not name its compile and context");
      }
      lastCompile = Math.max(lastCompile, data.path("compile").asInt());
      for (String list : List.of("facts", "steps", "details", "fixes", "references")) {
        if (!data.path(list).isArray()) {
          fail("diagnostic data has no " + list + " array");
        }
      }
      if (!data.path("cells").isArray() || !data.path("cellsOmitted").isIntegralNumber()) {
        fail("diagnostic data has no cells array and count of cells left out");
      }
      for (JsonNode cell : data.path("cells")) {
        if (!cell.isArray() || cell.size() != 3 || !cell.get(0).isIntegralNumber()
            || !cell.get(1).isIntegralNumber() || !cell.get(2).isIntegralNumber()) {
          fail("a cell is not an array of three integers");
        }
      }
      for (JsonNode fact : data.path("facts")) {
        if (fact.size() != 2 || !fact.path("name").isString() || !fact.path("value").isString()) {
          fail("a fact is not a name and a value");
        }
      }
      for (JsonNode fix : data.path("fixes")) {
        if (!fix.path("title").isString() || !fix.path("effect").isString() || !fix.path("preferred").isBoolean()) {
          fail("a fix has no title, effect or preference");
        }
      }
      JsonNode root = data.path("root");
      if (!root.isNull() && !(root.path("code").isString() && root.path("uri").asString().startsWith(URI))) {
        fail("a root is neither null nor a finding with a location");
      }
    }

    /// Projects the planner's exact ordered findings and clears documents no longer diagnosed.
    private Map<String, JsonNode> expectedDiagnostics() throws IOException {
      var next = new TreeMap<String, JsonNode>(ORDER);
      JsonNode catalog = JSON.readTree(Files.readAllBytes(repository.resolve("contracts/findings.json")));
      for (JsonNode finding : currentFindings) {
        String path = finding.path("path").asString("site.ae");
        ObjectNode params = (ObjectNode) next.computeIfAbsent(path, this::publication);
        ObjectNode diagnostic = ((ArrayNode) params.path("diagnostics")).addObject();
        diagnostic.put("code", finding.path("code").asString());
        diagnostic.put("source", "ae");
        boolean warning = catalog.path(finding.path("code").asString()).path("severity").asString().equals("warning");
        for (JsonNode downgrade : downgraded) {
          warning |= downgrade.path("code").equals(finding.path("code")) && downgrade.path("cause").equals(finding.path("cause")) && downgrade.path("element").equals(finding.path("name"));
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
      byte[] bytes = Files.readAllBytes(inside(effective, path));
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
      from += lines[line].offsetByCodePoints(0, Math.min(column, lines[line].codePointCount(0, lines[line].length())));
      var tokens = Pattern.compile("#[^\\r\\n]*|\"(?:\\\\.|[^\"\\\\])*\"|[a-zA-Z_][a-zA-Z_0-9]*|-?[0-9]+|[^\\s]").matcher(text);
      int end = from;
      while (tokens.find()) {
        if (tokens.start() <= from && from < tokens.end()) {
          end = tokens.end();
          break;
        }
      }
      return span(text, from, end);
    }

    /// Hashes actual effective and disk inputs with the open versions, including absent inputs.
    private String snapshot() throws IOException {
      var records = new TreeMap<String, JsonNode>(ORDER);
      List<String> files;
      try (Stream<Path> paths = Files.walk(effective)) {
        files = paths.filter(Files::isRegularFile).map(p -> relative(effective, p)).toList();
      }
      var libraries = new ArrayList<String>();
      Path lock = disk.resolve("ae.lock");
      if (Files.isRegularFile(lock)) {
        JsonNode locked = JSON.readTree(Files.readAllBytes(lock));
        for (var library : locked.path("libraries").properties()) {
          libraries.add(".ae/libraries/" + library.getValue().asString().substring("sha256:".length()));
        }
        for (var component : locked.path("components").properties()) {
          String path = ".ae/components/" + component.getValue().asString().substring("sha256:".length()) + ".jar";
          input(records, "jar", path, disk);
        }
      }
      for (String path : Language.files(files, libraries)) {
        if (LspEditorFixtures.excludedInput(path)) continue;
        input(records, "design", path, effective);
      }
      if (!files.contains("site.ae")) {
        input(records, "design", "site.ae", effective);
      }
      for (String path : buffers.keySet()) {
        input(records, "disk", path, disk);
      }
      input(records, "lock", "ae.lock", disk);
      for (String path : files) {
        if (!LspEditorFixtures.excludedInput(path) && (path.startsWith("data/")
            || libraries.stream().anyMatch(library -> path.startsWith(library + "/data/")))) {
          input(records, "data", path, disk);
        } else if (path.startsWith(".ae/snapshots/") && selectsSnapshot) {
          input(records, "snapshot", path, disk);
        } else if (path.startsWith(".ae/registry/") && selectsRegistry) {
          input(records, "registry", path, disk);
        }
      }
      var editor = new LspEditorFixtures(new LspEditorFixtures.Inputs(repository, effective, contracts.language(), utf32));
      for (String path : editor.dataFiles()) {
        input(records, "data", path, disk);
      }
      ObjectNode identity = JSON.createObjectNode();
      identity.set("inputs", JSON.valueToTree(records.values()));
      identity.set("versions", versions());
      return digest(canonical(identity));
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
      return JSON.createObjectNode().put("line", line).put("character", utf32 ? text.codePointCount(start, offset) : offset - start);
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
      if (!range.path("start").path("line").isIntegralNumber() || !range.path("end").path("line").isIntegralNumber()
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
    for (String name : List.of("hoverProvider", "definitionProvider", "referencesProvider", "documentSymbolProvider", "documentFormattingProvider")) {
      caps.put(name, true);
    }
    caps.putObject("codeActionProvider").putArray("codeActionKinds").add("quickfix");
    caps.putObject("experimental").putObject("ae")
        .put("protocol", 1).put("context", true).put("status", true).put("diagnosticDetails", true);
    return result;
  }

  private static JsonNode error(int code, String message) {
    return JSON.createObjectNode().put("code", code).put("message", message);
  }

  private static int compareRow(JsonNode left, JsonNode right) {
    int y = Long.compare(left.path("y").asLong(), right.path("y").asLong());
    return y == 0 ? Long.compare(left.path("z").asLong(), right.path("z").asLong()) : y;
  }

  private static String positionKey(JsonNode position) {
    return String.format(java.util.Locale.ROOT, "%010d:%010d", position.path("line").asInt(), position.path("character").asInt());
  }

  private static String path(String uri) {
    return uri.startsWith(URI) ? uri.substring(URI.length()) : "unsupported-uri";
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
  private static void input(Map<String, JsonNode> records, String kind, String path, Path root) throws IOException {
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
      StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes));
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  /// Whether a base contributes stored inputs only or a case contributes its complete site.
  private enum CopyMode { STORES, ALL }

  /// Copies fixture inputs into temporary storage, decoding explicit raw-byte source files.
  private static void copy(Path from, Path to, CopyMode mode) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path source : paths.filter(Files::isRegularFile).toList()) {
        String path = relative(from, source);
        if (mode == CopyMode.STORES && !(path.equals("ae.lock") || path.startsWith(".ae/components/") || path.startsWith(".ae/snapshots/") || path.startsWith(".ae/registry/"))) {
          continue;
        }
        boolean hex = path.endsWith(".hex");
        Path target = inside(to, hex ? path.substring(0, path.length() - 4) : path);
        Files.createDirectories(target.getParent());
        if (hex) {
          Files.write(target, HexFormat.of().parseHex(Files.readString(source, StandardCharsets.UTF_8).replaceAll("\\s", "")));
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
