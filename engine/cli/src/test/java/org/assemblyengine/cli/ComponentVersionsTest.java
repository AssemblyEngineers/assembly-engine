package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.cli.LspContextProcessTest.Session;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.editor.EditorInputs;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Compile against the new class, then run the actual CLI with only the locked jars available.
class ComponentVersionsTest {
  private static final String MINIMUM = ",\"minimumVersions\":{\"sample.pulse\":\"2.0.0\"}";
  private static final String FLOOR = ",\"compatibleSince\":\"2.0.0\"";
  private static final String BOTH =
      "ae component add sample.chime sample.pulse --distribution <file> --replace";

  private static final String COMPATIBILITY = "ae/components/compatibility";

  @TempDir Path work;

  @Test
  void serveRechecksOnlyTheSelectedWorldAndItsComponentInputs() throws Exception {
    Path site = site("selected");
    lock(site, jar("pulse", null, "", null, false));
    String digest = digest(site);
    try (var session = serve(site)) {
      assertCompatible(session, digest, List.of());
      // A fresh open would inspect this design and reject the misplaced world declaration.
      Files.writeString(site.resolve("bay/world.ae"), "world nested { format = 2 language = 1 }");
      assertCompatible(session, digest, List.of());
      Path header = site.resolve("world.ae");
      String original = Files.readString(header);
      Files.writeString(header, original.replace("hall", "other"));
      assertEquals(new JsonString("unavailable"), query(session, digest).members().get("state"));
      Files.writeString(header, original);
      Path marker = Files.createFile(site.resolve(".ae-conversion"));
      assertEquals(new JsonString("unavailable"), query(session, digest).members().get("state"));
      Files.delete(marker);
      Path store = site.resolve(".ae-world/components");
      Path moved = Files.move(store, work.resolve("moved"));
      Files.createSymbolicLink(store, moved);
      assertEquals(new JsonString("unavailable"), query(session, digest).members().get("state"));
      session.shutdown();
    }
  }

  @Test
  void serveChecksTheRequestedLockBeforeAndAfterAnUnrelatedDesignError() throws Exception {
    Path site = site("editor");
    Path legacy = jar("pulse", null, "", null, false);
    Path alarm = jar("alarm", null, "", null, false);
    lock(site, alarm, legacy);
    Files.writeString(site.resolve("bay/floor.ae"), "broken {");
    String first = digest(site);
    try (var session = serve(site)) {
      // The alarm throws if registered. Before initialized there is no compile to run it.
      assertCompatible(session, first, List.of());
      for (String bad :
          List.of(
              "null",
              "{}",
              "{\"lock\":1}",
              params("a"),
              params("F".repeat(64)),
              "{\"lock\":\"" + first + "\",\"path\":\"other\"}")) {
        var error = (JsonObject) session.request(COMPATIBILITY, bad).members().get("error");
        assertEquals(new JsonInteger(-32602), error.members().get("code"));
      }
      lock(site, legacy);
      assertEquals(state("changed"), query(session, first));
      String current = digest(site);
      assertCompatible(session, current, List.of());
      session.send("{\"jsonrpc\":\"2.0\",\"method\":\"initialized\",\"params\":{}}");
      session.notification(
          "textDocument/publishDiagnostics",
          p -> p.members().get("uri").toString().contains("floor.ae"));
      assertCompatible(session, current, List.of());
      Files.writeString(site.resolve("world.lock"), "broken");
      assertEquals(state("changed"), query(session, current));
      var badLock = query(session, digest(site));
      assertEquals(new JsonString("unavailable"), badLock.members().get("state"));
      assertEquals(new JsonString("AE8005"), finding(badLock).members().get("code"));
      Files.delete(site.resolve("world.lock"));
      assertEquals(state("changed"), query(session, current));
      Files.createDirectory(site.resolve("world.lock"));
      assertEquals(
          new JsonString("AE8005"), finding(query(session, current)).members().get("code"));
      session.shutdown();
    }
  }

  @Test
  void serveRetainsTheTerminalReasonAndActionForEveryReleaseRefusal() throws Exception {
    Path site = site("refusals");
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path legacy = jar("chime", null, "", old, false);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path broken = jar("clock", null, "", null, false);
    Path absent = jar("pulse", null, "", null, false);
    Path malformed = jar("pulse", "01.0.0", "", null, false);
    Path impossible = jar("pulse", "1.9.0", FLOOR, null, false);
    lock(site, old, current, broken);
    Files.delete(archive(site, broken));
    try (var session = serve(site)) {
      assertRefusal(session, site, "Update sample.pulse");
      lock(site, fresh, legacy);
      assertRefusal(session, site, "Update sample.chime");
      lock(site, absent, current);
      assertRefusal(session, site, "gives no version");
      lock(site, malformed, current);
      assertRefusal(session, site, "01.0.0");
      lock(site, impossible);
      assertRefusal(session, site, "compatibleSince");
      lock(site, fresh, current);
      assertCompatible(session, digest(site), List.of());
      Path two =
          jar(
              "chime",
              "2.0.0",
              ",\"minimumVersions\":{\"sample.pulse\":\"2.0.0\",\"sample.clock\":\"2.0.0\"}",
              fresh,
              false,
              "[\"sample.pulse\",\"sample.clock\"]");
      lock(site, old, two, jar("clock", "1.0.0", "", null, false));
      var refused = query(session, digest(site));
      var edges = ((JsonArray) refused.members().get("findings")).elements();
      assertEquals(2, edges.size());
      assertTrue(edges.getFirst().toString().contains("sample.chime requires sample.clock"));
      assertTrue(edges.getLast().toString().contains("sample.chime requires sample.pulse"));
      for (var edge : edges) {
        var help = (JsonString) ((JsonObject) edge).members().get("help");
        assertFalse(help.value().isBlank());
      }
      session.shutdown();
    }
  }

