package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.fixtures.ServeKinds.Declaration;
import org.assemblyengine.build.fixtures.ServeKinds.Declared;
import org.assemblyengine.build.fixtures.ServeKinds.Member;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// One session case of the `ae serve` fixtures, replayed by a model of the contract: the client
/// lines are read in the transcript format of the language server's fixtures, each design file is parsed with the language
/// grammar at each compile barrier, and every server line is compared with what the model sends.
/// The model answers `initialize`, `shutdown` and the requests of `ae/workspace/`, `ae/tool/` and
/// `ae/job/` exactly, and holds a diagnostics notification to its uri, its version and whether it
/// has diagnostics, since what a diagnostic says is the language server’s responsibility. A session starts with no stored file
/// selected, so a compile runs the checks that need none, and a design binds to `kinds.txt`.
final class ServeSession {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String URI = "file:///site/";
  private static final String LIBRARIES = ".ae/libraries/";
  private static final List<String> FILES = List.of("case.txt", "scenario.json", "client.jsonl", "server.jsonl", "site", "kinds.txt");
  private static final Set<String> KERNEL_BLOCKS = Set.of("site", "protection", "owns", "downgrade", "view");

  /// What every session case is checked against: the grammar, the capabilities of `ae lsp`, the
  /// member `ae serve` adds to them, and the schema of each method's result.
  record Contracts(Language language, JsonNode lspCapabilities, JsonNode serveMember, Map<String, ContractSchemas.Loaded> schemas) {}

  /// Where a case is: the repository, the case's path for findings, and its directory.
  record Repository(Path repository, String path, Path directory) {}

  // A compile that bound: the compile number, its identity, the versions and the sources by path.
  private record Bound(int compile, String snapshot, ObjectNode versions, Map<String, Language.Source> sources, Set<String> data) {}

  // A server line the model expects: an exact line, with the method whose result schema it is
  // checked against, or a diagnostics notification held to its uri, version and whether it has
  // diagnostics.
  private sealed interface Expected permits Line, Diagnostics {}

  private record Line(String text, String method) implements Expected {}

  private record Diagnostics(String path, Integer version, boolean any) implements Expected {}

  private record Buffer(String text, int version) {}

  // A result or an error of a request.
  private record Reply(Optional<JsonNode> result, Optional<ObjectNode> error) {
    static Reply of(JsonNode result) {
      return new Reply(Optional.of(result), Optional.empty());
    }

    static Reply error(int code, String message) {
      return new Reply(Optional.empty(), Optional.of(JSON.createObjectNode().put("code", code).put("message", message)));
    }

    static Reply error(int code, String message, String member, String value) {
      ObjectNode error = JSON.createObjectNode().put("code", code).put("message", message);
      error.putObject("data").put(member, value);
      return new Reply(Optional.empty(), Optional.of(error));
    }
  }

  // A block of the retained snapshot with its file and source.
  private record Located(String file, Ebnf.Symbol block, Language.Source source) {}

  private final Path repository;
  private final String path;
  private final Path directory;
  private final Contracts contracts;
  private final List<Finding> findings;
  private final Set<String> facts = new TreeSet<>();
  private final Map<String, Buffer> buffers = new TreeMap<>(ReferenceJson::compareCodePoints);
  private final Set<String> published = new TreeSet<>(ReferenceJson::compareCodePoints);
  private Declared declared;
  private Path disk;
  private boolean utf32;
  private boolean initialized;
  private boolean changed;
  private boolean selected;
  // The edits print offered for a document since its last change, which a client may apply.
  private final Map<String, List<JsonNode>> offered = new TreeMap<>(ReferenceJson::compareCodePoints);
  private int compiles;
  private boolean stale = true;
  private Optional<Bound> retained = Optional.empty();
  private boolean retainedBindingNumber = true;
  private boolean retainedAuthoringDeclarations = true;
  private boolean retainedInputsCaptured = true;

  private ServeSession(Repository at, Contracts contracts, List<Finding> findings) {
    this.repository = at.repository();
    this.path = at.path();
    this.directory = at.directory();
    this.contracts = contracts;
    this.findings = findings;
  }

  /// Replays one session case and returns the situations it shows.
  static Set<String> check(Repository at, Contracts contracts, List<Finding> findings) throws IOException {
    var session = new ServeSession(at, contracts, findings);
    session.run();
    return session.facts;
  }

  private void run() throws IOException {
    for (String file : FILES) {
      if (!Files.exists(directory.resolve(file))) {
        fail(file, "is missing");
        return;
      }
    }

    declared = ServeKinds.read(path + "/kinds.txt", Files.readAllLines(directory.resolve("kinds.txt"), StandardCharsets.UTF_8));
    findings.addAll(declared.problems());
    JsonNode scenario = JSON.readTree(Files.readAllBytes(directory.resolve("scenario.json")));
    if (!declared.problems().isEmpty() || !scenario(scenario)) {
      return;
    }

    Path work = Files.createTempDirectory("ae-serve-fixture-");
    disk = work.resolve("site");
    try {
      for (JsonNode base : scenario.path("base")) {
        copy(FixtureRoots.resolve(repository, "engine/conformance/fixtures").resolve(base.asString()), true);
      }
      copy(directory.resolve("site"), false);
      replay(scenario);
    } finally {
      remove(work);
    }
  }

  // The scenario selects both stored files or neither and can mark a bound checkpoint incomplete.
  private boolean scenario(JsonNode scenario) {
    if (!scenario.path("base").isArray() || !scenario.path("turns").isArray() || scenario.path("turns").isEmpty()) {
      fail("scenario.json", "needs base and nonempty turns arrays");
      return false;
    }
    selected = scenario.path("inputs").path("snapshot").asBoolean(true);
    if (selected != scenario.path("inputs").path("registry").asBoolean(true)) {
      fail("scenario.json", "must select both stored files or neither, since the model compiles with both or without them");
      return false;
    }
    facts.add(selected ? "stored-files-selected" : "no-stored-file");
    for (JsonNode turn : scenario.path("turns")) {
      if (turn.has("disk") || !turn.path("client").isIntegralNumber() || !turn.path("server").isIntegralNumber()) {
        fail("scenario.json", "a turn holds client and server counts, an optional compile, and no disk changes");
        return false;
      }
      if (turn.has("legacyRetained") && !legacyRetainedShape(turn.path("legacyRetained"))) {
        return false;
      }
    }
    return true;
  }

