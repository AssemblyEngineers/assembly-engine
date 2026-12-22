package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Solves an element in the worker from the digest of its data file, then plans it with a lowerer
/// that compares the saved digest with the one it reads itself.
class SolverDataFileDigestConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.filedigest";
  private static final String LOOK = "stone over dirt";

  @TempDir Path site;

  @Test
  void theSolverAndTheLowererReadOneDigestOfTheFile() throws Exception {
    install();
    solve();

    byte[] answer = Files.readAllBytes(site.resolve("data/solved/front.answer"));
    ByteBuffer payload = Engine.solvedPayload(answer, "answer");
    byte[] saved = new byte[payload.remaining()];
    payload.get(saved);
    assertArrayEquals(
        MessageDigest.getInstance("SHA-256").digest(LOOK.getBytes(StandardCharsets.UTF_8)), saved);
    assertInstanceOf(Outcome.Done.class, plan(), "the lowerer reads what the solver saved");

    Files.writeString(site.resolve("data/front.txt"), "stone over dirs");
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, plan());
    assertEquals(1, refused.findings().size(), refused::toString);
    var finding = refused.findings().getFirst();
    assertEquals(Code.SOLVED_DATA, finding.code());
    assertEquals(Cause.STALE, finding.cause());
  }

  @Test
  void theSolverReadsTheBytesOfALibrarysFileAndAnUpgradeThatKeepsThemKeepsTheAnswer()
      throws Exception {
    Fingerprint component = install();
    lockLibrary(component, LOOK, "first");
    Files.writeString(
        site.resolve("signs.ae"),
        """
        sign front {
          at = { min = [2, 64, 2] max = [2, 64, 2] }
          look = "fixture.looks:front.txt"
        }
        """);
    Files.writeString(site.resolve("data/front.txt"), "the site's own file");
    solve();

    byte[] answer = Files.readAllBytes(site.resolve("data/solved/front.answer"));
    ByteBuffer payload = Engine.solvedPayload(answer, "answer");
    byte[] saved = new byte[payload.remaining()];
    payload.get(saved);
    assertArrayEquals(
        MessageDigest.getInstance("SHA-256").digest(LOOK.getBytes(StandardCharsets.UTF_8)), saved);
    assertInstanceOf(Outcome.Done.class, plan(), "the lowerer reads what the solver saved");

    lockLibrary(component, LOOK, "second");
    assertInstanceOf(Outcome.Done.class, plan(), "the upgrade keeps the file's bytes");

    lockLibrary(component, "stone over dirs", "third");
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, plan());
    assertEquals(1, refused.findings().size(), refused::toString);
    var finding = refused.findings().getFirst();
    assertEquals(Code.SOLVED_DATA, finding.code());
    assertEquals(Cause.STALE, finding.cause());
  }

  /// Locks one version of the library `fixture.looks`, which ships `front.txt` and a note that
  /// makes each version's directory its own.
  private void lockLibrary(Fingerprint component, String look, String version) throws IOException {
    var files = new TreeMap<String, byte[]>();
    files.put("data/front.txt", look.getBytes(StandardCharsets.UTF_8));
    files.put("data/version.txt", version.getBytes(StandardCharsets.UTF_8));
    files.put("library.json", "{\"uses\": []}\n".getBytes(StandardCharsets.UTF_8));
    String listing =
        files.entrySet().stream()
            .map(file ->
                "[\"" + file.getKey() + "\",\"" + Fingerprint.of(file.getValue()).text() + "\"]")
            .collect(Collectors.joining(",", "[", "]"));
    Fingerprint library = Fingerprint.of(listing.getBytes(StandardCharsets.UTF_8));

    Path directory = site.resolve(".ae/libraries").resolve(library.digits());
    for (var file : files.entrySet()) {
      Path path = directory.resolve(file.getKey());
      Files.createDirectories(path.getParent());
      Files.write(path, file.getValue());
    }
    lock(component, "{\"fixture.looks\":\"" + library.text() + "\"}");
  }

  private void lock(Fingerprint component, String libraries) throws IOException {
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\""
            + COMPONENT
            + "\":\""
            + component.text()
            + "\"},"
            + "\"libraries\":"
            + libraries
            + "}\n");
  }

  private void solve() throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals("", run.err());
    assertEquals(ExitCode.FINISHED, run.exit(), run.out());
    List<JsonNode> events = run.out().lines().map(JSON::readTree).toList();
    var review = events.getLast().path("review");
    assertEquals(1, review.size(), run.out());
    var offers = List.of(new StaleAcceptance.Offer("front", review.get(0)));
    assertTrue(StaleAcceptance.refusal(site, offers).isEmpty());
    StaleAcceptance.commit(offers);
  }

  private Outcome<?> plan() throws Exception {
    var inputs = StaleRun.inputs(site);
    return new Engine(site).plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
  }

  /// Writes the site with the component locked and no library, and gives the component's
  /// fingerprint.
  private Fingerprint install() throws IOException {
    byte[] authoring = FixtureZip.write(List.of(classEntry("authoring/Entry")));
    var descriptor =
        """
        {"id":"fixture.filedigest","api":"0.5.24","entry":"fixture.filedigest.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.4",
         "entry":"fixture.filedigest.authoring.Entry","exports":[]}}
        """;
    var entries = new ArrayList<FixtureZip.Entry>();
    entries.add(classEntry("engine/Entry"));
    entries.add(classEntry("engine/Entry$Signs"));
    entries.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint print = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    lock(print, "{}");
    writeSite();
    return print;
  }

  private void writeSite() throws IOException {
    PendingSolveSite.installStored(site);
    Files.writeString(
        site.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["fixture.filedigest"]
        }
        """);
    Files.writeString(
        site.resolve("signs.ae"),
        "sign front { at = { min = [2, 64, 2] max = [2, 64, 2] } look = \"front.txt\" }\n");
    Files.createDirectories(site.resolve("data"));
    Files.writeString(site.resolve("data/front.txt"), LOOK);
  }

  private static FixtureZip.Entry classEntry(String name) throws IOException {
    String path = "fixture/filedigest/" + name + ".class";
    try (var input =
        Objects.requireNonNull(
            SolverDataFileDigestConformanceTest.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
