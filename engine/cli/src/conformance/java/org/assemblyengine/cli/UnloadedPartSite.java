package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// A world with one sound component and a design it solves, whose lock takes a second component
/// with an authoring part that cannot be loaded, as an `ae` that did not ask for that when it added
/// a component, or could not, would have.
final class UnloadedPartSite {
  private static final ObjectMapper JSON = new ObjectMapper();

  private final Path root;
  private final String snapshot;

  private UnloadedPartSite(Path root, String snapshot) {
    this.root = root;
    this.snapshot = snapshot;
  }

  /// Makes the world. Its snapshot is taken before a second component is locked, since a solve pins
  /// what the world held.
  static UnloadedPartSite in(Path temp) throws IOException {
    Path site = Files.createDirectory(temp.resolve("site"));
    FreshSolvesConformanceTest.prepare(site);
    FreshSolvesConformanceTest.install(site, "Entry", "Entry");
    Files.writeString(site.resolve("bay/traces.ae"), "trace a {}\ntrace b {}\n");
    site = site.toRealPath();
    return new UnloadedPartSite(site, StaleRun.inputs(site).snapshot().orElseThrow().digits());
  }

  Path root() {
    return root;
  }

  /// A component jar with an authoring part of the given classes, each named as a path without
  /// `.class`. Its part of the engine registers nothing.
  static byte[] component(String id, String level, String authoring, List<String> partClasses)
      throws IOException {
    String descriptor =
        """
        {"id":"%s","api":"0.5.25","requires":[],"exports":[],
         "entry":"fixture.newer.engine.Entry","authoring":{"api":"%s",
         "entry":"%s","exports":[]}}
        """
            .formatted(id, level, authoring);
    var classes = new ArrayList<FixtureZip.Entry>();
    for (String type : partClasses) classes.add(compiled(type));
    return FixtureZip.write(
        List.of(
            compiled("fixture/newer/engine/Entry"),
            new FixtureZip.Entry(
                "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(FixtureZip.write(classes))),
            new FixtureZip.Entry(
                "component.json",
                new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
  }

  private static FixtureZip.Entry compiled(String type) throws IOException {
    String path = type + ".class";
    try (var stream =
        Objects.requireNonNull(UnloadedPartSite.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(stream.readAllBytes()));
    }
  }

  /// Stores the jar and locks it beside the sound component. Returns where the jar is stored,
  /// relative to the world.
  String lock(String id, byte[] jar) throws IOException {
    var print = Fingerprint.of(jar);
    String stored = ".ae-world/components/" + print.digits() + ".jar";
    Files.write(root.resolve(stored), jar);
    String lock = Files.readString(root.resolve("world.lock"));
    Files.writeString(
        root.resolve("world.lock"),
        lock.replace("},\"libraries\"", ",\"" + id + "\":\"" + print.text() + "\"},\"libraries\""));
    return stored;
  }

  /// Runs the solve of the target, with options of `ae` itself before the command.
  CaseFiles.Run solve(List<String> options, String... target) throws IOException {
    var arguments = new ArrayList<>(options);
    arguments.addAll(List.of("solve", "--assembly", "bay"));
    arguments.addAll(List.of(target));
    arguments.addAll(List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY));
    return CaseFiles.run(arguments, root);
  }

  /// The findings a refused solve of the target gives to a program.
  JsonNode refused(String... target) throws IOException {
    var run = solve(List.of("--json"), target);
    assertEquals(1, run.status(), run::printed);
    var findings = JSON.createArrayNode();
    for (String line : run.out().lines().toList()) {
      JSON.readTree(line).path("findings").forEach(findings::add);
    }
    return findings;
  }

  /// The findings the list of pending solves gives for the elements no part was loaded for.
  JsonNode pending(Path log) throws Exception {
    var inputs = StaleRun.inputs(root);
    var stored =
        List.of("--snapshot", snapshot, "--registry", inputs.registry().orElseThrow().digits());
    try (var session = PendingSolveSession.start(root, stored, log)) {
      session.status();
      JsonNode reply = session.reply("ae/job/pending", JSON.getNodeFactory().missingNode());
      JsonNode result = reply.path("result");
      // The elements are still pending, and with no part loaded none of them has a solver.
      assertEquals(2, result.path("pending").size(), reply::toString);
      assertTrue(result.path("pending").get(0).path("solver").isMissingNode(), reply::toString);
      session.shutdown();
      return result.path("refused");
    }
  }

  /// Checks that the findings are the one AE8022 that names the component and its stored jar.
  static void assertNamed(
      JsonNode findings, String id, String cause, String reason, String stored) {
    assertEquals(1, findings.size(), findings::toString);
    JsonNode finding = findings.get(0);
    assertEquals("AE8022", finding.path("code").asString(), findings::toString);
    assertEquals(cause, finding.path("cause").asString(), findings::toString);
    assertEquals(
        "The authoring part of " + id + " cannot be loaded: " + cause + ": " + reason,
        finding.path("message").asString(),
        findings::toString);
    assertTrue(finding.toString().contains(stored), findings::toString);
  }
}
