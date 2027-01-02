package org.assemblyengine.cli;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.lsp.LspProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercise the public leaves, not help or argument errors. Each case starts from a fresh copy of
/// the same activated world. A report row records the observed path, not a promise about other
/// inputs. A refusal before initialization cannot establish what any request handler does.
@Timeout(120)
class SharedWorldCoverageConformanceTest {
  private static final Path ENGINE = Path.of(System.getProperty("assembly.engineDir"));
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String ADD =
      "world add-assembly --assembly loft --dimension minecraft:overworld"
          + " --min 0,64,0 --max 15,79,15";
  private static final String DROP = "world drop-protections --assembly loft --preview";
  private static final String SERVER = " --servers servers.json --server sandbox";
  private static final String RECEIPT = "r-000000000001";
  private static final String STARTUP =
      ".ae-world/format.json This command doesn't work yet in a world with several assemblies. "
          + "Run ae world inspect to see the assemblies.";
  private static final Pattern NEXT =
      Pattern.compile(
          "\\bae (?:world (?:inspect|settle|convert)|plan|solve|apply|rollback|fetch"
              + " (?:snapshot|registry)|check|index (?:verify|accept-drift)|fmt|fix)\\b"
              + "|Choose a different folder");
  private static final Chunk CHUNK = new Chunk("minecraft:overworld", 0, 0);
  private final Map<String, String> rows = new TreeMap<>();
  @TempDir Path temporary;
  private Path root;
  private Path original;
  private String snapshot;
  private String registry;
  private String applied;
  private String plan;
  private JsonNode offer;

  @Test
  void everyCommandAndServeRequestOnAnActivatedPair() throws IOException {
    root = temporary.resolve("case").toAbsolutePath();
    original = temporary.resolve("original");
    activate();
    checkPublicBoundary();
    var commands = commands();
    assertEquals(leaves(new Ae().commandLine()), commands.keySet());
    for (var entry : new TreeMap<>(commands).entrySet()) {
      reset();
      run(entry.getKey(), entry.getValue());
    }
    for (String words : List.of(ADD.replace("loft", "deck") + " --preview", DROP)) {
      reset();
      record(
          "private " + words.substring(0, words.indexOf(" --")), execute(words, new byte[0], true));
    }
    reset();
    CaseFiles.delete(root.resolve("bay"));
    recordSuccess(
        "private world drop-protections (absent assembly)",
        execute("--json " + DROP.replace("loft", "bay"), new byte[0], true));
    reset();
    buildAndUndoLoft();
    var drift = new SharedDriftRows(new BuilderSite(root), snapshot, this::record);
    reset();
    drift.distinctCells();
    reset();
    drift.sharedCell();
    checkPendingSettlement();
    var report = ENGINE.resolve("cli/build/reports/shared-world-coverage.tsv");
    Files.createDirectories(report.getParent());
    Files.writeString(
        report, "entry\tresult\tevidence\n" + String.join("\n", rows.values()) + "\n");
    assertEquals(
        commands.size() + 12, rows.keySet().stream().filter(s -> !s.startsWith("serve ")).count());
  }

  private void buildAndUndoLoft() throws IOException {
    var site = new BuilderSite(root);
    Files.writeString(
        root.resolve("loft/design.ae"),
        "cells tile { box = { min = [8,64,0] max = [8,64,0] } block = \"minecraft:stone\" }\n");
    var bay = bayRecords(site);
    String words = "--json plan --assembly loft" + selectors();
    String id = plannedId("plan (loft)", execute(words, new byte[0], false));
    assertFalse(id.isBlank());
    var claims = root.resolve(".ae-world/plans/" + id + "/claims.json");
    assertEquals("loft", JSON.readTree(Files.readString(claims)).path("assembly").asString());
    assertEquals(bay, bayRecords(site));
    assertEquals(id, plannedId("batch (loft)", batch(List.of(words.split(" ")))));
    assertEquals(bay, bayRecords(site));

    String receipt = transact(site, "apply", id, id, 2, "air", "stone");
    assertEquals(bay, bayRecords(site));
    assertTrue(loftOwned());
    transact(site, "rollback", receipt, id, 3, "stone", "air");
    assertEquals(bay, bayRecords(site));
    assertFalse(loftOwned());
  }