  /// Checks the fixture-only description of incomplete retained metadata.
  private boolean legacyRetainedShape(JsonNode legacy) {
    if (!legacy.isObject()
        || legacy.size() < 2
        || legacy.size() > 3
        || !legacy.path("bindingNumber").isBoolean()
        || !legacy.path("authoringDeclarations").isBoolean()
        || legacy.has("inputsCaptured") && !legacy.path("inputsCaptured").isBoolean()
        || legacy.size() != (legacy.has("inputsCaptured") ? 3 : 2)) {
      fail("scenario.json", "legacyRetained must hold boolean bindingNumber and authoringDeclarations members and an optional boolean inputsCaptured member");
      return false;
    }
    if (legacy.path("bindingNumber").asBoolean() && legacy.path("authoringDeclarations").asBoolean()
        && legacy.path("inputsCaptured").asBoolean(true)) {
      fail("scenario.json", "legacyRetained must mark at least one retained declaration as absent");
      return false;
    }
    return true;
  }

  private void replay(JsonNode scenario) throws IOException {
    List<String> client = Files.readAllLines(directory.resolve("client.jsonl"), StandardCharsets.UTF_8);
    List<String> server = Files.readAllLines(directory.resolve("server.jsonl"), StandardCharsets.UTF_8);
    int ci = 0;
    int si = 0;
    for (JsonNode turn : scenario.path("turns")) {
      if (turn.has("legacyRetained") && !applyLegacyRetained(turn.path("legacyRetained"))) {
        return;
      }
      int clientEnd = ci + turn.path("client").asInt();
      int serverEnd = si + turn.path("server").asInt();
      if (clientEnd > client.size() || serverEnd > server.size()) {
        fail("scenario.json", "a turn consumes past the transcript");
        return;
      }

      var expected = new ArrayList<Expected>();
      changed = false;
      for (; ci < clientEnd; ci++) {
        if (!receive(ci + 1, client.get(ci), expected, turn.path("compile").asBoolean())) {
          return;
        }
      }
      if (turn.path("compile").asBoolean()) {
        compile(expected);
      }
      compare(server.subList(si, serverEnd), si, expected);
      si = serverEnd;
    }
    if (ci != client.size() || si != server.size()) {
      fail("scenario.json", "the turns leave transcript lines unread");
    }
  }

  /// Marks the real retained snapshot as missing legacy binding metadata.
  private boolean applyLegacyRetained(JsonNode legacy) {
    if (retained.isEmpty()) {
      fail("scenario.json", "legacyRetained requires a previously bound checkpoint");
      return false;
    }
    retainedBindingNumber = legacy.path("bindingNumber").asBoolean();
    retainedAuthoringDeclarations = legacy.path("authoringDeclarations").asBoolean();
    retainedInputsCaptured = legacy.path("inputsCaptured").asBoolean(true);
    return true;
  }

  private boolean receive(int number, String line, List<Expected> expected, boolean barrier) throws IOException {
    if (!canonical(line)) {
      fail("client.jsonl", "line " + number + " is not canonical JSON");
      return false;
    }

    JsonNode message = JSON.readTree(line);
    String method = message.path("method").asString("");
    JsonNode params = message.path("params");
    JsonNode id = message.path("id");
    switch (method) {
      case "initialize" -> expected.add(response(id, initialize(params), method));
      case "initialized" -> initialized = true;
      case "shutdown" -> expected.add(response(id, Reply.of(JSON.nullNode()), method));
      case "exit" -> facts.add("exit");
      case "textDocument/didOpen", "textDocument/didChange" -> change(params);
      case "textDocument/didClose" -> close(params);
      case "ae/tool/move" -> facts.add("tool-move-ignored");
      default -> {
        if (barrier || changed) {
          fail("client.jsonl", "line " + number + " sends a request in a turn that changes the inputs or compiles; it belongs to a turn after the compile");
          return false;
        }
        Optional<Reply> reply = request(method, params);
        if (reply.isEmpty()) {
          fail("client.jsonl", "line " + number + " sends `" + method + "`, which the serve model does not answer");
          return false;
        }
        expected.add(response(id, reply.get(), method));
      }
    }
    return true;
  }

  private static boolean canonical(String line) {
    try {
      ReferenceJson.read(line.getBytes(StandardCharsets.UTF_8));
      return true;
    } catch (ReferenceJson.Refused refused) {
      return false;
    }
  }

  private static Line response(JsonNode id, Reply reply, String method) {
    ObjectNode response = JSON.createObjectNode().put("jsonrpc", "2.0");
    response.set("id", id);
    reply.result().ifPresent(r -> response.set("result", r));
    reply.error().ifPresent(e -> response.set("error", e));
    return new Line(ServeValues.canonical(response), method);
  }

  private Reply initialize(JsonNode params) {
    JsonNode options = params.path("initializationOptions").path("ae");
    if (options.has("context")) {
      fail("client.jsonl", "an initialize with a context is the language server’s responsibility, which the serve model does not answer");
    }
    boolean offered = false;
    for (JsonNode encoding : params.path("capabilities").path("general").path("positionEncodings")) {
      offered |= encoding.asString("").equals("utf-32");
    }

    JsonNode serve = options.path("serve");
    if (!serve.isMissingNode() && !serve.isObject()) {
      facts.add("serve-not-object");
      return Reply.error(-32602, "Invalid params");
    }
    JsonNode limit = serve.path("compileLimit");
    if (!limit.isMissingNode() && !(limit.isIntegralNumber() && limit.canConvertToLong() && limit.asLong() >= 1 && limit.asLong() <= 86400)) {
      facts.add(!limit.isIntegralNumber() ? "limit-not-integer" : limit.asLong() < 1 ? "limit-below" : "limit-above");
      return Reply.error(-32602, "Invalid params");
    }

    facts.add(limit.isMissingNode() ? "limit-default" : "limit-" + limit.asLong());
    facts.add(offered ? "encoding-utf32" : "encoding-utf16");
    utf32 = offered;
    ObjectNode capabilities = (ObjectNode) contracts.lspCapabilities().deepCopy();
    capabilities.put("positionEncoding", offered ? "utf-32" : "utf-16");
    ((ObjectNode) capabilities.path("experimental").path("ae")).set("serve", contracts.serveMember());
    ObjectNode result = JSON.createObjectNode();
    result.set("capabilities", capabilities);
    return Reply.of(result);
  }

  private void change(JsonNode params) throws IOException {
    JsonNode document = params.path("textDocument");
    String text = document.has("text") ? document.path("text").asString() : params.path("contentChanges").path(0).path("text").asString();
    String file = relative(document.path("uri").asString());
    applied(file, text);
    buffers.put(file, new Buffer(text, document.path("version").asInt()));
    changed = true;
  }

  // A change after print offered an edit of the document is the client applying one of those edits
  // to the text it had: the text a client saves is what ae serve gave, not text written by hand.
  private void applied(String file, String text) throws IOException {
    List<JsonNode> edits = offered.remove(file);
    if (edits == null) {
      return;
    }
    String before = new String(bytes(file), StandardCharsets.UTF_8);
    for (JsonNode edit : edits) {
      if (apply(before, edit).equals(text)) {
        facts.add("edit-applied");
        return;
      }
    }
    fail("client.jsonl", "the change of " + file + " after print offered an edit is not the text of one of those edits applied");
  }