  @Test
  void serveBlocksOnlyBrokenArchivesAndTheirDependents() throws Exception {
    Path site = site("blocked");
    Path pulse = jar("pulse", null, "", null, false);
    Path chime = jar("chime", null, "", pulse, false);
    Path chain = jar("chain", null, "", null, false, "[\"sample.chime\"]");
    Path clock = jar("clock", null, "", null, false, "[\"sample.missing\"]");
    Path alarm = jar("alarm", null, "", null, false);
    lock(site, pulse, chime, chain, clock, alarm);
    String digest = digest(site);
    try (var session = serve(site)) {
      var blocked = assertCompatible(session, digest, List.of("sample.clock"));
      assertTrue(blocked.getFirst().toString().contains("sample.missing"));
      Files.delete(archive(site, pulse));
      for (String reason : List.of("missing", "fingerprint mismatch")) {
        blocked =
            assertCompatible(
                session,
                digest,
                List.of("sample.chain", "sample.chime", "sample.clock", "sample.pulse"));
        assertTrue(blocked.getFirst().toString().contains("sample.chime"));
        assertTrue(blocked.get(1).toString().contains("sample.pulse"));
        assertTrue(blocked.getLast().toString().contains(reason), blocked.toString());
        Files.writeString(archive(site, pulse), "invalid");
      }
      session.shutdown();
    }
  }

  private static Session serve(Path site) throws Exception {
    Session session = Session.start(site, "serve", List.of());
    try {
      var opened =
          session.request(
              "initialize",
              "{\"rootUri\":\""
                  + site.toRealPath().toUri()
                  + "\",\"initializationOptions\":{\"ae\":{\"worldFormat\":2,\"world\":\"hall\",\"assembly\":\"bay\"}}}");
      assertTrue(opened.members().containsKey("result"), opened.toString());
      return session;
    } catch (Exception | AssertionError failed) {
      session.close();
      throw failed;
    }
  }

  private static Path archive(Path site, Path jar) throws IOException {
    return site.resolve(
        ".ae-world/components/" + Fingerprint.of(Files.readAllBytes(jar)).digits() + ".jar");
  }

  private static String digest(Path site) throws IOException {
    return Fingerprint.of(Files.readAllBytes(site.resolve("world.lock"))).digits();
  }

  private static String params(String digest) {
    return "{\"lock\":\"" + digest + "\"}";
  }

  private static JsonObject state(String value) {
    return new JsonObject(Map.of("state", new JsonString(value)));
  }

  private static JsonObject query(Session session, String digest) throws Exception {
    var reply = session.request(COMPATIBILITY, params(digest));
    assertTrue(reply.members().containsKey("result"), reply.toString());
    return (JsonObject) reply.members().get("result");
  }

  private static JsonObject finding(JsonObject item) {
    var finding = (JsonObject) item.members().get("finding");
    assertEquals(Set.of("code", "message", "help"), finding.members().keySet());
    return finding;
  }

  private static List<JsonObject> assertCompatible(Session session, String digest, List<String> ids)
      throws Exception {
    var result = query(session, digest);
    assertEquals(Set.of("state", "lock", "blocked"), result.members().keySet());
    assertEquals(new JsonString("compatible"), result.members().get("state"));
    assertEquals(new JsonString(digest), result.members().get("lock"));
    var entries =
        ((JsonArray) result.members().get("blocked"))
            .elements().stream().map(JsonObject.class::cast).toList();
    assertEquals(
        ids.stream().map(JsonString::new).toList(),
        entries.stream().map(item -> item.members().get("id")).toList());
    return entries.stream().map(ComponentVersionsTest::finding).toList();
  }

  private static void assertRefusal(Session session, Path site, String reason) throws Exception {
    String digest = digest(site);
    var result = query(session, digest);
    assertEquals(Set.of("state", "lock", "findings"), result.members().keySet());
    assertEquals(new JsonString("refused"), result.members().get("state"));
    assertEquals(new JsonString(digest), result.members().get("lock"));
    var items = ((JsonArray) result.members().get("findings")).elements();
    assertEquals(1, items.size(), items.toString());
    var finding = (JsonObject) items.getFirst();
    assertEquals(Set.of("code", "message", "help"), finding.members().keySet());
    assertEquals(new JsonString("AE8006"), finding.members().get("code"));
    String message = ((JsonString) finding.members().get("message")).value();
    String help = ((JsonString) finding.members().get("help")).value();
    assertTrue(message.contains(reason), message);
    assertFalse(help.isBlank());
    Result terminal = plan(site, false);
    check(terminal, ": " + message + "\n", "  = help: " + help + "\n");
    assertEquals(digest, digest(site));
  }

  @Test
  void aReplacementSaysWhichReleaseFollowsWhich() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", "", null, true);
    String from = Fingerprint.of(Files.readAllBytes(old)).text();
    String to = Fingerprint.of(Files.readAllBytes(fresh)).text();
    Path site = site("releases");
    add(site, false, 0, old);
    Result refused = run(site, false, List.of("component", "add", "--file", fresh.toString()));
    assertEquals(1, refused.exit(), refused.output());
    assertTrue(
        refused
            .output()
            .startsWith(
                "AE8020 locked: The component sample.pulse cannot be added. The world locks"
                    + " sample.pulse 1.9.0, and only --replace changes that to 2.0.0. For"
                    + " compatible releases, run ae component add sample.pulse "),
        refused.output());

    assertEquals(
        "replaced: sample.pulse 1.9.0 " + from + " -> 2.0.0 " + to + "\n",
        add(site, false, 0, fresh).output());

