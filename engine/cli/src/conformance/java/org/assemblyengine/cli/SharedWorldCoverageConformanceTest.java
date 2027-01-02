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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.lsp.LspProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import picocli.CommandLine.Help.Ansi;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Exercise the public leaves, not help or argument errors. Each command starts from a fresh copy
/// of the same activated world. A report row records the observed path, not a promise about other
/// inputs. A refusal before initialization cannot establish what any request handler does.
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
      ".ae-world/format.json For this world, use ae world inspect"
          + " to see the assemblies or ae world settle to finish a pending change.";
  private static final Pattern NEXT =
      Pattern.compile(
          "\\bae (?:world (?:inspect|settle|convert)|plan|solve|apply|rollback|fetch"
              + " (?:snapshot|registry)|check|index verify|fmt|fix)\\b");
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
    var report = ENGINE.resolve("cli/build/reports/shared-world-coverage.tsv");
    Files.createDirectories(report.getParent());
    Files.writeString(
        report, "entry\tresult\tevidence\n" + String.join("\n", rows.values()) + "\n");
    assertEquals(
        commands.size() + 2, rows.keySet().stream().filter(s -> !s.startsWith("serve ")).count());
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

  private static TreeSet<String> leaves(CommandLine line) {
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

  private void run(String name, String words) throws IOException {
    var invocation =
        assertInstanceOf(Invocation.Run.class, Invocation.parse(List.of(words.split(" "))), words);
    assertEquals("ae " + name, invocation.name());
    try (var mod = new BuilderSite(root).mod()) {
      mod.on(
          "GET /v1/snapshot",
          new ScriptedMod.Reply(
              200, Files.readString(root.resolve(".ae-world/snapshots/" + snapshot + ".json"))));
      mod.on(
          "POST /v1/transactions",
          new ScriptedMod.Reply(202, BuilderSite.done(applied, 2, ScriptedMod.LAST_POSTED, 1)));
      switch (name) {
        case "lsp", "serve" -> server(name, words);
        case "batch" -> batch();
        case "check" -> checkBuild(words);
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

  private void batch() throws IOException {
    var request = JSON.createObjectNode().put("id", "one").put("site", root.toString());
    var args = request.putArray("args");
    for (String word : ("plan --assembly bay" + selectors()).split(" ")) args.add(word);
    var result = execute("batch", (request + "\n").getBytes(UTF_8), false);
    if (result.status() != 0) {
      record("batch", result);
      return;
    }
    var reply = JSON.readTree(result.out());
    assertEquals("one", reply.path("id").asString(), result::printed);
    assertTrue(reply.has("status"), result::printed);
    record(
        "batch",
        new CaseFiles.Run(
            reply.path("status").asInt(),
            reply.path("stdout").asString(),
            reply.path("stderr").asString()));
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
    var output = new ByteArrayInputStream(result.out().getBytes(UTF_8));
    boolean failed = false;
    while (output.available() > 0) {
      var message = JSON.readTree(LspProtocol.read(output).orElseThrow());
      if (!message.has("id")) continue;
      String method = ids.remove(message.path("id").asInt());
      assertTrue(method != null, message::toString);
      String key = "serve " + method;
      if (message.has("result")) {
        if (serve) row(key, "works", "result");
      } else {
        failed = true;
        if (serve) refusal(key, message.path("error").toString());
      }
    }
    if (serve) {
      for (String method : ids.values()) row("serve " + method, "broken", "no reply");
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