  private String apply(String text, JsonNode edit) {
    int[] points = text.codePoints().toArray();
    int from = offset(points, edit.path("range").path("start"));
    int to = offset(points, edit.path("range").path("end"));
    return new String(points, 0, from) + edit.path("newText").asString() + new String(points, to, points.length - to);
  }

  // The code point index of an LSP position in the negotiated encoding.
  private int offset(int[] text, JsonNode position) {
    int line = 0;
    int index = 0;
    while (line < position.path("line").asInt() && index < text.length) {
      if (text[index++] == '\n') {
        line++;
      }
    }
    int units = 0;
    while (index < text.length && text[index] != '\n' && units < position.path("character").asInt()) {
      units += utf32 ? 1 : Character.charCount(text[index]);
      index++;
    }
    return index;
  }

  private void close(JsonNode params) {
    buffers.remove(relative(params.path("textDocument").path("uri").asString()));
    changed = true;
  }

  // A compile of the current inputs: each design file is parsed, and when none has a syntax finding
  // the compile binds and replaces the retained snapshot.
  private void compile(List<Expected> expected) throws IOException {
    if (!initialized) {
      fail("scenario.json", "a compile barrier comes before `initialized`");
      return;
    }
    compiles++;

    Map<String, Language.Source> sources = new TreeMap<>(ReferenceJson::compareCodePoints);
    Set<String> broken = new TreeSet<>(ReferenceJson::compareCodePoints);
    for (String file : designs()) {
      Language.Reading reading = contracts.language().read(file, bytes(file));
      sources.put(file, reading.source());
      if (!reading.findings().isEmpty()) {
        broken.add(file);
      }
    }

    if (misnamedBoundary(disk, true)) broken.add("site.ae");
    JsonNode lock = JSON.readTree(Files.readAllBytes(disk.resolve("ae.lock")));
    for (var library : lock.path("libraries").properties()) {
      Path owner = disk.resolve(LIBRARIES + library.getValue().asString().substring("sha256:".length()));
      if (misnamedBoundary(owner, false)) broken.add("site.ae");
    }

    var paths = new TreeSet<String>(ReferenceJson::compareCodePoints);
    paths.addAll(broken);
    paths.addAll(published);
    for (String file : paths) {
      Buffer buffer = buffers.get(file);
      expected.add(new Diagnostics(file, buffer == null ? null : buffer.version(), broken.contains(file)));
    }
    published.clear();
    published.addAll(broken);

    Set<String> data = dataInputs();
    stale = !broken.isEmpty();
    if (broken.isEmpty() && binds(sources, data)) {
      retained = Optional.of(new Bound(compiles, identity(sources, data), versions(), sources, data));
      retainedBindingNumber = true;
      retainedAuthoringDeclarations = true;
      retainedInputsCaptured = true;
      facts.add(compiles > 1 ? "rebound" : "bound");
    } else {
      facts.add(retained.isPresent() ? "stale-retained" : "never-bound");
    }
  }

  // Whether each block binds to the kernel's block types and the declarations, which the model
  // holds the case to, since the binding findings of a design are the language server’s responsibility and not this model's.
  private boolean binds(Map<String, Language.Source> sources, Set<String> data) throws IOException {
    for (var entry : sources.entrySet()) {
      Language.Source source = entry.getValue();
      for (Ebnf.Symbol block : ShapeSyntax.blocks(source.tree().orElseThrow())) {
        String type = name(source, block, 0);
        if (KERNEL_BLOCKS.contains(type)) {
          continue;
        }
        Optional<Declaration> declaration = type.equals("settings") ? declared.group(name(source, block, 1)) : declared.kind(type);
        if (declaration.isEmpty() || !usesComponent(entry.getKey(), declaration.get().component(), sources, disk)
            || !bindsMembers(declaration.get(), block, source.text(), entry.getKey(), data)) {
          fail(entry.getKey(), "a block of type `" + type + "` does not bind to kinds.txt, and the serve model holds every design to bind");
          return false;
        }
      }
    }
    return true;
  }

  static boolean usesComponent(String file, String component, Map<String, Language.Source> sources, Path disk) throws IOException {
    if (component.equals(ServeKinds.KERNEL)) {
      return true;
    }
    if (file.startsWith(LIBRARIES)) {
      int end = file.indexOf('/', LIBRARIES.length());
      Path manifest = disk.resolve(file.substring(0, end)).resolve("library.json");
      if (!Files.isRegularFile(manifest)) {
        return false;
      }
      for (JsonNode use : JSON.readTree(Files.readAllBytes(manifest)).path("uses")) {
        if (use.isString() && use.asString().equals(component)) {
          return true;
        }
      }
      return false;
    }
    Language.Source site = sources.get("site.ae");
    if (site == null) {
      return false;
    }
    for (Ebnf.Symbol block : ShapeSyntax.blocks(site.tree().orElseThrow())) {
      if (name(site, block, 0).equals("site")) {
        Ebnf.Symbol uses = members(block, site.text()).get("uses");
        if (uses == null) {
          return false;
        }
        Member strings = new Member("uses", "STRINGS", false, List.of(), List.of());
        return ServeValues.read(strings, uses, site.text()).stream()
            .flatMap(value -> value.valueStream()).anyMatch(value -> value.asString().equals(component));
      }
    }
    return false;
  }

  private static boolean bindsMembers(Declaration declaration, Ebnf.Symbol block, int[] text, String file, Set<String> data) {
    Map<String, Ebnf.Symbol> held = members(block, text);
    for (Member member : declaration.members()) {
      Ebnf.Symbol value = held.remove(member.name());
      Optional<JsonNode> read = value == null ? Optional.empty() : ServeValues.read(member, value, text);
      if (value == null ? member.required() : read.isEmpty() || member.type().equals("DATA_FILE")
          && (ServeValues.print(member, read.get()).isEmpty() || !data.contains(dataPath(file, read.get().asString())))) {
        return false;
      }
    }
    return held.isEmpty();
  }

  static String dataPath(String file, String value) {
    if (file.startsWith(LIBRARIES)) {
      int end = file.indexOf('/', LIBRARIES.length());
      return file.substring(0, end + 1) + "data/" + value;
    }
    return "data/" + value;
  }

  private static Map<String, Ebnf.Symbol> members(Ebnf.Symbol block, int[] text) {
    Map<String, Ebnf.Symbol> held = new TreeMap<>();
    for (Ebnf.Symbol member : ShapeSyntax.members(block.first("record"))) {
      held.put(Language.spelling(text, member.first("Name")), ShapeSyntax.value(member));
    }
    return held;
  }

  private static String name(Language.Source source, Ebnf.Symbol block, int index) {
    return Language.spelling(source.text(), block.all("Name").get(index));
  }