    Files.delete(archive(site, fresh));
    assertEquals(
        "replaced: sample.pulse " + to + " -> 1.9.0 " + from + "\n",
        add(site, false, 0, old).output());
  }

  @Test
  void aJarBuiltAgainUnderTheSameReleaseIsNamedAsAnotherJar() throws Exception {
    Path site = site("rebuilt");
    add(site, false, 0, jar("pulse", "1.9.0", "", null, false));
    Path rebuilt = jar("pulse", "1.9.0", "", null, true);
    Result refused = run(site, false, List.of("component", "add", "--file", rebuilt.toString()));
    assertEquals(1, refused.exit(), refused.output());
    assertTrue(
        refused
            .output()
            .contains(
                "sample.pulse 1.9.0, and only --replace changes that to another jar of 1.9.0."),
        refused.output());
  }

  @Test
  void allPairingsAndAnOfflineBatch() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path legacy = jar("chime", "1.0.0", "", old, false);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path unrelated = jar("alarm", "1.0.0", "", null, false);
    for (boolean json : List.of(false, true)) {
      Path site = site("batch" + json);
      add(site, json, 0, old, legacy);
      assertEquals(0, plan(site, json).exit());
      byte[] before = Files.readAllBytes(site.resolve("world.lock"));
      check(add(site, json, 1, current), "sample.chime", "sample.pulse", "2.0.0", "1.9.0", BOTH);
      check(add(site, json, 1, fresh), "sample.chime", "sample.pulse", "2.0.0", BOTH);
      assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
      add(site, json, 0, fresh, current);
      assertEquals(0, plan(site, json).exit());
      for (boolean reverse : List.of(false, true)) {
        Path mismatch = site("open" + json + reverse);
        lock(mismatch, unrelated, reverse ? fresh : old, reverse ? legacy : current);
        Result refusal = plan(mismatch, json);
        check(
            refusal,
            "sample.chime",
            "sample.pulse",
            "2.0.0",
            reverse ? "Update sample.chime" : "Update sample.pulse",
            BOTH);
        assertFalse(refusal.output().contains("entry ran"), refusal.output());
        assertFalse(refusal.output().contains("NoClassDefFoundError"), refusal.output());
        if (!reverse) check(refusal, "1.9.0");
        var engine = new Engine(WorldLayout.open(mismatch));
        var editor = engine.compileForEditor(EditorInputs.NONE, Map.of());
        var diagnostic =
            editor.diagnostics().stream()
                .filter(item -> item.finding().code().text().equals("AE8006"))
                .findFirst()
                .orElseThrow();
        String message = diagnostic.finding().message();
        assertTrue(message.contains(BOTH), message);
        assertTrue(message.contains("sample.chime") && message.contains("sample.pulse"), message);
        assertTrue(message.contains("2.0.0"), message);
        if (!reverse) assertTrue(message.contains("1.9.0"), message);
        assertFalse(
            editor.diagnostics().stream()
                .anyMatch(item -> item.finding().message().contains("entry ran")));
        assertTrue(
            engine.editorExplanations(editor).stream()
                .anyMatch(explanation ->
                    explanation.summary().contains(BOTH)
                        && explanation.summary().contains("2.0.0")
                        && (reverse || explanation.summary().contains("1.9.0"))));
      }
    }
  }

  @Test
  void numericalOrderAndEvidence() throws Exception {
    Path fresh = jar("pulse", "2.0.0", "", null, true);
    Path consumer = jar("chime", "1.0.0", MINIMUM.replace("2.0.0", "1.10.0"), fresh, false);
    for (String version : List.of("1.10.0", "1.10.1", "2.0.0")) {
      add(site(version), false, 0, consumer, jar("pulse", version, "", null, true));
    }
    check(
        add(site("lower"), false, 1, consumer, jar("pulse", "1.9.0", "", null, false)),
        "1.10.0",
        "1.9.0");
    check(
        add(site("absent"), false, 1, consumer, jar("pulse", null, "", null, true)),
        "Implementation-Version",
        "no version");
    check(
        add(site("invalid"), false, 1, consumer, jar("pulse", "01.0.0", "", null, true)),
        "Implementation-Version",
        "01.0.0");
    check(
        add(site("floor"), false, 1, jar("pulse", "1.9.0", FLOOR, null, false)),
        "compatibleSince",
        "1.9.0",
        "2.0.0");
    for (boolean json : List.of(false, true)) {
      check(
          add(site("missing" + json), json, 1, consumer),
          "unknown_requirement",
          "1.10.0",
          BOTH,
          "--file <sample.chime.jar> --file <sample.pulse.jar> --replace");
    }
  }

  @Test
  void malformedDeclarationsIdentifyTheMemberAndUnknownMembersSuggestUpdatingAe() throws Exception {
    Path provider = jar("pulse", "2.0.0", "", null, true);
    int number = 0;
    for (String field :
        List.of(
            ",\"minimumVersions\":null",
            ",\"minimumVersions\":{},\"minimumVersions\":{}",
            ",\"minimumVersions\":{\"sample.pulse\":\"1.0.0\",\"sample.pulse\":\"2.0.0\"}",
            ",\"minimumVersions\":[]",
            ",\"minimumVersions\":{\"sample.clock\":\"1.0.0\"}",
            ",\"minimumVersions\":{\"sample.pulse\":null}",
            ",\"minimumVersions\":{\"sample.pulse\":1}",
            ",\"minimumVersions\":{\"sample.pulse\":\">=1.0.0\"}",
            ",\"compatibleSince\":null",
            ",\"compatibleSince\":\"1.0.0\",\"compatibleSince\":\"1.0.0\"",
            ",\"compatibleSince\":\"1.01.0\"")) {
      Result refusal =
          add(
              site("invalid" + number++),
              true,
              1,
              provider,
              jar("chime", "1.0.0", field, provider, false));
      check(
          refusal,
          "invalid_members",
          field.contains("minimumVersions") ? "minimumVersions" : "compatibleSince");
      assertFalse(refusal.output().contains("newer ae"), refusal.output());
    }
    check(
        add(site("unknown"), true, 1, jar("pulse", "2.0.0", ",\"future\":true", null, true)),
        "future",
        "newer ae");
  }

  @Test
  void aFloorAcceptsEqualityAndHigherMinimaOnly() throws Exception {
    Path provider = jar("pulse", "2.1.0", FLOOR, null, true);
    Path consumer = jar("chime", "1.0.0", MINIMUM.replace("2.0.0", "1.9.0"), provider, false);
    check(
        add(site("below"), true, 1, provider, consumer),
        "1.9.0",
        "2.0.0",
        "2.1.0",
        "Update sample.chime");
    add(
        site("higher"),
        false,
        0,
        provider,
        jar("chime", "1.0.0", MINIMUM.replace("2.0.0", "2.1.0"), provider, false));
    add(site("alone"), false, 0, provider);
    add(site("legacy"), false, 0, jar("pulse", null, ",\"minimumVersions\":{}", null, false));
  }

  @Test
  void aCycleChecksEveryMinimumInProviderOrder() throws Exception {
    Path pulse = jar("pulse", "1.9.0", "", null, false, "[\"sample.chime\"]");
    Path clock = jar("clock", "1.0.0", "", null, false);
    Path consumer =
        jar(
            "chime",
            "1.0.0",
            ",\"minimumVersions\":{\"sample.pulse\":\"2.0.0\",\"sample.clock\":\"2.0.0\"}",
            pulse,
            false,
            "[\"sample.pulse\",\"sample.clock\"]");
    Result refusal = add(site("cycle"), false, 1, pulse, clock, consumer);
    check(refusal, "sample.chime requires sample.clock", "sample.chime requires sample.pulse");
    assertTrue(
        refusal.output().indexOf("sample.chime requires sample.clock")
            < refusal.output().indexOf("sample.chime requires sample.pulse"),
        refusal.output());
  }

  @Test
  void anUnrelatedMissingEdgeCannotHideANewConflict() throws Exception {
    Path site = site("repair");
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path consumer = jar("chime", "1.0.0", "", old, false, "[\"sample.clock\",\"sample.pulse\"]");
    lock(site, old, consumer);
    byte[] before = Files.readAllBytes(site.resolve("world.lock"));
    check(add(site, false, 1, fresh), "sample.chime", "sample.pulse", "2.0.0", BOTH);
    assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
    Path incoming = site("remaining");
    Path constrained =
        jar("chime", "2.0.0", MINIMUM, fresh, false, "[\"sample.clock\",\"sample.pulse\"]");
    lock(incoming, constrained);
    byte[] original = Files.readAllBytes(incoming.resolve("world.lock"));
    check(add(incoming, true, 1, old), "sample.pulse", "1.9.0", "2.0.0");
    check(
        add(incoming, true, 1, jar("pulse", null, "", null, false)),
        "sample.pulse",
        "Implementation-Version");
    assertArrayEquals(original, Files.readAllBytes(incoming.resolve("world.lock")));
    add(incoming, true, 0, fresh);
  }

  @Test
  void diskReplacementCannotMixTwoReleasesOfOneId() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path site = site("duplicate");
    add(site, false, 0, old);
    byte[] before = Files.readAllBytes(site.resolve("world.lock"));
    assertTrue(add(site, true, 1, fresh, old).output().contains("locked"));
    assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
  }

  @Test
  void aDiskPinConflictListsAllSuppliedIdsInEitherOrder() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path legacy = jar("chime", "1.0.0", "", old, false);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path site = site("pins");
    lock(site, old, legacy);
    byte[] before = Files.readAllBytes(site.resolve("world.lock"));
    for (boolean reverse : List.of(false, true)) {
      Result refused =
          run(
              site,
              reverse,
              List.of(
                  "component",
                  "add",
                  "--file",
                  (reverse ? fresh : current).toString(),
                  "--file",
                  (reverse ? current : fresh).toString()));
      assertEquals(1, refused.exit(), refused.output());
      assertTrue(refused.output().contains(BOTH), refused.output());
      assertTrue(
          refused
              .output()
              .contains("--file <sample.chime.jar> --file <sample.pulse.jar> --replace"),
          refused.output());
      assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
    }
    add(site, false, 0, current, fresh);
  }

  @Test
  void aRequestedUnchangedConsumerStillNeedsItsProvider() throws Exception {
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path site = site("unchanged");
    lock(site, current);
    byte[] before = Files.readAllBytes(site.resolve("world.lock"));
    check(add(site, true, 1, current), "sample.pulse", "2.0.0", BOTH);
    assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
    var index = new Index();
    index.add("sample.chime", "2.0.0", current);
    index.add("sample.pulse", "2.0.0", fresh);
    var server = index.serve(work);
    try {
      assertEquals(0, indexAdd(site, "sample.chime").exit());
      assertTrue(
          Files.readString(site.resolve("world.lock"))
              .contains(Fingerprint.of(Files.readAllBytes(fresh)).text()));
    } finally {
      server.stop(0);
    }
    assertEquals(0, plan(site, false).exit());
  }

  @Test
  void aLockedMinimumAllowsReconsideringAnOtherwiseLegacyProvider() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", "", null, true);
    Path consumer = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path latest = jar("pulse", "3.0.0", "", null, true, "[\"sample.missing\"]");
    Path site = site("lockedMinimum");
    lock(site, old, consumer);
    var index = new Index();
    index.add("sample.pulse", "2.0.0", fresh);
    index.add("sample.pulse", "3.0.0", latest);
    var server = index.serve(work);
    try {
      Result result = indexAdd(site, "sample.pulse");
      assertEquals(0, result.exit(), result.output());
      String lock = Files.readString(site.resolve("world.lock"));
      assertTrue(lock.contains(Fingerprint.of(Files.readAllBytes(fresh)).text()), lock);
      assertFalse(lock.contains("sample.missing"), lock);
    } finally {
      server.stop(0);
    }
    assertEquals(0, plan(site, false).exit());
  }

  @Test
  void requestedEdgesMustImproveEvenWhenAlreadyBroken() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path legacy = jar("chime", "1.0.0", "", old, false);
    Path broken = site("broken");
    lock(broken, fresh, legacy);
    var index = new Index();
    index.add("sample.pulse", "1.9.0", old);
    index.add("sample.pulse", "2.0.0", fresh);
    var server = index.serve(work);
    try {
      assertEquals(0, indexAdd(broken, "sample.pulse").exit());
      assertTrue(
          Files.readString(broken.resolve("world.lock"))
              .contains(Fingerprint.of(Files.readAllBytes(old)).text()));
    } finally {
      server.stop(0);
    }
    Path missing = site("missingEvidence");
    Path noRelease = jar("pulse", null, "", null, false);
    Path first = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path second = jar("echo", "2.0.0", MINIMUM, fresh, false);
    lock(missing, noRelease, first);
    check(add(missing, true, 1, second), "sample.echo", "sample.pulse", "Implementation-Version");
    add(missing, false, 0, jar("clock", "1.0.0", "", null, false));
  }

  @Test
  void constraintsDiscoveredInDependenciesReorderTheFrontier() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path a2 = jar("alpha", "2.0.0", MINIMUM, fresh, false);
    Path z1 = jar("zeta", "1.0.0", MINIMUM, fresh, false);
    var index = new Index();
    index.add("sample.pulse", "1.9.0", old);
    index.add("sample.pulse", "2.0.0", fresh);
    index.add("sample.alpha", "1.0.0", jar("alpha", "1.0.0", "", old, false));
    index.add("sample.alpha", "2.0.0", a2);
    index.add("sample.zeta", "1.0.0", z1);
    index.add("sample.zeta", "2.0.0", jar("zeta", "2.0.0", "", old, false));
    index.add(
        "sample.root",
        "1.0.0",
        jar("root", "1.0.0", "", null, false, "[\"sample.zeta\",\"sample.alpha\"]"));
    index.add(
        "sample.early", "2.0.0", jar("early", "2.0.0", "", null, false, "[\"sample.missing\"]"));
    Path early = jar("early", "1.0.0", "", null, false);
    index.add("sample.early", "1.0.0", early);
    index.add(
        "sample.branch",
        "1.0.0",
        jar("branch", "1.0.0", "", null, false, "[\"sample.early\",\"sample.alpha\"]"));
    var server = index.serve(work);
    try {
      Path site = site("order");
      assertEquals(0, indexAdd(site, "sample.root").exit());
      String lock = Files.readString(site.resolve("world.lock"));
      for (Path expected : List.of(a2, z1, fresh)) {
        assertTrue(lock.contains(Fingerprint.of(Files.readAllBytes(expected)).text()), lock);
      }
      assertEquals(0, indexAdd(site("later"), "sample.early", "sample.alpha").exit());
      Path branch = site("branch");
      Result result = indexAdd(branch, "sample.branch");
      assertEquals(0, result.exit(), result.output());
      String selected = Files.readString(branch.resolve("world.lock"));
      for (Path expected : List.of(early, a2, fresh)) {
        assertTrue(
            selected.contains(Fingerprint.of(Files.readAllBytes(expected)).text()), selected);
      }
      assertFalse(selected.contains("sample.missing"), selected);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void signedBatchReconsidersEarlierChoicesAndRespectsPins() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    Path legacy = jar("chime", "1.0.0", "", old, false);
    Path current = jar("chime", "2.0.0", MINIMUM, fresh, false);
    Path second = jar("echo", "1.0.0", "", old, false);
    Path updated = jar("echo", "2.0.0", MINIMUM, fresh, false);
    var index = new Index();
    index.add("sample.pulse", "1.9.0", old);
    index.add("sample.pulse", "2.0.0", fresh);
    index.add("sample.chime", "1.0.0", legacy);
    index.add("sample.chime", "2.0.0", current);
    index.add("sample.echo", "2.0.0", updated);
    Path first = site("first");
    add(first, false, 0, old, legacy, second);
    byte[] before = Files.readAllBytes(first.resolve("world.lock"));
    check(
        add(first, false, 1, fresh),
        "ae component add sample.chime sample.echo sample.pulse --distribution <file> --replace");
    assertArrayEquals(before, Files.readAllBytes(first.resolve("world.lock")));
    Path other = site("other");
    add(other, false, 0, old, legacy, second);
    var server = index.serve(work);
    try {
      for (boolean json : List.of(false, true)) {
        Result pin =
            run(
                first,
                json,
                List.of(
                    "component",
                    "add",
                    "sample.pulse",
                    "--distribution",
                    work.resolve("distribution.json").toString()));
        assertEquals(1, pin.exit(), pin.output());
        for (String part : List.of("1.9.0", "2.0.0", "sample.chime", "sample.echo", "--replace")) {
          assertTrue(pin.output().contains(part), pin.output());
        }
      }
      Result pinned = indexAdd(first, "sample.pulse", "--version", "2.0.0");
      check(pinned, "2.0.0", "sample.chime", "sample.echo", "sample.pulse");
      assertArrayEquals(before, Files.readAllBytes(first.resolve("world.lock")));
      assertEquals(2, indexAdd(first, "sample.pulse", "sample.echo", "--version", "2.0.0").exit());
      assertEquals(0, indexAdd(first, "sample.pulse", "sample.echo", "sample.chime").exit());
      assertEquals(0, indexAdd(other, "sample.chime", "sample.pulse", "sample.echo").exit());
      assertArrayEquals(
          Files.readAllBytes(first.resolve("world.lock")),
          Files.readAllBytes(other.resolve("world.lock")));
      Path alternative = site("alternative");
      add(alternative, false, 0, old, second);
      assertEquals(0, indexAdd(alternative, "sample.chime", "sample.pulse").exit());
      String lock = Files.readString(alternative.resolve("world.lock"));
      assertTrue(lock.contains(Fingerprint.of(Files.readAllBytes(legacy)).text()), lock);
      assertTrue(lock.contains(Fingerprint.of(Files.readAllBytes(old)).text()), lock);
      Path impossible = site("impossible");
      Path later = jar("chime", "3.0.0", MINIMUM.replace("2.0.0", "3.0.0"), fresh, false);
      add(impossible, false, 0, later, jar("pulse", "3.0.0", "", null, true));
      byte[] locked = Files.readAllBytes(impossible.resolve("world.lock"));
      check(indexAdd(impossible, "sample.pulse"), "sample.chime", "3.0.0", "2.0.0", BOTH);
      assertArrayEquals(locked, Files.readAllBytes(impossible.resolve("world.lock")));
    } finally {
      server.stop(0);
    }
    assertEquals(0, plan(first, false).exit());
  }

  @Test
  void aBatchReplacesTheLibraryOfEachComponentFromFilesAndFromAnIndex() throws Exception {
    Path pulse = carrying(jar("pulse", "1.9.0", "", null, false), "old-pulse");
    Path echo = carrying(jar("echo", "1.0.0", "", null, false), "old-echo");
    Path newPulse = carrying(jar("pulse", "2.0.0", "", null, false), "new-pulse");
    Path newEcho = carrying(jar("echo", "2.0.0", "", null, false), "new-echo");
    var index = new Index();
    index.add("sample.pulse", "2.0.0", newPulse);
    index.add("sample.echo", "2.0.0", newEcho);
    var server = index.serve(work);
    try {
      for (boolean signed : List.of(false, true)) {
        Path site = site("libraries" + signed);
        add(site, false, 0, pulse, echo);
        String echoBefore = library(site, "sample.echo");
        String pulseBefore = library(site, "sample.pulse");

        Result result =
            signed
                ? indexAdd(site, "sample.pulse", "sample.echo")
                : add(site, true, 0, newPulse, newEcho);

        assertEquals(0, result.exit(), result.output());
        String changed =
            "\"libraries\":[{\"from\":\"%s\",\"id\":\"sample.echo\",\"to\":\"%s\"},"
                    .formatted(echoBefore, library(site, "sample.echo"))
                + "{\"from\":\"%s\",\"id\":\"sample.pulse\",\"to\":\"%s\"}]"
                    .formatted(pulseBefore, library(site, "sample.pulse"));
        assertTrue(result.output().contains(changed), result.output());
      }
    } finally {
      server.stop(0);
    }
  }

  @Test
  void aReleaseTheIndexSearchAbandonsLeavesNoLibraryBehind() throws Exception {
    Path old = carrying(jar("pulse", "1.8.0", "", null, false), "first");
    Path chosen = carrying(jar("pulse", "1.9.0", "", null, false), "chosen");
    Path abandoned = carrying(jar("pulse", "2.0.0", FLOOR, null, true), "abandoned");
    var index = new Index();
    index.add("sample.pulse", "1.9.0", chosen);
    index.add("sample.pulse", "2.0.0", abandoned);
    var server = index.serve(work);
    try {
      Path site = site("abandoned");
      add(site, false, 0, old, jar("chime", "1.0.0", "", old, false));
      String before = library(site, "sample.pulse");

      Result result = indexAdd(site, "sample.pulse");

      assertEquals(0, result.exit(), result.output());
      String changed =
          "\"libraries\":[{\"from\":\"%s\",\"id\":\"sample.pulse\",\"to\":\"%s\"}]"
              .formatted(before, library(site, "sample.pulse"));
      assertTrue(result.output().contains(changed), result.output());
      Path store = site.resolve(".ae-world");
      String discarded = Fingerprint.of(Files.readAllBytes(abandoned)).digits() + ".jar";
      assertFalse(Files.exists(store.resolve("components").resolve(discarded)));
      try (var libraries = Files.list(store.resolve("libraries"))) {
        assertEquals(2, libraries.count(), "the first library and the chosen one");
      }
    } finally {
      server.stop(0);
    }
  }

  /// The highest release needs a newer echo than the index lists, so judging it as a lock would add
  /// that conflict to the refusal, and going on to the release below would hide the edit.
  @Test
  void anEditedLibraryEndsTheIndexSearchAtTheFirstReleaseThatWouldReplaceIt() throws Exception {
    String wanting = ",\"minimumVersions\":{\"sample.echo\":\"9.0.0\"}";
    Path old = carrying(jar("pulse", "1.0.0", "", null, false), "first");
    Path fitting = carrying(jar("pulse", "2.0.0", "", null, false), "second");
    Path highest =
        carrying(jar("pulse", "3.0.0", wanting, null, false, "[\"sample.echo\"]"), "third");
    var index = new Index();
    index.add("sample.echo", "1.0.0", jar("echo", "1.0.0", "", null, false));
    index.add("sample.pulse", "2.0.0", fitting);
    index.add("sample.pulse", "3.0.0", highest);
    var server = index.serve(work);
    try {
      Path site = site("edited");
      add(site, false, 0, old);
      byte[] before = Files.readAllBytes(site.resolve("world.lock"));
      String digits = library(site, "sample.pulse").substring("sha256:".length());
      Files.writeString(site.resolve(".ae-world/libraries/" + digits + "/first.ae"), "# mine\n");

      Result result = indexAdd(site, "sample.pulse");

      assertEquals(1, result.exit(), result.output());
      assertTrue(result.output().contains("AE8007"), result.output());
      assertTrue(result.output().contains("were edited"), result.output());
      // The reason says how to go on to this release, so it offers no older one.
      assertFalse(result.output().contains("--version"), result.output());
      assertFalse(result.output().contains("AE8006"), result.output());
      assertArrayEquals(before, Files.readAllBytes(site.resolve("world.lock")));
    } finally {
      server.stop(0);
    }
  }

  @Test
  void anIndexSearchOffersNoOlderReleaseForWhatTheUserCanClear() throws Exception {
    Path old = carrying(jar("pulse", "1.0.0", "", null, false), "first");
    var index = new Index();
    index.add("sample.pulse", "2.0.0", carrying(jar("pulse", "2.0.0", "", null, false), "second"));
    var server = index.serve(work);
    try {
      Path jarless = site("jarless");
      add(jarless, false, 0, old);
      String held = Fingerprint.of(Files.readAllBytes(old)).digits() + ".jar";
      Files.delete(jarless.resolve(".ae-world/components").resolve(held));
      Path occupied = site("occupied");
      add(occupied, false, 0, old);
      String digits = library(occupied, "sample.pulse").substring("sha256:".length());
      Path directory = occupied.resolve(".ae-world/libraries").resolve(digits);
      Files.move(directory, work.resolve("moved-away"));
      Files.writeString(directory, "mine\n");

      Result missing = indexAdd(jarless, "sample.pulse");
      Result notADirectory = indexAdd(occupied, "sample.pulse");

      assertEquals(1, missing.exit(), missing.output());
      assertTrue(missing.output().contains("does not hold the locked jar"), missing.output());
      assertFalse(missing.output().contains("--version"), missing.output());
      assertEquals(1, notADirectory.exit(), notADirectory.output());
      assertTrue(notADirectory.output().contains("not a directory"), notADirectory.output());
      assertFalse(notADirectory.output().contains("--version"), notADirectory.output());
    } finally {
      server.stop(0);
    }
  }

  @Test
  void anEditedLibraryOfAnotherComponentDoesNotStopAReplacement() throws Exception {
    Path pulse = carrying(jar("pulse", "1.0.0", "", null, false), "old-pulse");
    Path echo = carrying(jar("echo", "1.0.0", "", null, false), "old-echo");
    Path newPulse = carrying(jar("pulse", "2.0.0", "", null, false), "new-pulse");
    Path site = site("other-edited");
    add(site, false, 0, pulse, echo);
    String pulseBefore = library(site, "sample.pulse");
    String echoBefore = library(site, "sample.echo");
    String digits = echoBefore.substring("sha256:".length());
    Path edited = site.resolve(".ae-world/libraries/" + digits + "/old-echo.ae");
    Files.writeString(edited, "# mine\n");

    add(site, true, 0, newPulse);

    assertFalse(library(site, "sample.pulse").equals(pulseBefore));
    assertEquals(echoBefore, library(site, "sample.echo"));
    assertEquals("# mine\n", Files.readString(edited));
  }

  /// The jar with a library of one design file, so that two designs make two libraries.
  private static Path carrying(Path jar, String design) throws IOException {
    try (var zip = FileSystems.newFileSystem(jar)) {
      Path library = Files.createDirectories(zip.getPath("META-INF/assembly/library"));
      Files.writeString(library.resolve("library.json"), "{\"uses\":[]}");
      Files.writeString(library.resolve(design + ".ae"), "# " + design + "\n");
    }
    return jar;
  }

  /// The fingerprint the lock gives the library of `id`.
  private static String library(Path site, String id) throws IOException {
    String lock = Files.readString(site.resolve("world.lock"));
    var entry =
        Pattern.compile("\"" + Pattern.quote(id) + "\"\\s*:\\s*\"(sha256:[0-9a-f]{64})\"")
            .matcher(lock.substring(lock.indexOf("\"libraries\"")));
    assertTrue(entry.find(), lock);
    return entry.group(1);
  }

  @Test
  void anUnavailableDependencyCanRuleOutOnlyTheHighestRelease() throws Exception {
    Path old = jar("pulse", "1.9.0", "", null, false);
    Path fresh =
        jar(
            "pulse",
            "2.0.0",
            ",\"minimumVersions\":{\"sample.clock\":\"1.0.0\"}",
            null,
            true,
            "[\"sample.clock\"]");
    var index = new Index();
    index.add("sample.pulse", "1.9.0", old);
    index.add("sample.pulse", "2.0.0", fresh);
    var server = index.serve(work);
    try {
      Path site = site("dependency");
      check(
          indexAdd(site, "sample.pulse", "--version", "2.0.0"),
          "sample.clock",
          "1.0.0",
          "no release",
          "--file");
      assertFalse(Files.exists(site.resolve("world.lock")));
      assertEquals(0, indexAdd(site, "sample.pulse").exit());
      String lock = Files.readString(site.resolve("world.lock"));
      assertTrue(lock.contains(Fingerprint.of(Files.readAllBytes(old)).text()), lock);
      assertFalse(lock.contains("sample.clock"), lock);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void anIndexLabelCannotReplaceManifestEvidence() throws Exception {
    Path fresh = jar("pulse", "2.0.0", FLOOR, null, true);
    var index = new Index();
    index.add("sample.pulse", "3.0.0", fresh);
    var server = index.serve(work);
    try {
      Path site = site("mislabeled");
      check(indexAdd(site, "sample.pulse"), "Publication error", "3.0.0", "2.0.0");
      add(site, false, 0, fresh);
      check(indexAdd(site, "sample.pulse"), "Publication error", "3.0.0", "2.0.0");
    } finally {
      server.stop(0);
    }
  }

  private Result indexAdd(Path site, String... ids) throws Exception {
    var options =
        new ArrayList<>(
            List.of(
                "component",
                "add",
                "--replace",
                "--distribution",
                work.resolve("distribution.json").toString()));
    options.addAll(List.of(ids));
    return run(site, true, options);
  }

  /// A one-run loopback host signs exactly the index served and publishes its jars by digest.
  private static final class Index {
    private final Map<String, List<String>> entries = new LinkedHashMap<>();
    private final Map<String, byte[]> files = new LinkedHashMap<>();

    /// Use the bytes of the exact jar listed by the signed index.
    void add(String id, String version, Path jar) throws IOException {
      byte[] bytes = Files.readAllBytes(jar);
      var hash = Fingerprint.of(bytes);
      files.put("/components/" + hash.digits() + ".jar", bytes);
      entries
          .computeIfAbsent(id, _ -> new ArrayList<>())
          .add(
              "\"%s\":{\"fingerprint\":\"%s\",\"size\":%d}"
                  .formatted(version, hash.text(), bytes.length));
    }

    /// Use an ephemeral signing key and keep the distribution file local to the test.
    HttpServer serve(Path root) throws Exception {
      List<String> components = new ArrayList<>();
      entries.forEach(
          (id, versions) -> components.add("\"" + id + "\":{" + String.join(",", versions) + "}"));
      byte[] index =
          ("{\"format\":1,\"components\":{" + String.join(",", components) + "}}")
              .getBytes(StandardCharsets.UTF_8);
      var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
      var signature = Signature.getInstance("Ed25519");
      signature.initSign(key.getPrivate());
      signature.update(index);
      var hex = HexFormat.of();
      files.put("/index.json", index);
      files.put(
          "/index.json.sig",
          (hex.formatHex(signature.sign()) + "\n").getBytes(StandardCharsets.UTF_8));
      var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      byte[] encoded = key.getPublic().getEncoded();
      Files.writeString(
          root.resolve("distribution.json"),
          "{\"index\":\"http://127.0.0.1:%d/\",\"keys\":[\"%s\"]}"
              .formatted(
                  server.getAddress().getPort(),
                  hex.formatHex(encoded, encoded.length - 32, encoded.length)));
      server.createContext(
          "/",
          exchange -> {
            byte[] bytes = files.get(exchange.getRequestURI().getPath());
            if (bytes == null) {
              exchange.sendResponseHeaders(404, -1);
              exchange.close();
            } else {
              exchange.sendResponseHeaders(200, bytes.length);
              try (var out = exchange.getResponseBody()) {
                out.write(bytes);
              }
            }
          });
      server.start();
      return server;
    }
  }

  private static void check(Result result, String... parts) {
    assertEquals(1, result.exit(), result.output());
    assertTrue(result.output().contains("AE8006"), result.output());
    for (String part : parts) assertTrue(result.output().contains(part), result.output());
  }

  private Path site(String name) throws IOException {
    Path site = work.resolve(name);
    PlanHashTest.oneBoxWorld(site);
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { language = 1 format = 2 uses = [\"sample.chime\"] }");
    return site;
  }

  private static void lock(Path site, Path... jars) throws IOException {
    Path store = Files.createDirectories(site.resolve(".ae-world/components"));
    List<String> components = new ArrayList<>();
    for (Path jar : jars) {
      Fingerprint hash = Fingerprint.of(Files.readAllBytes(jar));
      Path target = store.resolve(hash.digits() + ".jar");
      if (!Files.exists(target)) Files.copy(jar, target);
      components.add(
          "\"sample."
              + jar.getFileName().toString().replace(".jar", "")
              + "\":\""
              + hash.text()
              + "\"");
    }
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{" + String.join(",", components) + "},\"libraries\":{}}");
  }

  private static Result add(Path site, boolean json, int expected, Path... jars) throws Exception {
    var args = new ArrayList<>(List.of("component", "add"));
    if (Files.exists(site.resolve("world.lock"))) args.add("--replace");
    for (Path jar : jars) {
      args.add("--file");
      args.add(jar.toString());
    }
    Result result = run(site, json, args);
    assertEquals(expected, result.exit(), result.output());
    return result;
  }

  private static Result plan(Path site, boolean json) throws Exception {
    return run(
        site,
        json,
        List.of(
            "plan",
            "--assembly",
            "bay",
            "--snapshot",
            "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7",
            "--registry",
            "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0"));
  }

  /// The exit code and combined output of a fresh CLI process.
  private record Result(int exit, String output) {}

  private static Result run(Path site, boolean json, List<String> args) throws Exception {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName()));
    if (json) command.add("--json");
    command.addAll(args);
    Process process =
        new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Result(process.waitFor(), output);
  }

  private Path jar(String name, String version, String field, Path dependency, boolean extra)
      throws IOException {
    return jar(
        name, version, field, dependency, extra, dependency == null ? "[]" : "[\"sample.pulse\"]");
  }

  /// Give the entry exactly the exports it compiled against, with independently chosen edges.
  private Path jar(
      String name, String version, String field, Path dependency, boolean extra, String requires)
      throws IOException {
    Path root = Files.createTempDirectory(work, name);
    Path classes = Files.createDirectory(root.resolve("classes"));
    String id = "sample." + name;
    String call = field.equals(MINIMUM) ? "sample.pulse.Bell.ring();" : "";
    if (name.equals("alarm")) call = "throw new IllegalStateException(\"entry ran\");";
    Path entry =
        Files.writeString(
            root.resolve("Entry.java"),
            """
            package %s;
            import org.assemblyengine.extension.api.Component;
            import org.assemblyengine.extension.api.Registry;
            public final class Entry implements Component {
              public void register(Registry registry) { %s }
            }
            """
                .formatted(id, call));
    String classpath = System.getProperty("java.class.path");
    if (dependency != null) classpath += File.pathSeparator + dependency;
    var options =
        new ArrayList<>(
            List.of(
                "--release",
                "25",
                "-proc:none",
                "-classpath",
                classpath,
                "-d",
                classes.toString(),
                entry.toString()));
    if (extra) {
      options.add(
          Files.writeString(
                  root.resolve("Bell.java"),
                  "package sample.pulse; public final class Bell { public static void ring() {} }")
              .toString());
    }
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler().run(null, null, null, options.toArray(String[]::new)));
    String exports = name.equals("pulse") ? "[\"sample.pulse\"]" : "[]";
    String descriptor =
        """
        {"id":"%s","api":"0.5.28","requires":%s,"exports":%s,"entry":"%s.Entry"%s}
        """
            .formatted(id, requires, exports, id, field);
    Manifest manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    if (version != null)
      manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, version);
    Path jar = root.resolve(name + ".jar");
    try (var zip = new JarOutputStream(Files.newOutputStream(jar), manifest);
        var files = Files.walk(classes)) {
      zip.putNextEntry(new JarEntry("component.json"));
      zip.write(descriptor.getBytes(StandardCharsets.UTF_8));
      for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
        zip.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
        zip.write(Files.readAllBytes(file));
      }
    }
    return jar;
  }
}