  /// Evidence of bay's original block, compared after every operation on loft.
  private record BayRecords(IndexRecord owner, JsonNode claim, String receipt) {}

  private BayRecords bayRecords(BuilderSite site) throws IOException {
    var index = index();
    var records = index.records(CHUNK).stream().filter(record -> record.x() == 0).toList();
    assertEquals(1, records.size());
    var owner = records.getFirst();
    assertTrue(owner.isLive());
    assertEquals(index.manifest().elements().get("bay.base"), Integer.valueOf(owner.element()));
    var chunk = root.resolve(".ae-world/ownership").resolve(CHUNK.claimsPath());
    var claim = JSON.readTree(Files.readString(chunk)).path("rows").get(0);
    assertEquals(JSON.readTree("[0,64,0]"), claim.path("at"));
    return new BayRecords(owner, claim, Files.readString(site.receipt(1)));
  }

  private boolean loftOwned() throws IOException {
    var index = index();
    var owners = index.elementIds(List.of("loft.tile"));
    return index.records(CHUNK).stream()
        .anyMatch(
            record -> record.x() == 8 && record.isLive() && owners.contains(record.element()));
  }

  private IndexView index() throws IOException {
    var inventory = IndexReader.inventory(WorldLayout.discoverAssembly(root, "bay"));
    return ((Reading.Accepted<IndexReader.Inventory>) inventory).value().index();
  }

  private String transact(
      BuilderSite site,
      String command,
      String argument,
      String id,
      long number,
      String from,
      String to)
      throws IOException {
    try (var mod = site.mod()) {
      script(mod, id, number);
      recordSuccess(command + " (loft)", site.against(command, argument));
      assertEquals(
          1, mod.requests().stream().filter(r -> r.startsWith("POST /v1/transactions ")).count());
    }
    var file = site.receipt(number);
    var receipt = JSON.readTree(Files.readString(file));
    assertEquals("done", receipt.path("state").asString());
    assertEquals("loft", receipt.path("assembly").asString());
    assertEquals(id, receipt.path("plan_id").asString());
    assertTrue(receipt.has("claims"));
    if (command.equals("rollback")) assertEquals(argument, receipt.path("rolls_back").asString());
    var units = JSON.readTree(Files.readString(file.resolveSibling("request.json"))).path("units");
    assertEquals(1, units.size());
    assertEquals(1, units.get(0).size());
    var cell = units.get(0).get(0);
    assertEquals(JSON.readTree("[8,64,0]"), cell.path("at"));
    assertEquals("minecraft:" + from, cell.path("expect").path("block").asString());
    assertEquals("minecraft:" + to, cell.path("write").path("block").asString());
    return receipt.path("receipt_id").asString();
  }

  private String plannedId(String name, CaseFiles.Run result) {
    recordSuccess(name, result);
    return JSON.readTree(result.out().lines().toList().getLast()).path("plan_id").asString();
  }

  private void recordSuccess(String name, CaseFiles.Run result) {
    assertEquals(0, result.status(), result::printed);
    record(name, result);
  }