  private ObjectNode versions() {
    ObjectNode versions = JSON.createObjectNode();
    buffers.forEach((file, buffer) -> versions.put(file, buffer.version()));
    return versions;
  }

  // The snapshot identity the language server gives a bound compile, for one with no stored file
  // selected: the digest of each input and the open versions.
  private String identity(Map<String, Language.Source> sources, Set<String> data) throws IOException {
    var records = new TreeMap<String, JsonNode>(ReferenceJson::compareCodePoints);
    JsonNode lock = JSON.readTree(Files.readAllBytes(disk.resolve("ae.lock")));
    for (var component : lock.path("components").properties()) {
      String jar = ".ae/components/" + component.getValue().asString().substring("sha256:".length()) + ".jar";
      record(records, "jar", jar, disk.resolve(jar));
    }
    for (String file : sources.keySet()) {
      recordBytes(records, "design", file, Optional.of(bytes(file)));
    }
    for (String file : buffers.keySet()) {
      record(records, "disk", file, disk.resolve(file));
    }
    record(records, "lock", "ae.lock", disk.resolve("ae.lock"));
    for (String file : data) {
      record(records, "data", file, disk.resolve(file));
    }
    for (String file : files()) {
      if (selected && file.startsWith(".ae/snapshots/")) {
        record(records, "snapshot", file, disk.resolve(file));
      } else if (selected && file.startsWith(".ae/registry/")) {
        record(records, "registry", file, disk.resolve(file));
      }
    }
    for (String named : namedData(sources)) {
      if (!records.containsKey("data:" + named)) {
        fail("site", "a design names the absent data file " + named + ", which the serve model does not hold");
      }
    }

    ObjectNode identity = JSON.createObjectNode();
    identity.set("inputs", JSON.valueToTree(records.values()));
    identity.set("versions", versions());
    return ReferenceJson.fingerprint(ServeValues.canonical(identity).getBytes(StandardCharsets.UTF_8)).substring("sha256:".length());
  }

  private Set<String> namedData(Map<String, Language.Source> sources) {
    var named = new TreeSet<String>();
    sources.forEach((file, source) -> {
      for (Ebnf.Symbol block : ShapeSyntax.blocks(source.tree().orElseThrow())) {
        Map<String, Ebnf.Symbol> held = members(block, source.text());
        declared.kind(name(source, block, 0)).ifPresent(kind -> kind.members().stream()
            .filter(m -> m.type().equals("DATA_FILE") && held.containsKey(m.name()))
            .map(m -> dataPath(file, ServeValues.read(m, held.get(m.name()), source.text()).orElseThrow().asString()))
            .filter(path -> !excludedInput(path)).forEach(named::add));
      }
    });
    return named;
  }

  private static void record(Map<String, JsonNode> records, String kind, String file, Path at) throws IOException {
    recordBytes(records, kind, file, FixtureInputBytes.read(at, file));
  }

  private static void recordBytes(Map<String, JsonNode> records, String kind, String file, Optional<byte[]> bytes) {
    ObjectNode record = JSON.createObjectNode().put("kind", kind).put("path", file);
    if (bytes.isPresent()) {
      record.put("digest", ReferenceJson.fingerprint(bytes.get()).substring("sha256:".length()));
    } else {
      record.putNull("digest");
    }
    records.put(kind + ":" + file, record);
  }

  // The design files of the effective site: `site.ae`, the site's design files and those of each
  // locked library, with the open buffers laid over the disk.
  private List<String> designs() throws IOException {
    var libraries = new ArrayList<String>();
    JsonNode lock = JSON.readTree(Files.readAllBytes(disk.resolve("ae.lock")));
    for (var library : lock.path("libraries").properties()) {
      libraries.add(LIBRARIES + library.getValue().asString().substring("sha256:".length()));
    }
    return Language.files(files(), libraries).stream().filter(p -> !excludedInput(p)).toList();
  }

  private Set<String> files() throws IOException {
    var files = new TreeSet<String>(ReferenceJson::compareCodePoints);
    try (Stream<Path> walk = Files.walk(disk)) {
      walk.filter(Files::isRegularFile).forEach(p -> files.add(disk.relativize(p).toString().replace('\\', '/')));
    }
    files.addAll(buffers.keySet());
    return files;
  }

  private byte[] bytes(String file) throws IOException {
    Buffer buffer = buffers.get(file);
    return buffer != null ? buffer.text().getBytes(StandardCharsets.UTF_8) : Files.readAllBytes(disk.resolve(file));
  }

  private Optional<Reply> request(String method, JsonNode params) throws IOException {
    return switch (method) {
      case "ae/workspace/members" -> Optional.of(members(params));
      case "ae/workspace/settings" -> Optional.of(settings(params));
      case "ae/workspace/print" -> Optional.of(print(params));
      case "ae/tool/list" -> Optional.of(list("tools", "tool-list-empty"));
      case "ae/job/list" -> Optional.of(list("jobs", "job-list-empty"));
      case "ae/tool/begin", "ae/tool/scratch", "ae/job/start" -> Optional.of(targeted(method, params));
      case "ae/tool/insert", "ae/tool/remove", "ae/tool/commit", "ae/tool/cancel" -> Optional.of(unknown("Unknown session", "session", params, "unknown-session-" + method.substring("ae/tool/".length())));
      case "ae/job/cancel", "ae/job/result", "ae/job/discard" -> Optional.of(unknown("Unknown job", "job", params, "unknown-job-" + method.substring("ae/job/".length())));
      default -> Optional.empty();
    };
  }

  private Reply list(String member, String fact) {
    facts.add(fact);
    ObjectNode result = JSON.createObjectNode();
    result.putArray(member);
    return Reply.of(result);
  }

  // A begin, a scratch or a start, refused by the first rows of the contract's table that a site with
  // no authoring module reaches: its parameters, the retained snapshot, and the tool or solver,
  // which such a site does not offer.
  private Reply targeted(String method, JsonNode params) {
    boolean scratch = method.equals("ae/tool/scratch");
    String named = method.equals("ae/job/start") ? "solver" : "tool";
    JsonNode snapshot = scratch ? params.path("snapshot") : params.path("target").path("snapshot");
    boolean target = scratch
        ? params.path("path").isString() && params.path("kind").isString() && params.path("name").isString()
        : params.path("target").path("path").isString() && position(params.path("target").path("start"));
    if (!params.path("component").isString() || !params.path(named).isString() || !target || (!snapshot.isMissingNode() && !snapshot.isString())) {
      facts.add("targeted-invalid-params");
      if (retained.isEmpty()) {
        facts.add("targeted-order-params-unbound");
      }
      return Reply.error(-32602, "Invalid params");
    }
    if (retained.isEmpty() || (snapshot.isString() && !snapshot.asString().equals(retained.get().snapshot()))) {
      facts.add(retained.isEmpty() ? "targeted-before-bound" : "targeted-other-snapshot");
      return Reply.error(-32801, "Content modified");
    }
    String fact = scratch ? "unknown-tool-scratch" : method.equals("ae/job/start") ? "unknown-solver" : "unknown-tool-begin";
    return unknown(named.equals("tool") ? "Unknown tool" : "Unknown solver", named, params, fact);
  }

