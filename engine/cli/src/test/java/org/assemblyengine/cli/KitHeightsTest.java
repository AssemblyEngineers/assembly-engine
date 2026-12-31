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
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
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
    checkHeights(KIT, ".ae", "ae.lock");
  }

  @Test
  void interruptedConversionFencesOrdinaryKitsAtAndBelowTheRoot() throws IOException {
    var root = Files.createDirectory(site.resolve("yard"));
    var child = Files.createDirectory(root.resolve("bay"));
    for (var directory : List.of(root, child)) {
      Files.createDirectories(directory.resolve(KIT).getParent());
      Files.copy(FIXTURES.resolve("kits/surfaces/kit.aekit"), directory.resolve(KIT));
    }
    var marker = Files.writeString(root.resolve(".ae-conversion"), ".yard.ae-conversion");
    assertInterrupted(root, KIT);
    assertInterrupted(child, KIT);
    Files.delete(marker);
    Files.createDirectory(site.resolve(".yard.ae-conversion.complete"));
    assertInterrupted(root, KIT);
    assertInterrupted(child, KIT);
  }

  @Test
  void worldHeightsUseTheAssemblyAndWorldStore() throws IOException {
    Files.writeString(site.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.writeString(
        Files.createDirectory(site.resolve("bay")).resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.writeString(
        Files.createDirectory(site.resolve(".ae-world")).resolve("format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(site.resolve("ae.lock"), "invalid");
    Files.writeString(
        Files.createDirectories(site.resolve("data/kits")).resolve("sample.aekit"), "invalid");
    Files.writeString(
        Files.createDirectories(site.resolve(".ae/registry")).resolve("bad.json"), "invalid");
    checkHeights("bay/" + KIT, ".ae-world", "world.lock");
    Files.writeString(site.resolve(".ae-conversion"), "pending");
    assertInterrupted(site, "bay/" + KIT);
    assertInterrupted(site.resolve("bay"), "bay/" + KIT);
  }

  /// Even a readable kit must yield the recovery diagnostic while the transaction is fenced.
  private static void assertInterrupted(Path directory, String path) {
    var output = new ByteArrayOutputStream();
    var stream = new PrintStream(output, true, StandardCharsets.UTF_8);
    int exit = Ae.run(List.of("--json", "kit", "heights", path), directory, stream, stream);
    String text = output.toString(StandardCharsets.UTF_8);
    assertEquals(ExitCode.REFUSED.status(), exit, text);
    assertTrue(text.contains("Run ae world recover."), text);
  }

  /// The two layouts produce the same answer with their own visible kit paths.
  private void checkHeights(String path, String store, String lock) throws IOException {
    var fixture = FIXTURES.resolve("kits/surfaces");
    var dump = CanonicalJson.readValue(Files.readAllBytes(fixture.resolve("registry.json")));
    var bytes = CanonicalJson.write(assertInstanceOf(ReadResult.Accepted.class, dump).value());
    var digest = Fingerprint.of(bytes).digits();
    Files.write(
        Files.createDirectories(site.resolve(store + "/registry")).resolve(digest + ".json"),
        bytes);
    Files.createDirectories(site.resolve(path).getParent());
    Files.copy(fixture.resolve("kit.aekit"), site.resolve(path));
    Files.writeString(site.resolve(lock), "{\"components\":{},\"libraries\":{}}");
    var args =
        List.of(
            "--json",
            "kit",
            "heights",
            path,
            "--registry",
            digest,
            "--role",
            "top",
            "--height",
            "4/3");
    var result = result(run(args));
    var expected =
        CanonicalJson.readValue(
            Files.readAllBytes(FIXTURES.resolve("surface-heights/result.json")));
    var golden =
        assertInstanceOf(
            JsonObject.class, assertInstanceOf(ReadResult.Accepted.class, expected).value());
    var fields = new LinkedHashMap<>(golden.members());
    fields.put("path", new JsonString(path));
    assertEquals(new JsonObject(fields), result);
    assertTrue(run(args.subList(1, args.size())).contains("difference +1/6"));
    var unverified = result(run(List.of("--json", "kit", "heights", path)));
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
