package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.index.IndexSites;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The stored apply belongs to amber. Every command starts inside bay.
class SharedDriftCommandTest {
  @TempDir Path root;
  private Path index;

  @BeforeEach
  void install() throws IOException {
    PlanHashTest.oneBoxWorld(root);
    var store = root.resolve(".ae-world");
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    var sibling = Files.createDirectory(root.resolve("amber"));
    Files.writeString(
        sibling.resolve("assembly.ae"),
        Files.readString(root.resolve("bay/assembly.ae")).replace("bay", "amber"));
    IndexSites.installSharedApply(root);
    index = store.resolve("ownership");
  }

  @Test
  void requiresAChoiceBeforeTakingTheLock() {
    var omitted = "index accept-drift --snapshot bda553";
    var commands =
        List.of(
            "ae index accept-drift --assembly amber --snapshot bda553",
            "ae index accept-drift --assembly bay --snapshot bda553");
    var text = run(1, omitted);
    var json = run(1, "--json " + omitted);
    for (var command : commands) {
      assertTrue(text.contains(command), text);
      assertTrue(json.contains(command), json);
    }
    var unknown = "index accept-drift --assembly other --snapshot bda553";
    for (var line : List.of(unknown, "--json " + unknown)) {
      var refusal = run(1, line);
      assertTrue(refusal.contains("Available assemblies: amber, bay."), refusal);
    }
    assertFalse(Files.exists(index.resolve("lock")));
    assertFalse(Files.exists(index.resolve("accepted")));
  }

  @Test
  void comparesEveryAssemblyAndRetiresOnlyTheNamedOne() {
    var diff = "index diff --snapshot bda553";
    var text = run(0, diff);
    assertTrue(text.contains("assembly amber, contributors amber.a"), text);
    var json = run(0, "--json " + diff);
    assertTrue(json.contains("\"assembly\":\"amber\",\"contributors\":[\"amber.a\"]"), json);
    assertFalse(Files.exists(index.resolve("lock")));
    assertEquals(
        "accepted: 0 records\n", run(0, "index accept-drift --assembly bay --snapshot bda553"));
    assertFalse(Files.exists(index.resolve("accepted")));
    assertEquals(text, run(0, diff));
    var accepted = run(0, "--json index accept-drift --assembly amber --snapshot bda553");
    assertEquals(
        """
        {"assembly":"amber","command":"index accept-drift","event":"started","snapshot":"bda553"}
        {"acceptance":"a-000000000001","accepted":1,"event":"finished"}
        """,
        accepted);
    assertTrue(Files.exists(index.resolve("accepted/a-000000000001.json")));
    assertEquals("agrees: 0 records\n", run(0, diff));
  }

  @Test
  void refusesMissingSiblingEvidenceBeforeChangingTheIndex() throws IOException {
    for (var name : List.of("receipt.json", "claims.json")) {
      var file = root.resolve(".ae-world/history/entries/r-000000000001").resolve(name);
      var original = Files.readAllBytes(file);
      Files.delete(file);
      assertDamagedEvidence(file, name.equals("receipt.json") ? "missing" : "must match");
      Files.write(file, original);
    }
  }

  @Test
  void refusesNoncanonicalSiblingReceiptsBeforeChangingTheIndex() throws IOException {
    var file = root.resolve(".ae-world/history/entries/r-000000000001/receipt.json");
    Files.writeString(file, "{}\n");
    assertDamagedEvidence(file, "not canonical");
  }

  @Test
  void identifiesTheDamagedSiblingCompanionBeforeChangingTheIndex() throws IOException {
    var entry = root.resolve(".ae-world/history/entries/r-000000000001");
    var claims = entry.resolve("claims.json");
    var original = Files.readAllBytes(claims);
    for (var damaged : List.of("{}\n", "{}")) {
      Files.writeString(claims, damaged);
      assertDamagedEvidence(claims, "wrong fingerprint");
    }
    Files.write(claims, original);
    var request = entry.resolve("request.json");
    Files.writeString(request, "{}\n");
    assertDamagedEvidence(request, "not canonical");
  }

  /// The receipt belongs to amber. A decision for bay must still prove amber's history.
  private void assertDamagedEvidence(Path file, String reason) throws IOException {
    var manifest = index.resolve("manifest.json");
    var before = Files.readAllBytes(manifest);
    var diff = run(0, "--json index diff --snapshot bda553");
    assertTrue(diff.contains("\"verdict\":\"not_checked\""), diff);
    var accept = run(1, "--json index accept-drift --assembly bay --snapshot bda553");
    assertTrue(accept.contains("\"event\":\"refused\""), accept);
    for (var result : List.of(diff, accept)) {
      assertTrue(result.contains("AE4407"), result);
      assertTrue(result.contains(root.relativize(file).toString().replace('\\', '/')), result);
      assertTrue(result.contains(reason), result);
    }
    assertArrayEquals(before, Files.readAllBytes(manifest));
    assertFalse(Files.exists(index.resolve("accepted")));
    assertFalse(Files.exists(index.resolve("pending.json")));
  }

  @Test
  void usesTheSoleAssemblyWhenOmitted() throws IOException {
    Files.delete(root.resolve("amber/assembly.ae"));
    Files.delete(root.resolve("amber"));
    assertEquals("accepted: 0 records\n", run(0, "index accept-drift --snapshot bda553"));
    assertFalse(Files.exists(index.resolve("accepted")));
  }

  @Test
  void reportsThePartialWriteAlongsideTheBlockedCell() {
    var result =
        new DriftAccepted(1, Optional.of("a-000000000001"), List.of("AE4410 amber.a, bay.b"));
    var text = render(Rendering.TEXT, result);
    assertEquals("AE4410 amber.a, bay.b\naccepted: 1 records in a-000000000001\n", text);
    var json = render(Rendering.JSON, result);
    assertEquals(
        """
        {"acceptance":"a-000000000001","accepted":1,"blocked":["AE4410 amber.a, bay.b"],"event":"refused"}
        """,
        json);
  }

  /// Render the same partial result in both streams.
  private static String render(Rendering rendering, DriftAccepted result) {
    var bytes = new ByteArrayOutputStream();
    var stream = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var events = new EventSink(rendering, InputStream.nullInputStream(), stream, stream);
    events.emit(new Event.Accepted(result));
    return bytes.toString(StandardCharsets.UTF_8);
  }

  /// Run the command from the sibling's directory and check its exit status.
  private String run(int status, String command) {
    var bytes = new ByteArrayOutputStream();
    var stream = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var exit = Ae.run(List.of(command.split(" ")), root.resolve("bay"), stream, stream);
    var output = bytes.toString(StandardCharsets.UTF_8);
    assertEquals(status, exit, output);
    return output;
  }
}