  // A site whose components have no authoring module offers no tool, no solver, no session and no
  // job, so every name a request gives is unknown.
  private Reply unknown(String message, String member, JsonNode params, String fact) {
    if (!params.path(member).isString()) {
      return Reply.error(-32602, "Invalid params");
    }
    facts.add(fact);
    return Reply.error(-32602, message, member, params.path(member).asString());
  }

  private Reply members(JsonNode params) {
    if (!params.path("path").isString() || !position(params.path("start")) || (params.has("snapshot") && !params.path("snapshot").isString())) {
      facts.add("members-invalid-params");
      invalidParamsBeforeIncomplete("members");
      return Reply.error(-32602, "Invalid params");
    }
    Optional<Reply> modified = contentModified(params, "members");
    if (modified.isPresent()) {
      return modified.get();
    }

    Optional<Located> element = element(params.path("path").asString(), params.path("start"));
    if (element.isEmpty()) {
      facts.add("members-unknown-element");
      return Reply.error(-32602, "Unknown element");
    }

    Declaration kind = declared.kind(name(element.get().source(), element.get().block(), 0)).orElseThrow();
    ObjectNode result = tagged();
    ObjectNode described = result.putObject("element");
    described.put("name", name(element.get().source(), element.get().block(), 1)).put("kind", kind.name()).put("component", kind.component());
    result.set("members", entries(kind, element));
    facts.add(kind.component().equals(ServeKinds.KERNEL) ? "members-cells" : "members-extension");
    if (kind.owner() == ServeKinds.Owner.CELLS || kind.owner() == ServeKinds.Owner.PART) {
      facts.add("members-kernel-presentation");
    }
    if (element.get().file().startsWith(LIBRARIES)) {
      facts.add("members-library");
    }
    return Reply.of(result);
  }

  private Optional<Located> element(String file, JsonNode start) {
    Language.Source source = retained.orElseThrow().sources().get(file);
    if (source == null) {
      return Optional.empty();
    }
    for (Ebnf.Symbol block : ShapeSyntax.blocks(source.tree().orElseThrow())) {
      String type = name(source, block, 0);
      if (!type.equals("settings") && declared.kind(type).isPresent() && position(source.text(), block.start()).equals(start)) {
        return Optional.of(new Located(file, block, source));
      }
    }
    return Optional.empty();
  }

  private ArrayNode entries(Declaration declaration, Optional<Located> block) {
    ArrayNode entries = JSON.createArrayNode();
    Map<String, Ebnf.Symbol> held = block.map(b -> members(b.block(), b.source().text())).orElse(Map.of());
    for (Member member : declaration.members()) {
      ObjectNode entry = entries.addObject();
      entry.put("name", member.name()).put("type", member.type()).put("presence", member.required() ? "required" : "optional");
      entry.set("words", member.type().equals("CHOICE") ? JSON.valueToTree(member.words()) : JSON.nullNode());
      if (member.type().equals("RECORDS")) {
        ArrayNode fields = entry.putArray("fields");
        member.fields().forEach(f -> fields.addObject().put("name", f.name()).put("type", f.type()).set("words", f.type().equals("CHOICE") ? JSON.valueToTree(f.words()) : JSON.nullNode()));
      } else {
        entry.putNull("fields");
      }

      Ebnf.Symbol value = held.get(member.name());
      int[] text = block.map(b -> b.source().text()).orElse(new int[0]);
      JsonNode read = value == null ? JSON.nullNode() : ServeValues.read(member, value, text).orElseThrow();
      entry.set("value", read);
      entry.set("range", value == null ? JSON.nullNode() : span(text, value.start(), value.end()));
      ServeKinds.kernelPresentation(declaration, member.name()).ifPresent(presentation -> present(entry, presentation));
      facts.add(value == null ? "value-absent" : "value-" + member.type());
      if (member.type().equals("NUMBER") && value != null && !read.asString().equals(Language.spelling(text, value))) {
        facts.add("number-respelled");
      }
    }
    return entries;
  }

  /// Adds the kernel's text for a declaration and, for a choice, for each of its words.
  private static void present(ObjectNode entry, ServeKinds.Presentation presentation) {
    entry.put("label", presentation.text().label()).put("description", presentation.text().description());
    if (presentation.choices().isEmpty()) return;

    ArrayNode choices = entry.putArray("choices");
    for (ServeKinds.Choice choice : presentation.choices()) {
      choices.addObject().put("word", choice.word()).put("label", choice.text().label()).put("description", choice.text().description());
    }
  }

  private Reply settings(JsonNode params) {
    boolean onlySnapshot = params.isMissingNode() || (params.isObject() && params.properties().stream().allMatch(e -> e.getKey().equals("snapshot") && e.getValue().isString()));
    if (!onlySnapshot) {
      facts.add("settings-invalid-params");
      invalidParamsBeforeIncomplete("settings");
      return Reply.error(-32602, "Invalid params");
    }
    Optional<Reply> modified = contentModified(params, "settings");
    if (modified.isPresent()) {
      return modified.get();
    }

    ObjectNode result = tagged();
    ArrayNode groups = result.putArray("groups");
    List<Declaration> used = declared.groups().stream()
        .sorted(Comparator.comparing(Declaration::name, ReferenceJson::compareCodePoints).thenComparing(Declaration::component, ReferenceJson::compareCodePoints))
        .toList();
    for (Declaration group : used) {
      Optional<Located> block = settingsBlock(group.name());
      ObjectNode entry = groups.addObject().put("group", group.name()).put("component", group.component());
      entry.set("members", entries(group, block));
      entry.set("block", block.isEmpty() ? JSON.nullNode() : JSON.createObjectNode().put("path", block.get().file()).set("range", span(block.get().source().text(), block.get().block().start(), block.get().block().end())));
      facts.add(block.isEmpty() ? "settings-no-block" : "settings-block");
    }
    if (used.size() > 1) {
      facts.add("settings-several-groups");
    }
    return Reply.of(result);
  }

  private Optional<Located> settingsBlock(String group) {
    for (var entry : retained.orElseThrow().sources().entrySet()) {
      Language.Source source = entry.getValue();
      for (Ebnf.Symbol block : ShapeSyntax.blocks(source.tree().orElseThrow())) {
        if (name(source, block, 0).equals("settings") && name(source, block, 1).equals(group)) {
          return Optional.of(new Located(entry.getKey(), block, source));
        }
      }
    }
    return Optional.empty();
  }