  private void checkPendingSettlement() throws IOException {
    reset();
    // The separate refusal cases need an unsolved sibling. This receipt needs a valid plan.
    Files.delete(root.resolve("loft/design.ae"));
    var site = new BuilderSite(root);
    Files.writeString(
        root.resolve("bay/extra.ae"),
        "cells extra { box = { min = [1,64,0] max = [1,64,0] } block = \"minecraft:stone\" }\n");
    var next = site.planned(snapshot);
    try (var mod = site.mod()) {
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200, Files.readString(root.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
      mod.on("POST /v1/transactions", ScriptedMod.Reply.disconnect());
      var lost = site.against("apply", next);
      assertTrue(lost.status() != 0, lost::printed);
      var receipt = site.receipt(2);
      var prepared = JSON.readTree(Files.readString(receipt));
      assertEquals("prepared", prepared.path("state").asString());
      assertEquals(next, prepared.path("plan_id").asString());
      var before = CaseFiles.read(root);
      checkCompetingSettlement(receipt);

      var done = BuilderSite.done(next, 2, prepared.path("request").asString(), 1);
      var lookup = "GET /v1/transactions/" + JSON.readTree(done).path("id").asString();
      mod.on(lookup, new ScriptedMod.Reply(200, done));
      var requests = mod.requests().size();
      var settled = execute("world settle", new byte[0], false);
      assertEquals(new CaseFiles.Run(0, "World settled.\n", ""), settled);
      var recovery = mod.requests().stream().skip(requests).toList();
      assertEquals(
          1, recovery.stream().filter(request -> request.startsWith(lookup + " ")).count());
      assertTrue(recovery.stream().allMatch(request -> request.startsWith("GET ")));
      var completed = JSON.readTree(Files.readString(receipt));
      assertEquals("done", completed.path("state").asString());
      assertEquals(JSON.readTree(done), completed.path("result"));
      assertEquals(2, site.receipts());
      var after = CaseFiles.read(root);
      checkRecoveredFiles(before, after, completed);
      row(
          "world settle (pending apply)",
          "works",
          "World settled. Recovered r-000000000002 and updated ownership.");
    }
  }

  private static void checkRecoveredFiles(
      Map<String, byte[]> before, Map<String, byte[]> after, JsonNode completed) {
    var ownership = ".ae-world/ownership/";
    var manifest = ownership + "manifest.json";
    var installed = Fingerprint.of(after.get(manifest));
    assertEquals(installed.text(), completed.path("index").path("after").asString());
    assertFalse(installed.equals(Fingerprint.of(before.get(manifest))));
    assertTrue(after.containsKey(ownership + "heads/r-000000000002.json"));
    for (var suffix : List.of(".own", ".claims.json")) {
      assertTrue(
          after.keySet().stream()
              .filter(path -> path.startsWith(ownership) && path.endsWith(suffix))
              .anyMatch(path -> !Arrays.equals(before.get(path), after.get(path))),
          suffix);
    }
    for (var files : List.of(before, after)) {
      files.remove(".ae-world/history/entries/r-000000000002/receipt.json");
      files.keySet().removeIf(path -> path.startsWith(ownership));
    }
    CaseFiles.assertSameFiles(before, after);
  }

  private void checkCompetingSettlement(Path receipt) throws IOException {
    var marker = root.resolve(".ae-world/.protection-shares-pending");
    Files.writeString(marker, "{}");
    var before = CaseFiles.read(root);
    var refused = execute("world settle", new byte[0], false);
    assertEquals(1, refused.status(), refused::printed);
    assertTrue(refused.printed().contains("AE4407"), refused::printed);
    assertTrue(refused.printed().contains("Another operation is pending"), refused::printed);
    var path = root.relativize(receipt).toString().replace('\\', '/');
    assertTrue(refused.printed().contains(path), refused::printed);
    assertTrue(refused.printed().contains("ae world settle"), refused::printed);
    CaseFiles.assertSameFiles(before, CaseFiles.read(root));
    record("world settle (competing publication)", refused);
    Files.delete(marker);
  }

  private void activate() throws IOException {
    var site = BuilderSite.installWorld(root);
    root = site.root();
    registry = site.registry();
    site.design(
        "cells base { box = { min = [0,64,0] max = [0,64,0] } block = \"minecraft:stone\" }");
    applied = site.build(site.snapshot(List.of()));
    snapshot =
        site.laterSnapshot(List.of(new BuilderSite.Placed(0, 64, 0, "minecraft:stone", Map.of())));
    var preview = execute(ADD + " --preview --json", new byte[0], true);
    assertEquals(0, preview.status(), preview::printed);
    var next = JSON.readTree(preview.out()).path("next").asString();
    assertTrue(next.startsWith("ae " + ADD + " --confirm "), next);
    var added = execute(next.substring(3), new byte[0], true);
    assertEquals(0, added.status(), added::printed);
    for (String assembly : List.of("bay", "loft")) {
      var view = WorldLayout.discoverAssembly(root, assembly);
      assertEquals(assembly, view.assembly());
      assertTrue(view.features().contains(WorldFormat.SHARED_CLAIMS));
    }
    plan = site.planned(snapshot);
    Files.writeString(
        root.resolve("loft/design.ae"), "stamp a { box = { min = [4,64,0] max = [7,64,0] } }\n");
    var solved = execute(solve(), new byte[0], false);
    assertEquals(0, solved.status(), solved::printed);
    offer = JSON.readTree(solved.out().lines().toList().getLast()).path("result");
    assertEquals("done", offer.path("outcome").asString(), solved::printed);
    Files.copy(FIXTURES.resolve("renders/inputs/assets.zip"), root.resolve("assets.zip"));
    Files.copy(
        FIXTURES.resolve("field-names/names.aekit"),
        Files.createDirectories(root.resolve("bay/data")).resolve("names.aekit"));
    Files.write(
        root.resolve("component.jar"),
        FieldNamesCompatibilityConformanceTest.component("Entry", "0.5.32"));
    AssetsBuildInputs.lay(
        FIXTURES.resolve("assets-build/base/inputs"), root.resolve("absent"), root);
    CaseFiles.copy(root, original);
  }

  private String selectors() {
    return " --snapshot " + snapshot + " --registry " + registry;
  }

  private String solve() {
    return "--json solve loft.a --component fixture.builders --solver whole" + selectors();
  }

  private void reset() throws IOException {
    CaseFiles.delete(root);
    CaseFiles.copy(original, root);
  }

  private void checkPublicBoundary() {
    for (String words :
        List.of(
            "world --help",
            "--help",
            "world",
            "world add-assembl",
            "world drop-protection",
            "--json world add-assembl",
            "--json world drop-protection")) {
      var result = CaseFiles.run(List.of(words.split(" ")), root);
      assertFalse(result.printed().contains("add-assembly"), result::printed);
      assertFalse(result.printed().contains("drop-protections"), result::printed);
    }
    for (String words : List.of(ADD + " --preview", DROP)) {
      var result = CaseFiles.run(List.of(("--json " + words).split(" ")), root);
      assertEquals(2, result.status(), result::printed);
      assertTrue(result.printed().contains("unknown_command"), result::printed);
    }
  }

  private static Set<String> leaves(CommandLine line) {
    var names = new TreeSet<String>();
    if (line.getSubcommands().isEmpty()) {
      names.add(line.getCommandSpec().qualifiedName().substring(3));
    }
    for (var child : line.getSubcommands().values()) names.addAll(leaves(child));
    return names;
  }

  private Map<String, String> commands() {
    String selected = " --snapshot " + snapshot;
    return Map.ofEntries(
        Map.entry(
            "world create",
            "world create new --assembly bay --dimension minecraft:overworld"
                + " --min 0,64,0 --max 15,79,15"),
        Map.entry("world inspect", "world inspect --json"),
        Map.entry("world settle", "world settle"),
        Map.entry("world convert", "world convert --assembly bay --preview"),
        Map.entry("world undo-conversion", "world undo-conversion --preview"),
        Map.entry("world recover", "world recover"),
        Map.entry("component add", "component add --file component.jar"),
        Map.entry("component remove", "component remove fixture.builders"),
        Map.entry("info", "info" + SERVER),
        Map.entry("fetch registry", "fetch registry" + SERVER),
        Map.entry(
            "fetch snapshot",
            "fetch snapshot"
                + SERVER
                + " --dimension minecraft:overworld --cx 0 --cz 0 --count-x 1 --count-z 1"),
        Map.entry("query", "query" + selected + " --min 0,64,0 --max 0,64,0"),
        Map.entry("fmt", "fmt"),
        Map.entry("fix", "fix"),
        Map.entry("kit heights", "kit heights bay/data/names.aekit"),
        Map.entry("solve", solve()),
        Map.entry("explain", "explain AE4401"),
        Map.entry("plan", "plan --assembly bay" + selectors()),
        Map.entry("assets build", "assets build --game 1.20.1 --client client.jar --out built.zip"),
        Map.entry("render", "render " + plan + " --assets assets.zip --view top --image after"),
        Map.entry(
            "receipt note",
            "receipt note "
                + plan
                + " --by reader --render .ae-world/plans/"
                + plan
                + "/renders/top.after.png"),
        Map.entry("apply", "apply " + plan + SERVER + " --dry-run"),
        Map.entry("check", "--json check " + RECEIPT + selected),
        Map.entry("rollback", "rollback " + RECEIPT + SERVER),
        Map.entry("index verify", "index verify"),
        Map.entry("index diff", "index diff" + selected),
        Map.entry("index accept-drift", "index accept-drift" + selected),
        Map.entry("prune snapshots", "prune snapshots --dry-run"),
        Map.entry("prune scene", "prune scene --dry-run"),
        Map.entry("update", "update --notice off"),
        Map.entry("batch", "batch"),
        Map.entry("lsp", "lsp" + selectors()),
        Map.entry("serve", "serve" + selectors()),
        Map.entry("check-solve", "check-solve" + selectors()));
  }

  private void script(ScriptedMod mod, String id, long number) throws IOException {
    mod.on(
        "GET /v1/snapshot",
        new ScriptedMod.Reply(
            200, Files.readString(root.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
    mod.on(
        "POST /v1/transactions",
        new ScriptedMod.Reply(202, BuilderSite.done(id, number, ScriptedMod.LAST_POSTED, 1)));
  }

  private void run(String name, String words) throws IOException {
    var invocation =
        assertInstanceOf(Invocation.Run.class, Invocation.parse(List.of(words.split(" "))), words);
    assertEquals("ae " + name, invocation.name());
    try (var mod = new BuilderSite(root).mod()) {
      script(mod, applied, 2);
      switch (name) {
        case "lsp", "serve" -> server(name, words);
        case "batch" ->
            record("batch", batch(List.of(("plan --assembly bay" + selectors()).split(" "))));
        case "check" -> checkBuild(words);
        case "index accept-drift" -> {
          var result = execute(words, new byte[0], false);
          assertEquals(1, result.status(), result::printed);
          for (String assembly : List.of("bay", "loft")) {
            String choice =
                "ae index accept-drift --assembly " + assembly + " --snapshot " + snapshot;
            assertTrue(result.printed().lines().anyMatch(choice::equals), result::printed);
          }
          record(name, result);
        }
        case "check-solve" -> {
          var review = JSON.createObjectNode();
          review.putObject("open");
          review.putArray("offers").add(offer);
          record(name, execute(words, JSON.writeValueAsBytes(review), false));
        }
        case "update" -> {
          var command = (UpdateCommand) invocation.command();
          var home = Files.createDirectory(temporary.resolve("home"));
          command.in(
              new UpdateCommand.Surroundings(
                  InstalledCopy.Other::new,
                  new ReleaseNumber(1, 0, 0),
                  Optional.empty(),
                  false,
                  Optional.of(new UserFolders(home, home))));
          record(name, execute(invocation, new ByteArrayInputStream(new byte[0])));
        }
        case "world settle" -> {
          var before = CaseFiles.read(root);
          var idle = execute(words, new byte[0], false);
          assertEquals(new CaseFiles.Run(0, "Nothing to do.\n", ""), idle);
          CaseFiles.assertSameFiles(before, CaseFiles.read(root));
          row(name, "works", idle.out());
        }
        default -> record(name, execute(words, new byte[0], false));
      }
    }
  }

  private void checkBuild(String words) throws IOException {
    var result = execute(words, new byte[0], false);
    assertEquals(0, result.status(), result::printed);
    var verdict = JSON.readTree(result.out().lines().toList().getLast());
    assertEquals("landed", verdict.path("verdict").asString(), result::printed);
    assertEquals("bay", verdict.path("assembly").asString(), result::printed);
    record("check", result);
  }

  private CaseFiles.Run batch(List<String> arguments) throws IOException {
    // Closing the input cancels the session. Keep the pipe open until the reply arrives.
    try (var session = new BatchConformanceTest.Batch(temporary)) {
      session.request("one", root, arguments);
      var reply = session.reply();
      assertEquals("one", reply.path("id").asString(), reply::toString);
      assertTrue(reply.has("status"), reply::toString);
      return new CaseFiles.Run(
          reply.path("status").asInt(),
          reply.path("stdout").asString(),
          reply.path("stderr").asString());
    }
  }

  private void server(String name, String words) throws IOException {
    boolean serve = name.equals("serve");
    var requests =
        new SharedServeRequests(root, snapshot, registry, applied, offer.path("job").asString());
    if (serve) requests.checkInventory(ENGINE);
    var bytes = new ByteArrayOutputStream();
    var ids = requests.frame(bytes, serve);
    var input = new ByteArrayInputStream(bytes.toByteArray());
    var result = execute(Invocation.parse(List.of(words.split(" "))), input);
    if (serve) assertEquals(bytes.size(), input.available(), "serve must refuse before dispatch");
    if (input.available() == bytes.size()) {
      assertEquals(1, result.status(), result::printed);
      assertEquals("", result.out());
      assertEquals(STARTUP, result.err().strip());
      record(name, result);
      if (serve) {
        for (String method : ids.values()) {
          row("serve " + method, "refuses with next step", "blocked before dispatch. " + STARTUP);
        }
      }
      return;
    }
    recordLanguageSession(name, result, ids);
  }

  private void recordLanguageSession(String name, CaseFiles.Run result, Map<Integer, String> ids)
      throws IOException {
    var output = new ByteArrayInputStream(result.out().getBytes(UTF_8));
    boolean failed = false;
    while (output.available() > 0) {
      var message = JSON.readTree(LspProtocol.read(output).orElseThrow());
      if (!message.has("id")) continue;
      String method = ids.remove(message.path("id").asInt());
      assertTrue(method != null, message::toString);
      if (!message.has("result")) failed = true;
    }
    if (result.status() == 0 && (failed || !ids.isEmpty())) {
      row(name, "broken", "session ended with an error or missing reply");
    } else {
      record(name, result);
    }
  }

  private CaseFiles.Run execute(String words, byte[] input, boolean privateCommand) {
    var line = new Ae().commandLine();
    if (privateCommand) {
      var world = line.getSubcommands().get("world");
      world.addSubcommand("add-assembly", new WorldAssemblyCommand.Add());
      world.addSubcommand("drop-protections", new WorldAssemblyCommand.Drop());
    }
    var invocation = Invocation.parse(List.of(words.split(" ")), line);
    return execute(
        assertInstanceOf(Invocation.Run.class, invocation, words), new ByteArrayInputStream(input));
  }

  private CaseFiles.Run execute(Invocation invocation, ByteArrayInputStream input) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    var output =
        new Ae.Output(
            new PrintStream(out, true, UTF_8), new PrintStream(err, true, UTF_8), Ansi.OFF);
    int status = Ae.run(invocation, root, input, output, Engine.COMPONENT_READ_TIMEOUT, null);
    return new CaseFiles.Run(status, out.toString(UTF_8), err.toString(UTF_8));
  }

  private void record(String name, CaseFiles.Run result) {
    if (!name.startsWith("private ")) {
      assertFalse(result.printed().contains("add-assembly"), result::printed);
      assertFalse(result.printed().contains("drop-protections"), result::printed);
    }
    if (result.status() == 0) {
      row(name, "works", "exit 0");
    } else if (result.status() == 1) {
      refusal(name, result.printed());
    } else {
      row(name, "broken", "exit " + result.status() + " " + result.printed());
    }
  }

  private void refusal(String name, String details) {
    row(name, NEXT.matcher(details).find() ? "refuses with next step" : "broken", details);
  }

  private void row(String entry, String outcome, String evidence) {
    String text =
        evidence
            .replace(root.toUri().toString(), "file:///world/")
            .replace(root.toString(), "<world>")
            .replaceAll("\\s+", " ")
            .strip();
    assertTrue(rows.put(entry, entry + "\t" + outcome + "\t" + text) == null, entry);
  }
}
