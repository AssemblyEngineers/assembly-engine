package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Solves an element in the worker from the digest of its data file, then plans it with a lowerer
/// that compares the saved digest with the one it reads itself.
class VersionProbeConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.filedigest";
  private static final String LOOK = "stone over dirt";

  @TempDir Path site;

  @Test
  void ownerRelease() throws Exception {
    check(COMPONENT, true, false);
  }

  @Test
  void unrelatedRelease() throws Exception {
    check("test.cover", true, false);
  }

  @Test
  void unusedRelease() throws Exception {
    check("test.cover", false, false);
  }

  @Test
  void ownerDescriptorAndRelease() throws Exception {
    check(COMPONENT, true, true);
  }

  private void check(String changed, boolean used, boolean floor) throws Exception {
    var owner = install();
    var other = LinkSite.install(site, "test.cover", "");
    var world = site.resolve("world.ae");
    if (used) {
      Files.writeString(world, Files.readString(world).replace("]", ", \"test.cover\"]"));
    }
    var lock = site.resolve("world.lock");
    Files.writeString(lock, Files.readString(lock).replace(
        "\"components\":{", "\"components\":{\"test.cover\":\"" + other.text() + "\","));
    var original = changed.equals(COMPONENT) ? owner : other;
    var first = release(original, "1.0.0", false);
    solve();
    assertInstanceOf(Outcome.Done.class, plan());
    assertEquals(0, jobs());
    var file = site.resolve("bay/data/solved/front.answer");
    byte[] answer = Files.readAllBytes(file);
    var next = release(first, "1.0.1", floor);
    assertTrue(!first.equals(next));
    var result = plan();
    int count = jobs();
    assertArrayEquals(answer, Files.readAllBytes(file));
    assertInstanceOf(Outcome.Done.class, result, () -> "jobs=" + count + " " + result);
    assertEquals(0, count);
  }

  private int jobs() throws Exception {
    var run = StaleRun.run(site, Rendering.JSON, StaleRun.Interruption.NONE);
    assertEquals(ExitCode.FINISHED, run.exit(), run.out());
    return (int) run.out().lines().map(JSON::readTree)
        .filter(event -> "job".equals(event.path("event").stringValue())).count();
  }

  private Fingerprint release(Fingerprint previous, String version, boolean floor) throws IOException {
    var dir = site.resolve(".ae-world/components");
    var entries = new ArrayList<FixtureZip.Entry>();
    String manifest = "Manifest-Version: 1.0\r\nImplementation-Version: " + version + "\r\n\r\n";
    entries.add(new FixtureZip.Entry("META-INF/MANIFEST.MF",
        new FixtureZip.Bytes(manifest.getBytes(StandardCharsets.UTF_8))));
    try (var zip = new java.util.zip.ZipInputStream(
        Files.newInputStream(dir.resolve(previous.digits() + ".jar")))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        String name = entry.getName();
        if (name.equals("META-INF/MANIFEST.MF")) continue;
        byte[] bytes = zip.readAllBytes();
        if (floor && name.equals("component.json")) {
          bytes = new String(bytes, StandardCharsets.UTF_8)
              .replace("\"requires\":", "\"compatibleSince\":\"1.0.1\",\"requires\":")
              .getBytes(StandardCharsets.UTF_8);
        }
        entries.add(new FixtureZip.Entry(name, new FixtureZip.Bytes(bytes)));
      }
    }
    byte[] jar = FixtureZip.write(entries);
    var next = Fingerprint.of(jar);
    Files.write(dir.resolve(next.digits() + ".jar"), jar);
    var lock = site.resolve("world.lock");
    Files.writeString(lock, Files.readString(lock).replace(previous.text(), next.text()));
    return next;
  }

  private void lock(Fingerprint component, String libraries) throws IOException {
    Files.writeString(
        site.resolve("world.lock"),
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
    var set = StaleAcceptance.WorldReview.read(site, offers);
    assertTrue(set.check().isEmpty());
    set.commit();
  }

  private Outcome<?> plan() throws Exception {
    var inputs = StaleRun.inputs(site);
    return new Engine(org.assemblyengine.engine.WorldLayout.open(site))
        .plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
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
    var store = PendingSolveSite.installWorld(site, "\"" + COMPONENT + "\"");
    Path components = Files.createDirectories(store.resolve("components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    lock(print, "{}");
    writeSite();
    return print;
  }

  private void writeSite() throws IOException {
    Files.writeString(
        site.resolve("bay/signs.ae"),
        "sign front { at = { min = [2, 64, 2] max = [2, 64, 2] } look = \"front.txt\" }\n");
    Files.createDirectories(site.resolve("bay/data"));
    Files.writeString(site.resolve("bay/data/front.txt"), LOOK);
  }

  private static FixtureZip.Entry classEntry(String name) throws IOException {
    String path = "fixture/filedigest/" + name + ".class";
    try (var input =
        Objects.requireNonNull(
            VersionProbeConformanceTest.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