  private ObjectNode tagged() {
    Bound bound = retained.orElseThrow();
    facts.add(bound.compile() < compiles ? "tagged-older-compile" : bound.compile() > 1 ? "tagged-later-compile" : "tagged-first-compile");
    ObjectNode result = JSON.createObjectNode();
    result.put("compile", bound.compile()).put("snapshot", bound.snapshot()).put("stale", stale);
    result.set("versions", bound.versions().deepCopy());
    return result;
  }

  // The refusal of a request made for another snapshot or one with incomplete retained metadata.
  private Optional<Reply> contentModified(JsonNode params, String method) {
    if (retained.isEmpty()) {
      facts.add(method + "-before-bound");
      return Optional.of(Reply.error(-32801, "Content modified"));
    }
    if (incompleteRetained(method)) {
      return Optional.of(Reply.error(-32801, "Content modified"));
    }
    if (params.has("snapshot") && !params.path("snapshot").asString().equals(retained.get().snapshot())) {
      facts.add(method + "-other-snapshot");
      return Optional.of(Reply.error(-32801, "Content modified"));
    }
    if (params.has("snapshot")) {
      facts.add(method + "-same-snapshot");
    }
    return Optional.empty();
  }

  // Checks that malformed parameters are refused before incomplete retained metadata.
  private void invalidParamsBeforeIncomplete(String method) {
    if (retained.isPresent() && (!retainedBindingNumber || !retainedAuthoringDeclarations)) {
      incompleteRetained(method);
      facts.add(method + "-invalid-params-incomplete-retained");
    }
  }

  // Records each missing field so the fixture gate requires both refusal causes on each method.
  private boolean incompleteRetained(String method) {
    boolean incomplete = false;
    if (!retainedBindingNumber) {
      facts.add(method + "-incomplete-binding-number");
      incomplete = true;
    }
    if (!retainedAuthoringDeclarations) {
      facts.add(method + "-incomplete-authoring-declarations");
      incomplete = true;
    }
    return incomplete;
  }

  private Reply print(JsonNode params) throws IOException {
    JsonNode target = params.path("target");
    boolean element = target.path("path").isString() && position(target.path("start")) && !target.has("group");
    boolean group = target.path("group").isString() && !target.has("path") && !target.has("start");
    if (!(element || group) || !params.path("member").isString() || !params.has("value") || (params.has("snapshot") && !params.path("snapshot").isString())) {
      facts.add("print-invalid-params");
      invalidParamsBeforeIncomplete("print");
      return Reply.error(-32602, "Invalid params");
    }

    List<Refusal> rows = refusals(params, group ? Optional.of(target.path("group").asString()) : Optional.empty());
    if (rows.size() > 1) {
      facts.add("print-order-" + rows.get(0).row() + "-" + rows.get(1).row());
    }
    if (!rows.isEmpty()) {
      facts.add("print-refused-" + rows.getFirst().row());
      return rows.getFirst().reply();
    }
    return printed(params, group ? Optional.of(target.path("group").asString()) : Optional.empty());
  }

  // A row of the contract's table of refusals that applies to a print request.
  private record Refusal(String row, Reply reply) {}

  // Every row of the table that applies to the request, each worked out on its own, in the table's
  // order: so a request that meets two rows shows which one the table puts first.
  private List<Refusal> refusals(JsonNode params, Optional<String> group) throws IOException {
    var rows = new ArrayList<Refusal>();
    if (retained.isEmpty()) {
      facts.add("print-before-bound");
      rows.add(new Refusal("content", Reply.error(-32801, "Content modified")));
      return rows;
    }
    if (!retainedInputsCaptured) {
      facts.add("print-incomplete-captured-inputs");
    }
    if (incompleteRetained("print") || !retainedInputsCaptured) {
      facts.add("print-refused-content");
      rows.add(new Refusal("content", Reply.error(-32801, "Content modified")));
      return rows;
    }

    Optional<Located> target = target(params, group);
    boolean otherSnapshot = params.has("snapshot") && !params.path("snapshot").asString().equals(retained.get().snapshot());
    // The file of an element target is named by its path, whatever its start names.
    Optional<String> file = group.isPresent() ? target.map(Located::file) : Optional.of(params.path("target").path("path").asString());
    boolean otherText = file.isPresent() && !sameText(file.get());
    if (otherSnapshot || otherText) {
      facts.add(otherSnapshot ? "print-other-snapshot" : target.isEmpty() ? "print-file-changed-unknown-start" : "print-file-changed");
      rows.add(new Refusal("content", Reply.error(-32801, "Content modified")));
    }
    if (group.isPresent() && declared.group(group.get()).isEmpty()) {
      rows.add(new Refusal("target", Reply.error(-32602, "Unknown group", "group", group.get())));
    } else if (group.isEmpty() && target.isEmpty()) {
      rows.add(new Refusal("target", Reply.error(-32602, "Unknown element")));
    } else if (target.isEmpty()) {
      rows.add(new Refusal("block", Reply.error(-32602, "No settings block", "group", group.get())));
    }
    if (target.isEmpty()) {
      return rows;
    }

    if (target.get().file().startsWith(LIBRARIES)) {
      rows.add(new Refusal("library", Reply.error(-32803, "Locked library", "path", target.get().file())));
    }
    String name = params.path("member").asString();
    Optional<Member> member = declaration(target.get(), group).members().stream().filter(m -> m.name().equals(name)).findFirst();
    JsonNode value = params.path("value");
    if (member.isPresent() && member.get().type().equals("DATA_FILE") && !value.isNull()
        && ServeValues.print(member.get(), value).isPresent()) {
      facts.add(retained.get().data().contains(dataPath(target.get().file(), value.asString()))
          ? "print-data-present" : "print-data-missing");
    }
    if (member.isEmpty()) {
      rows.add(new Refusal("member", Reply.error(-32602, "Unknown member", "member", name)));
    } else if (value.isNull() && member.get().required()) {
      rows.add(new Refusal("required", Reply.error(-32602, "Required member", "member", name)));
    } else if (!value.isNull() && (ServeValues.print(member.get(), value).isEmpty()
        || member.get().type().equals("DATA_FILE") && !retained.get().data().contains(dataPath(target.get().file(), value.asString())))) {
      Reply invalid = Reply.error(-32602, "Invalid value", "member", name);
      ((ObjectNode) invalid.error().orElseThrow().path("data")).put("type", member.get().type());
      facts.add("invalid-" + member.get().type());
      if (member.get().type().equals("NUMBER") && value.isString()) {
        facts.add(numberFact(value.asString()));
      }
      rows.add(new Refusal("value", invalid));
    }
    return rows;
  }

  private Optional<Located> target(JsonNode params, Optional<String> group) {
    if (group.isPresent()) {
      return declared.group(group.get()).isEmpty() ? Optional.empty() : settingsBlock(group.get());
    }
    return element(params.path("target").path("path").asString(), params.path("target").path("start"));
  }

