package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The command and the workspace use the same golden answer for the same kit and dump.
class KitHeightsTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String KIT = "data/kits/sample.aekit";
  @TempDir Path site;

  @Test
  void savedHeights() throws IOException {
    var fixture = FIXTURES.resolve("kits/surfaces");
    var dump = CanonicalJson.readValue(Files.readAllBytes(fixture.resolve("registry.json")));
    var bytes = CanonicalJson.write(assertInstanceOf(ReadResult.Accepted.class, dump).value());
    var digest = Fingerprint.of(bytes).digits();
    Files.write(
        Files.createDirectories(site.resolve(".ae/registry")).resolve(digest + ".json"), bytes);
    Files.createDirectories(site.resolve("data/kits"));
    Files.copy(fixture.resolve("kit.aekit"), site.resolve(KIT));
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}");
    var args =
        List.of(
            "--json",
            "kit",
            "heights",
            KIT,
            "--registry",
            digest,
            "--role",
            "top",
            "--height",
            "4/3");
    var result = result(run(args));
    var expected =
        CanonicalJson.readValue(
            Files.readAllBytes(FIXTURES.resolve("surface-heights/answer.json")));
    assertEquals(
        assertInstanceOf(ReadResult.Accepted.class, expected).value(),
        result.members().get("answer"));
    assertTrue(run(args.subList(1, args.size())).contains("difference +1/6"));
    var unverified = result(run(List.of("--json", "kit", "heights", KIT)));
    assertEquals(JsonNull.NULL, unverified.members().get("answer"));
    assertEquals(JsonNull.NULL, unverified.members().get("registry"));
    assertEquals(result.members().get("kit"), unverified.members().get("kit"));
  }

  private String run(List<String> args) {
    var output = new ByteArrayOutputStream();
    var stream = new PrintStream(output, true, StandardCharsets.UTF_8);
    int exit = Ae.run(args, site, stream, stream);
    String text = output.toString(StandardCharsets.UTF_8);
    assertEquals(0, exit, text);
    return text;
  }

  private static JsonObject result(String stream) {
    var last = stream.lines().toList().getLast();
    var parsed = CanonicalJson.readValue(last.getBytes(StandardCharsets.UTF_8));
    var finished =
        assertInstanceOf(
            JsonObject.class, assertInstanceOf(ReadResult.Accepted.class, parsed).value());
    return assertInstanceOf(JsonObject.class, finished.members().get("result"));
  }
}
