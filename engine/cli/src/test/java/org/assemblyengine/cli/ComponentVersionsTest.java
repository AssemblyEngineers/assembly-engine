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
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import javax.tools.ToolProvider;
import org.assemblyengine.canonical.json.Fingerprint;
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

  @TempDir Path work;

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
    Path store = Files.createDirectory(site.resolve(".ae-world/components"));
    List<String> components = new ArrayList<>();
    for (Path jar : jars) {
      Fingerprint hash = Fingerprint.of(Files.readAllBytes(jar));
      Files.copy(jar, store.resolve(hash.digits() + ".jar"));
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