  // Whether a file holds the text the retained snapshot bound; a file the snapshot has not holds
  // other text.
  private boolean sameText(String file) throws IOException {
    Language.Source source = retained.orElseThrow().sources().get(file);
    if (source == null || !Files.exists(disk.resolve(file)) && !buffers.containsKey(file)) {
      return source == null;
    }
    int[] now = new String(bytes(file), StandardCharsets.UTF_8).codePoints().toArray();
    return Arrays.equals(now, source.text());
  }

  private Declaration declaration(Located target, Optional<String> group) {
    return group.isPresent() ? declared.group(group.get()).orElseThrow() : declared.kind(name(target.source(), target.block(), 0)).orElseThrow();
  }

  private Reply printed(JsonNode params, Optional<String> group) {
    Located target = target(params, group).orElseThrow();
    Member member = declaration(target, group).members().stream().filter(m -> m.name().equals(params.path("member").asString())).findFirst().orElseThrow();
    JsonNode value = params.path("value");
    Optional<String> text = value.isNull() ? Optional.empty() : ServeValues.print(member, value);

    boolean held = members(target.block(), target.source().text()).containsKey(member.name());
    facts.add(value.isNull() ? "print-remove" : held ? "print-replace" : "print-add");
    facts.add("print-" + member.type());
    if (group.isPresent()) {
      facts.add("print-settings");
    }
    if (member.type().equals("NUMBER") && value.isString()) {
      facts.add(numberFact(value.asString()));
    }
    return edit(target, member.name(), text);
  }

  // Which bound of the syntax stage a number spelling meets: a number at the top of the range or at
  // the limit of digits is accepted, and one past either is refused.
  private static String numberFact(String spelling) {
    if (List.of("Integer", "Decimal", "Fraction").stream().noneMatch(kind -> NumberSyntax.spelledAsNumber(kind, spelling))) {
      return "number-not-a-token";
    }
    if (NumberSyntax.tooLong(spelling)) {
      return "number-past-digit-limit";
    }
    if (List.of(spelling.replace("-", "").split("[./]")).stream().anyMatch(part -> part.length() == NumberSyntax.MAX_DIGITS)) {
      return "number-at-digit-limit";
    }
    if (spelling.indexOf('/') < 0 && spelling.indexOf('.') < 0) {
      BigInteger integer = new BigInteger(spelling);
      return integer.compareTo(NumberSyntax.LONG_MAX) > 0 ? "integer-past-range" : integer.equals(NumberSyntax.LONG_MAX) ? "integer-at-range" : "number-in-range";
    }
    if (NumberSyntax.zeroDenominator(spelling)) {
      return "number-zero-denominator";
    }
    NumberSyntax.Value value = NumberSyntax.value(spelling).orElseThrow();
    if (!value.fits()) {
      return "number-past-range";
    }
    return value.denominator().equals(NumberSyntax.LONG_MAX) ? "number-at-range" : "number-in-range";
  }

  // The edit that rewrites the target's block in canonical form with the member set, added or left
  // out, and the text of the value in it.
  private Reply edit(Located target, String member, Optional<String> printed) {
    int[] text = target.source().text();
    Ebnf.Symbol block = target.block();
    List<Ebnf.Symbol> all = ShapeSyntax.members(block.first("record"));
    Optional<Ebnf.Symbol> held = all.stream().filter(m -> Language.spelling(text, m.first("Name")).equals(member)).findFirst();

    String changed;
    if (held.isPresent()) {
      Ebnf.Symbol old = held.get();
      Ebnf.Symbol oldValue = ShapeSyntax.value(old);
      String comments = nestedComments(text, oldValue);
      if (!comments.isEmpty()) {
        facts.add(printed.isEmpty() ? "print-remove-nested-comments" : "print-replace-nested-comments");
        if (printed.isPresent() && comments.lines().count() >= 3) {
          facts.add("print-replace-three-nested-comments");
        }
        if (printed.isPresent() && oldValue.name().equals("record")) {
          facts.add("print-replace-record-comments");
        }
        if (printed.isPresent() && oldValue.name().equals("list") && ShapeSyntax.items(oldValue).isEmpty()) {
          facts.add("print-replace-empty-commented-list");
        }
        if (printed.isEmpty()) {
          facts.add(old.equals(all.getLast()) ? "print-remove-last-commented" : "print-remove-before-member-commented");
        }
      }
      String replacement = printed.map(value -> member + " = " + value).orElse("");
      changed = splice(text, block, old.start(), old.end(), comments + replacement);
    } else {
      List<Ebnf.Symbol> entries = ShapeSyntax.recordItems(block.first("record"));
      if (!entries.isEmpty() && entries.getLast().name().equals("Comment")) {
        facts.add("print-add-after-comment");
        if (all.isEmpty()) {
          facts.add("print-add-comments-only");
        }
      }
      int at = block.first("record").end() - 1;
      changed = splice(text, block, at, at, "\n" + member + " = " + printed.orElseThrow() + "\n");
    }

    String canonical = ServeValues.canonicalBlock(contracts.language(), changed).orElseThrow();
    ObjectNode result = tagged();
    result.set("text", printed.isEmpty() ? JSON.nullNode() : JSON.getNodeFactory().stringNode(valueText(canonical, member)));
    ObjectNode change = result.putObject("edit").putArray("documentChanges").addObject();
    ObjectNode document = change.putObject("textDocument").put("uri", URI + target.file());
    Buffer buffer = buffers.get(target.file());
    if (buffer == null) {
      document.putNull("version");
    } else {
      document.put("version", buffer.version());
    }
    ObjectNode textEdit = change.putArray("edits").addObject().put("newText", canonical);
    textEdit.set("range", span(text, block.start(), block.end()));
    offered.computeIfAbsent(target.file(), f -> new ArrayList<>()).add(textEdit);
    facts.add(buffer == null ? "print-closed-file" : "print-open-file");
    return Reply.of(result);
  }

  static String nestedComments(int[] text, Ebnf.Symbol symbol) {
    if (symbol.name().equals("Comment")) {
      return ShapeSyntax.comment(text, symbol) + "\n";
    }
    StringBuilder comments = new StringBuilder();
    for (Ebnf.Node child : symbol.children()) {
      if (child instanceof Ebnf.Symbol nested) {
        comments.append(nestedComments(text, nested));
      }
    }
    return comments.toString();
  }

  private static String splice(int[] text, Ebnf.Symbol block, int from, int to, String inserted) {
    return new String(text, block.start(), from - block.start()) + inserted + new String(text, to, block.end() - to);
  }

  private String valueText(String block, String member) {
    Language.Source source = contracts.language().read("block.ae", (block + "\n").getBytes(StandardCharsets.UTF_8)).source();
    Ebnf.Symbol parsed = ShapeSyntax.blocks(source.tree().orElseThrow()).getFirst();
    return Language.spelling(source.text(), members(parsed, source.text()).get(member));
  }

