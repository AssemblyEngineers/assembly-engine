package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.serve.Launcher;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// Runs each case of the survey fixtures against the server: what it lists, how it answers a start,
/// what a survey offers, and the site a client leaves once it accepts.
class SurveyJobsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path ROOT =
      Path.of(System.getProperty("assembly.fixtureRoot"), "survey-jobs");

  // Two boxes of one cell each, the first on the one block of the stored world that is not air.
  private static final String PARAMS =
      """
      {"assembly":"bay","component":"test.chain","survey":"copy","path":"bay/design.ae","settings":{"edge":"open"},
       "boxes":[{"min":[3,64,0],"max":[3,64,0]},{"min":[0,64,0],"max":[0,64,0]}]}
      """;

  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    try (var listed = Files.list(ROOT)) {
      return listed.filter(Files::isDirectory).sorted().toList().stream()
          .map(
              directory -> dynamicTest(directory.getFileName().toString(), () -> check(directory)));
    }
  }

  /// One case as it runs: the site, the server on it and what each step printed.
  private static final class Run implements AutoCloseable {
    private final StaleCase c;
    private final Path site;
    // What a server on the site starts with, and where it writes its errors.
    private final Path errors;
    private final List<String> actual = new ArrayList<>();
    private final List<String> jobs = new ArrayList<>();
    // What a job offered, which the same request has to offer again.
    private final Map<String, JsonNode> offered = new LinkedHashMap<>();
    // The servers that a `second` step leaves running behind the one that is asked.
    private final List<PendingSolveSession> beside = new ArrayList<>();
    private final AtomicReference<Process> worker = new AtomicReference<>();
    private PendingSolveSession session;
    private JsonNode result;
    // The tool session that the last `begin` opened.
    private String tool = "";
    // The files outside `.ae` as the case's own steps leave them, which nothing else changes.
    private Map<String, String> design;

    private Run(StaleCase c, Path site, Path errors) throws Exception {
      this.c = c;
      this.site = site;
      this.errors = errors;
      this.design = authored(site);
      this.session = serve();
    }

    private PendingSolveSession serve() throws Exception {
      var launcher = new ChildLauncher(site, StaleRun.inputs(site));
      var started =
          PendingSolveSession.recorded(
              site,
              errors,
              role -> {
                var child = launcher.start(role);
                if (role == Launcher.Role.WORKER) worker.set(child);
                return child;
              });
      started.status();
      return started;
    }

    @Override
    public void close() {
      session.close();
      beside.forEach(PendingSolveSession::close);
    }

    private void shutdown() throws Exception {
      session.shutdown();
      for (var other : beside) other.shutdown();
    }

    /// Performs one line of `run.txt`, if it is a step and not what an earlier step printed.
    private void step(String line) throws Exception {
      String[] words = line.split(" ", 2);
      String rest = words.length > 1 ? words[1] : "";
      switch (words[0]) {
        case "list", "start", "result", "accept", "plan" -> {}
        case "use", "write", "delete", "open", "cancel", "discard", "release" -> {}
        case "holding", "second", "begin", "close" -> {}
        default -> {
          return;
        }
      }
      actual.add(line);
      switch (words[0]) {
        case "list" -> list();
        case "start" -> start(rest);
        case "result" -> result(rest);
        case "accept" -> accept();
        case "plan" -> actual.addAll(plan(site));
        case "use" -> use(c, site, rest);
        case "write" -> write(rest.split(" ", -1));
        case "delete" -> delete(rest);
        case "open" -> open(rest.split(" ", -1));
        case "cancel", "discard" -> end(words[0], rest);
        case "holding" -> await(site.resolve(StaleCase.CONTROL).resolve("holding"));
        // A second server on the site, beside the first, which the steps after ask.
        case "second" -> {
          beside.add(session);
          session = serve();
        }
        case "begin" -> begin();
        case "close" ->
            session.request("ae/tool/cancel", JSON.createObjectNode().put("session", tool));
        default -> {
          // A survey that holds or waits says so, and goes on once the file is there.
          await(site.resolve(StaleCase.CONTROL).resolve("holding"));
          Files.createFile(site.resolve(StaleCase.CONTROL).resolve("release"));
        }
      }
    }

    private void list() throws Exception {
      JsonNode listed = valid("serve-jobs", session.request("ae/job/list"));
      for (JsonNode solver : listed.path("jobs")) {
        actual.add(
            "job " + solver.path("component").stringValue() + " " + solver.path("name").asString());
      }
      if (!listed.has("surveys")) actual.add("no surveys");
      for (JsonNode survey : listed.path("surveys")) {
        actual.add(
            "survey "
                + survey.path("component").stringValue()
                + " "
                + survey.path("name").stringValue());
        for (JsonNode setting : survey.path("settings")) actual.add("setting " + setting);
      }
    }

    /// Opens a session of the tool `copy` on the first element of the design.
    private void begin() throws Exception {
      var params =
          JSON.readTree(
              "{\"component\":\"test.chain\",\"tool\":\"copy\",\"target\":"
                  + "{\"path\":\"bay/design.ae\",\"start\":{\"line\":0,\"character\":0}}}");
      JsonNode reply = session.reply("ae/tool/begin", params);
      if (reply.has("error")) {
        actual.add(refusal(reply.path("error")));
        return;
      }
      tool = reply.path("result").path("session").stringValue();
      actual.add("begun");
    }

    /// The line of an error, with the ids that change from run to run replaced by what they name.
    private String refusal(JsonNode error) throws IOException {
      String line =
          "error "
              + error.path("code").asInt()
              + " "
              + error.path("message").stringValue()
              + (error.has("data") ? " " + error.path("data") : "");
      for (int index = 0; index < jobs.size(); index++) {
        line = line.replace(jobs.get(index), "<job " + (index + 1) + ">");
      }
      if (!tool.isEmpty()) line = line.replace(tool, "<session>");
      String library = library();
      line = line.replace("\"path\":\"bay/", "\"path\":\"").replace("assembly.ae", "site.ae");
      return library.isEmpty() ? line : line.replace(library, "@library");
    }

    /// The directory of the site's locked library, relative to the site, or nothing.
    private String library() throws IOException {
      Path libraries = site.resolve(".ae-world/libraries");
      if (!Files.isDirectory(libraries)) return "";
      try (var listed = Files.list(libraries)) {
        return ".ae-world/libraries/" + listed.findFirst().orElseThrow().getFileName();
      }
    }

    /// Starts a survey with the parameters of every case, changed by the members of the line, where
    /// a null member is left out and `@library` stands for the directory of the locked library.
    private void start(String changes) throws Exception {
      var params = (ObjectNode) JSON.readTree(PARAMS);
      if (!changes.isEmpty()) {
        for (var change :
            JSON.readTree(changes.replace("@library", library()).replace("site.ae", "assembly.ae"))
                .properties()) {
          if (change.getValue().isNull()) {
            params.remove(change.getKey());
          } else {
            params.set(change.getKey(), change.getValue());
          }
        }
      }
      if (params.has("path")
          && !params.path("path").asString().startsWith(".")
          && !params.path("path").asString().startsWith("bay/")) {
        params.put("path", "bay/" + params.path("path").asString());
      }
      JsonNode reply = session.reply("ae/job/start", params);
      if (reply.has("error")) {
        actual.add(refusal(reply.path("error")));
        return;
      }
      valid("serve-survey-params", params);
      String directory = valid("serve-job", reply.path("result")).path("directory").stringValue();
      String job = directory.substring(".ae-world/jobs/".length(), directory.length() - 1);
      if (!jobs.contains(job)) jobs.add(job);
      actual.add("started " + (jobs.indexOf(job) + 1));
    }

    private ObjectNode named(String number) {
      int index = number.isEmpty() ? jobs.size() - 1 : Integer.parseInt(number) - 1;
      return JSON.createObjectNode().put("job", jobs.get(index));
    }

    private void end(String method, String number) throws Exception {
      // A cancel of a survey that has not begun to wait would find it before its first step.
      if (method.equals("cancel")) await(site.resolve(StaleCase.CONTROL).resolve("holding"));
      session.request("ae/job/" + method, named(number));
    }

    private void result(String number) throws Exception {
      int id = session.send("ae/job/result", named(number));
      JsonNode reply = session.reply(id);
      assertEquals(design, authored(site), "a survey writes nothing outside .ae");
      if (reply.has("error")) {
        actual.add("error " + reply.path("error").path("message").stringValue());
        return;
      }
      result = valid("serve-job", reply.path("result"));
      // The progress of a job reaches the client before the reply to its result.
      for (JsonNode notification : session.taken("ae/job/progress")) {
        JsonNode progress = valid("serve-job", notification.path("params"));
        actual.add(
            "progress " + progress.path("done").asInt() + " " + progress.path("total").asInt());
      }
      actual.add("outcome " + result.path("outcome").stringValue());
      String summary = result.path("report").path("summary").stringValue();
      if (!summary.isEmpty()) actual.add("summary " + summary);
      for (JsonNode stop : result.path("report").path("stops")) {
        String subject = stop.has("subject") ? " " + stop.path("subject") : "";
        if (stop.has("subject")) {
          assertTrue(stop.path("subject").path("element").asString().startsWith("bay."), subject);
          subject = subject.replace("\"element\":\"bay.", "\"element\":\"");
        }
        actual.add("stop " + stop.path("reason").stringValue() + " " + stop.path("box") + subject);
      }
      String job = result.path("job").stringValue();
      for (JsonNode file : result.path("files")) {
        if (file.asString().equals(".ae-world/jobs/" + job + "/survey.json")) continue;
        actual.add(
            "file " + file.stringValue().substring((".ae-world/jobs/" + job + "/").length()));
      }
      describe();
    }

    private void describe() {
      for (JsonNode change : result.path("edit").path("documentChanges")) {
        String kind = change.path("kind").stringValue();
        if (kind.equals("surveyGuard")) continue;
        boolean data = kind.equals("dataFile");
        String path = relative(change.path(data ? "newUri" : "uri").stringValue());
        String made = !data && change.path("fingerprint").isNull() ? " create" : "";
        actual.add("change " + kind + " " + path + made);
      }
      JsonNode refused = result.path("refused");
      if (!refused.isMissingNode()) actual.add("refused " + refused.path("reason").stringValue());
      if (!result.path("edit").isNull()) {
        var changes = result.path("edit").path("documentChanges");
        var guard = changes.get(changes.size() - 1);
        assertEquals("surveyGuard", guard.path("kind").asString());
        assertEquals(result.path("job"), guard.path("job"));
        assertEquals(1, guard.path("version").asInt());
        assertEquals(4, guard.size());
        var held = offered.putIfAbsent(result.path("job").stringValue(), result.path("edit"));
        if (held != null) assertEquals(held, result.path("edit"), "the same offer again");
      }
    }

    private String relative(String uri) {
      Path file = Path.of(URI.create(uri)).toAbsolutePath();
      return site.resolve("bay").relativize(file).toString().replace('\\', '/');
    }

    /// Accepts the last result. An accepted site has the files of the case's `after` directory,
    /// goes back with one undo, and a refused offer leaves the site as it was.
    private void accept() throws IOException {
      var before = authored(site);
      var refusal = SurveyAcceptance.refusal(result);
      checkOffer(site, result, JSON.createObjectNode(), refusal.isEmpty());
      if (refusal.isPresent()) {
        assertEquals(before, authored(site));
        // The line does not begin with a step's word, so that reading the case runs nothing for it.
        actual.add("client refused " + refusal.orElseThrow());
        return;
      }
      var undo = SurveyAcceptance.commit(result);
      Path after = c.directory().resolve("after");
      try (var walk = Files.walk(after)) {
        for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
          String path = after.relativize(file).toString();
          assertEquals(
              Files.readString(file, StandardCharsets.UTF_8),
              Files.readString(site.resolve("bay").resolve(path), StandardCharsets.UTF_8),
              path);
        }
      }
      var accepted = authored(site);
      undo.run(site);
      assertEquals(before, authored(site));
      SurveyAcceptance.commit(result);
      assertEquals(accepted, authored(site));
      design = accepted;
    }

    /// Writes a file of the case into the site.
    private void write(String[] words) throws IOException {
      Path target = site.resolve("bay").resolve(words[0]);
      Files.createDirectories(target.getParent());
      Files.copy(
          c.directory().resolve(words[1]),
          target,
          java.nio.file.StandardCopyOption.REPLACE_EXISTING);
      design = authored(site);
    }

    private void delete(String path) throws IOException {
      Files.delete(
          path.startsWith(".ae/") ? site.resolve(path) : site.resolve("bay").resolve(path));
      design = authored(site);
    }

    /// Opens a document with the text of a file of the case, and waits for the server to take it.
    private void open(String[] words) throws Exception {
      var open = JSON.createObjectNode();
      open.putObject("textDocument")
          .put("uri", site.resolve("bay").resolve(words[0]).toUri().toString())
          .put("languageId", "ae")
          .put("version", 1)
          .put("text", Files.readString(c.directory().resolve(words[1])));
      session.notify("textDocument/didOpen", open);
      session.status();
    }
  }

  private void check(Path directory) throws Exception {
    var c = StaleCase.read(directory);
    Path site = site(c, temp.resolve(c.name()));
    try (var run = new Run(c, site, temp.resolve(c.name() + ".stderr"))) {
      for (String line : c.run()) run.step(line);
      assertEquals(c.run(), run.actual);
      run.shutdown();
    }
  }

  @Test
  void checksTheOriginalSurveyAfterTheWorkerStops() throws Exception {
    var c = StaleCase.read(ROOT.resolve("accepted"));
    var root = site(c, temp.resolve("guard"));
    try (var run = new Run(c, root, temp.resolve("guard.stderr"))) {
      run.start("");
      run.result("");
      var offer = run.result;
      run.worker.get().destroyForcibly();
      run.session.workerStopped();
      run.result("");
      assertEquals(offer, run.result);
      checkOriginalSurvey(root, offer);
      run.shutdown();
    }
  }

  private static void checkOriginalSurvey(Path root, JsonNode offer) throws IOException {
    var open = JSON.createObjectNode();
    checkOffer(root, offer, open, true);
    var original = StaleRun.inputs(root).snapshot().orElseThrow().digits();
    var snapshot = root.resolve(".ae-world/snapshots/" + original + ".json");
    var newer = (ObjectNode) JSON.readTree(Files.readString(snapshot));
    newer.put("tick", newer.path("tick").asLong() + 1);
    StaleCase.replaceStored(root, newer.toString());
    var selected = SolveGuardConformanceTest.selectors(root);
    var event = SolveGuardConformanceTest.review(root, List.of(offer), open, true, selected);
    assertEquals("approved", event.path("event").asString());
    Files.writeString(root.resolve("bay/settings.ae"), "settings labels { size = 3 }\n");
    checkOffer(root, offer, open, true);
    var header = root.resolve("bay/assembly.ae");
    var bytes = Files.readAllBytes(header);
    Files.writeString(header, Files.readString(header).replace("15, 79, 15", "16, 79, 15"));
    checkOffer(root, offer, open, false);
    Files.write(header, bytes);
    checkOffer(root, offer, open, true);
    open.putObject("bay/assembly.ae")
        .put("version", 1)
        .put("text", Files.readString(header).replace("15, 79, 15", "16, 79, 15"));
    checkOffer(root, offer, open, false);
    open.remove("bay/assembly.ae");
    open.putObject("bay/extra.ae").put("version", 1).put("text", "");
    checkOffer(root, offer, open, false);
    open.remove("bay/extra.ae");
    checkGuardChanges(root, offer, open);
    var evidence =
        root.resolve(".ae-world/jobs").resolve(offer.path("job").asString()).resolve("survey.json");
    var saved = Files.readAllBytes(evidence);
    Files.writeString(evidence, "{}");
    checkOffer(root, offer, open, false);
    Files.write(evidence, saved);
    checkOffer(root, offer, open, true);
    var staged = Path.of(URI.create(offer.at("/edit/documentChanges/0/oldUri").asString()));
    Files.writeString(staged, "changed");
    checkOffer(root, offer, open, false);
  }

  private static void checkGuardChanges(Path root, JsonNode offer, JsonNode open)
      throws IOException {
    for (var fault : SolveGuardConformanceTest.row("guard").path("faults")) {
      var changed = offer.deepCopy();
      var changes = (ArrayNode) changed.path("edit").path("documentChanges");
      var last = (ObjectNode) changes.get(changes.size() - 1);
      switch (fault.asString()) {
        case "remove" -> changes.remove(changes.size() - 1);
        case "duplicate" -> changes.add(last);
        case "move to front" -> {
          changes.remove(changes.size() - 1);
          changes.insert(0, last);
        }
        case "change version" -> last.put("version", 2);
        case "change kind" -> last.put("kind", "unknown");
        case "wrong job" -> last.put("job", "0".repeat(64));
        case "wrong fingerprint" -> last.put("fingerprint", "sha256:" + "0".repeat(64));
        case "extra field" -> last.put("extra", true);
        default -> throw new AssertionError(fault.asString());
      }
      checkOffer(root, changed, open, false);
    }
    var changed = offer.deepCopy();
    var changes = (ArrayNode) changed.path("edit").path("documentChanges");
    ((ObjectNode) changes.get(0)).put("newUri", root.resolve("world.ae").toUri().toString());
    checkOffer(root, changed, open, false);
    changes.insert(1, changes.get(0));
    checkOffer(root, changed, open, false);
    var mixed =
        SolveGuardConformanceTest.review(root, List.of(offer, offer), open, false, List.of());
    assertEquals("refused", mixed.path("event").asString());
  }

  @Test
  void rechecksNewDesignPathsAgainstDiskAndOpenDocuments() throws Exception {
    var c = StaleCase.read(ROOT.resolve("accepted"));
    var root = site(c, temp.resolve("creation"));
    try (var run = new Run(c, root, temp.resolve("creation.stderr"))) {
      run.start("{\"path\":\"bay/add/new.ae\"}");
      run.result("");
      var offer = run.result;
      var open = JSON.createObjectNode();
      checkOffer(root, offer, open, true);
      var parent = root.resolve("bay/add");
      Files.writeString(parent, "blocked");
      checkOffer(root, offer, open, false);
      Files.delete(parent);
      Files.createDirectory(parent);
      var alias = parent.resolve("New.ae");
      Files.writeString(alias, "");
      checkOffer(root, offer, open, false);
      Files.delete(alias);
      open.putObject("bay/add/New.ae").put("version", 1).put("text", "");
      checkOffer(root, offer, open, false);
      open.remove("bay/add/New.ae");
      checkOffer(root, offer, open, true);
      run.shutdown();
    }
  }

  @Test
  void reportsTouchedSyntaxBeforeANewDesignConflict() throws Exception {
    var c = StaleCase.read(ROOT.resolve("accepted"));
    var root = site(c, temp.resolve("syntax"));
    try (var run = new Run(c, root, temp.resolve("syntax.stderr"))) {
      run.start("");
      run.result("");
      assertTrue(run.result.path("edit").has("documentChanges"));
      run.write(new String[] {"extra.ae", "after/extra.ae"});
      run.result("");
      assertEquals("content_modified", run.result.at("/refused/reason").asString());
      run.open(new String[] {"design.ae", "changes/broken.ae"});
      run.result("");
      assertEquals("syntax", run.result.at("/refused/reason").asString());
      run.shutdown();
    }
  }

  @Test
  void checksTouchedBuffersAndAllowsAnUnrelatedEdit() throws Exception {
    var c = StaleCase.read(ROOT.resolve("changed"));
    var root = site(c, temp.resolve("open"));
    var open = JSON.createObjectNode();
    open.putObject("bay/design.ae")
        .put("version", 1)
        .put("text", Files.readString(c.directory().resolve("changes/first.ae")));
    try (var run = new Run(c, root, temp.resolve("open.stderr"))) {
      run.open(new String[] {"design.ae", "changes/first.ae"});
      run.start("");
      run.result("");
      var offer = run.result;
      checkOffer(root, offer, open, true);
      Files.writeString(root.resolve("bay/other.ae"), "changed");
      checkOffer(root, offer, open, true);
      ((ObjectNode) open.path("bay/design.ae")).put("version", 2);
      checkOffer(root, offer, open, false);
      ((ObjectNode) open.path("bay/design.ae")).put("version", 1).put("text", "changed");
      checkOffer(root, offer, open, false);
      run.shutdown();
    }
  }

  private static void checkOffer(Path site, JsonNode offer, JsonNode open, boolean approved)
      throws IOException {
    var event = SolveGuardConformanceTest.review(site, List.of(offer), open, approved, List.of());
    assertEquals(approved ? "approved" : "refused", event.path("event").asString());
    if (approved) {
      var changes = offer.path("edit").path("documentChanges");
      assertEquals(changes.get(changes.size() - 1).path("fingerprint"), event.path("fingerprint"));
    } else {
      assertTrue(event.path("reason").asString().contains("survey"), event::toString);
    }
  }

  /// A case's site with its other files and what its survey proposes.
  private Path site(StaleCase c, Path root) throws Exception {
    // The data files are there before the compile that checks what the case says is pending.
    copy(c.directory().resolve("data"), root.resolve("bay/data"));
    Path site = SolveStaleConformanceTest.prepare(temp, c, root);
    copy(c.directory().resolve("designs"), site.resolve("bay"));
    copy(c.directory().resolve("proposed"), site.resolve(StaleCase.CONTROL).resolve("proposed"));
    use(c, site, "survey.txt");
    return site;
  }

  private static void use(StaleCase c, Path site, String file) throws IOException {
    Path chosen = c.directory().resolve(file);
    if (!Files.exists(chosen)) return;
    Files.copy(
        chosen,
        site.resolve(StaleCase.CONTROL).resolve("survey"),
        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
  }

  private static void copy(Path from, Path to) throws IOException {
    if (!Files.isDirectory(from)) return;
    try (var walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
        Path target = to.resolve(from.relativize(file).toString());
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }

  /// The files a person's design lives in, by path and content.
  private static Map<String, String> authored(Path site) throws IOException {
    var files = new TreeMap<String, String>(SolveStaleConformanceTest.entries(site));
    files.keySet().removeIf(path -> path.startsWith(".ae"));
    return files;
  }

  private static void await(Path file) throws InterruptedException {
    for (int attempt = 0; attempt < 6000 && !Files.exists(file); attempt++) Thread.sleep(10);
    assertTrue(Files.exists(file), () -> "nothing wrote " + file);
  }

  private static JsonNode valid(String contract, JsonNode value) throws IOException {
    String name = contract + ".schema.json";
    String address = "https://assembly.invalid/schemas/" + name;
    String schema = Files.readString(Path.of("..", "..", "contracts", "schemas", name));
    var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            b -> b.schemas(Map.of(address, schema)).schemaRegistryConfig(config));
    var loaded = registry.getSchema(SchemaLocation.of(address));
    loaded.initializeValidators();
    assertTrue(loaded.validate(value).isEmpty(), value::toString);
    return value;
  }

  /// The compile's pending and error findings.
  private static List<String> plan(Path site) throws Exception {
    var lines = new ArrayList<String>();
    var inputs = StaleRun.inputs(site);
    for (var diagnostic : StaleRun.compile(site, inputs).result().findings()) {
      if (diagnostic.standing() == Finding.Standing.WARNING) continue;
      var finding = diagnostic.finding();
      lines.add(
          finding.code().text()
              + " "
              + finding.cause().text()
              + (finding instanceof Finding.Named named
                  ? " " + named.name().replace("bay.", "")
                  : "")
              + " "
              + diagnostic.standing().name().toLowerCase(Locale.ROOT));
    }
    lines.sort(CodePointOrder.INSTANCE);
    return lines;
  }
}