  // The expected server lines of a turn against the case's lines.
  private void compare(List<String> lines, int offset, List<Expected> expected) {
    for (int i = 0; i < Math.max(lines.size(), expected.size()); i++) {
      String where = "line " + (offset + i + 1);
      if (i >= lines.size()) {
        fail("server.jsonl", where + " is missing, and must be `" + describe(expected.get(i)) + "`");
        continue;
      }
      JsonNode message = JSON.readTree(lines.get(i));
      if (message.has("id") && message.has("method")) {
        fail("server.jsonl", where + " is a request to the client, which `ae serve` never sends");
        continue;
      }
      if (i >= expected.size()) {
        fail("server.jsonl", where + " is more than the model sends: `" + lines.get(i) + "`");
        continue;
      }

      facts.add("server-lines-hold-no-request");
      switch (expected.get(i)) {
        case Line exact -> {
          checkSchema(message, exact.method(), where);
          if (!exact.text().equals(lines.get(i))) {
            fail("server.jsonl", where + " must be `" + exact.text() + "`, not `" + lines.get(i) + "`");
          }
        }
        case Diagnostics diagnostics -> diagnostics(message, diagnostics, where);
      }
    }
  }

  private void diagnostics(JsonNode message, Diagnostics expected, String where) {
    JsonNode params = message.path("params");
    boolean same = message.path("method").asString("").equals("textDocument/publishDiagnostics")
        && params.path("uri").asString("").equals(URI + expected.path())
        && (expected.version() == null ? !params.has("version") : params.path("version").asInt(-1) == expected.version())
        && params.path("diagnostics").isArray()
        && params.path("diagnostics").isEmpty() != expected.any();
    if (!same) {
      fail("server.jsonl", where + " must be `" + describe(expected) + "`");
    }
    facts.add(expected.any() ? "diagnostics-published" : "diagnostics-cleared");
  }

  private static String describe(Expected expected) {
    return switch (expected) {
      case Line line -> line.text();
      case Diagnostics d -> "diagnostics of " + d.path() + (d.version() == null ? " with no version" : " at version " + d.version()) + (d.any() ? ", not empty" : ", empty");
    };
  }

  // A result of this contract against the schema of its method.
  private void checkSchema(JsonNode message, String method, String where) {
    ContractSchemas.Loaded schema = contracts.schemas().get(method);
    if (schema != null && message.has("result")) {
      schema.schema().validate(message.path("result")).forEach(e -> fail("server.jsonl", where + " does not match the schema of " + method + ": " + e));
    }
  }

  private static boolean position(JsonNode position) {
    return position.isObject() && position.path("line").isIntegralNumber() && position.path("character").isIntegralNumber();
  }

  private JsonNode span(int[] text, int from, int to) {
    ObjectNode range = JSON.createObjectNode();
    range.set("start", position(text, from));
    range.set("end", position(text, to));
    return range;
  }

  // An LSP position of a code point index, in the negotiated encoding.
  private JsonNode position(int[] text, int index) {
    int line = 0;
    int start = 0;
    for (int i = 0; i < index; i++) {
      if (text[i] == '\n') {
        line++;
        start = i + 1;
      }
    }
    int character = utf32 ? index - start : new String(text, start, index - start).length();
    if (character != index - start) {
      facts.add("position-utf16-differs");
    }
    return JSON.createObjectNode().put("line", line).put("character", character);
  }

  private static String relative(String uri) {
    return uri.startsWith(URI) ? uri.substring(URI.length()) : uri;
  }

  private void copy(Path from, boolean stores) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path source : walk.filter(p -> !p.equals(from)).toList()) {
        String file = from.relativize(source).toString().replace('\\', '/');
        if (stores && !(file.equals("ae.lock") || file.startsWith(".ae/components/") || file.startsWith(".ae/snapshots/") || file.startsWith(".ae/registry/"))) {
          continue;
        }
        Path target = disk.resolve(file);
        Files.createDirectories(target.getParent());
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
          Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        }
      }
    }
  }

  /// Excludes misspelled boundaries everywhere, but reserves stores only at the site.
  static boolean excludedInput(String path) {
    if (!path.startsWith(LIBRARIES)) return excludedData(path, true);
    int root = path.indexOf('/', LIBRARIES.length());
    return root >= 0 && excludedData(path.substring(root + 1), false);
  }

  /// Site store contents and case variants of a reserved root are not captured inputs.
  static boolean excludedData(String path, boolean site) {
    String[] parts = path.split("/", 3);
    if (!parts[0].equals("data")) return parts[0].matches("(?i:data)");
    if (parts.length < 2) return false;
    String child = parts[1];
    return (site && child.matches("(?i:stores)")) || (!child.equals("solved") && child.matches("(?i:solved)"));
  }

  /// Only the entries in the owner and its exactly spelled data directory can supply a spelling finding.
  static boolean misnamedBoundary(Path owner, boolean site) throws IOException {
    if (!Files.isDirectory(owner)) return false;
    try (var names = Files.list(owner)) {
      if (names.anyMatch(p -> excludedData(p.getFileName().toString(), site))) return true;
    }
    Path data = owner.resolve("data");
    if (!Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)) return false;
    try (var names = Files.list(data)) {
      return names.map(p -> p.getFileName().toString()).anyMatch(name -> !name.equals("stores") && excludedData("data/" + name, site));
    }
  }

  static Set<String> captureData(Path data) throws IOException {
    var paths = new TreeSet<String>(ReferenceJson::compareCodePoints);
    if (!Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)) {
      return paths;
    }
    try (var entries = Files.list(data.getParent())) {
      if (entries.noneMatch(p -> p.getFileName().toString().equals("data"))) return paths;
    }
    try (Stream<Path> walk = Files.walk(data)) {
      walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
          .forEach(p -> paths.add(data.relativize(p).toString().replace('\\', '/')));
    }
    return Set.copyOf(paths);
  }

  private Set<String> dataInputs() throws IOException {
    var paths = new TreeSet<String>(ReferenceJson::compareCodePoints);
    captureData(disk.resolve("data")).stream().map(p -> "data/" + p).filter(p -> !excludedInput(p)).forEach(paths::add);
    JsonNode lock = JSON.readTree(Files.readAllBytes(disk.resolve("ae.lock")));
    for (var library : lock.path("libraries").properties()) {
      String root = LIBRARIES + library.getValue().asString().substring("sha256:".length());
      captureData(disk.resolve(root).resolve("data")).stream().map(p -> "data/" + p)
          .filter(p -> !excludedData(p, false)).forEach(p -> paths.add(root + "/" + p));
    }
    return Set.copyOf(paths);
  }

  private static void remove(Path path) throws IOException {
    try (Stream<Path> walk = Files.walk(path)) {
      for (Path file : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(file);
      }
    }
  }

  private void fail(String file, String message) {
    findings.add(new Finding(path + "/" + file, 0, message));
  }
}
