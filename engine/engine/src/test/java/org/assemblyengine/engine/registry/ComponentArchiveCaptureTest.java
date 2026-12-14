package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Archive bytes can be shared across lock entries, but their ids and package claims are distinct.
class ComponentArchiveCaptureTest {
  @TempDir Path site;

  @Test
  void anEditorCaptureRechecksAnArchiveForEachIdAndRetainsItsOriginalBytes() throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "components", "fresh-load");
    Map<String, String> locked =
        ComponentRegistry.capturedComponents(Files.readAllBytes(fixture.resolve(Lock.FILE)));
    var fingerprint = new Fingerprint(locked.get("fixture.fresh"));
    byte[] original = Files.readAllBytes(fixture.resolve(Jar.path(fingerprint)));
    Path jar = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(jar.getParent());
    Files.write(jar, original);
    Files.write(
        site.resolve(Lock.FILE),
        lock(Map.entry("fixture.fresh", fingerprint), Map.entry("alias.first", fingerprint)));

    var session = new ComponentRegistry.Session();
    try (var capture = session.inspect(site)) {
      assertEquals(
          List.of(finding(Cause.WRONG_ID, "alias.first", fingerprint)),
          findings(capture.outcome()));
      assertEquals(Set.of(Jar.path(fingerprint)), capture.jarBytes().keySet());
      assertEquals(Set.of(), capture.absentJars());

      byte[] replacement = {1, 2, 3};
      Files.write(jar, replacement);
      try (var newer = session.inspect(site)) {
        assertEquals(
            List.of(
                finding(Cause.FINGERPRINT_MISMATCH, "alias.first", fingerprint),
                finding(Cause.FINGERPRINT_MISMATCH, "fixture.fresh", fingerprint)),
            findings(newer.outcome()));
        assertArrayEquals(replacement, newer.jarBytes().get(Jar.path(fingerprint)));
      }
      assertArrayEquals(original, capture.jarBytes().get(Jar.path(fingerprint)));
    }
  }

  @Test
  void reservedSegmentsPrecedeSharedSegmentsAndArchiveRefusalsEvenInAnEditorCapture()
      throws IOException {
    byte[] broken = {1, 2, 3};
    Fingerprint present = Fingerprint.of(broken);
    Fingerprint absent = Fingerprint.of(new byte[] {4});
    Path jar = site.resolve(Jar.path(present));
    Files.createDirectories(jar.getParent());
    Files.write(jar, broken);
    Files.write(
        site.resolve(Lock.FILE), lock(Map.entry("a.core", present), Map.entry("b.core", absent)));

    var expected =
        Stream.of(
                finding(Cause.RESERVED_SEGMENT, "a.core", present),
                finding(Cause.RESERVED_SEGMENT, "b.core", absent))
            .sorted(Comparator.comparing(finding -> ((Place.WholeFile) finding.place()).path()))
            .toList();
    assertEquals(expected, findings(ComponentRegistry.read(site)));
    try (var capture = ComponentRegistry.inspect(site)) {
      assertEquals(expected, findings(capture.outcome()));
      assertArrayEquals(broken, capture.jarBytes().get(Jar.path(present)));
      assertEquals(Set.of(Jar.path(absent)), capture.absentJars());
    }
  }

  @Test
  void aComponentWithTwoContestedPackagesCountsForBothBeforeClassAndPartChecks()
      throws IOException {
    byte[] a = archive("test.a", List.of("one"));
    byte[] b = archive("test.b", List.of("one", "two"));
    byte[] c = archive("test.c", List.of("two"));
    var first = Map.entry("test.a", Fingerprint.of(a));
    var middle = Map.entry("test.b", Fingerprint.of(b));
    var last = Map.entry("test.c", Fingerprint.of(c));
    var archives = Map.of(first.getValue(), a, middle.getValue(), b, last.getValue(), c);
    var expected =
        List.of(first, middle, last).stream()
            .sorted(Map.Entry.comparingByValue(Comparator.comparing(Fingerprint::text)))
            .map(entry -> finding(Cause.SHADOWS_COMPONENT, entry.getKey(), entry.getValue()))
            .toList();

    assertEquals(
        expected,
        findings(
            ComponentRegistry.read(
                site, new ComponentRegistry.Candidate(lock(first, middle, last), archives))));
    assertEquals(
        expected,
        findings(
            ComponentRegistry.read(
                site, new ComponentRegistry.Candidate(lock(last, middle, first), archives))));
  }

  @SafeVarargs
  private static byte[] lock(Map.Entry<String, Fingerprint>... entries) {
    var components = new StringJoiner(",", "{\"components\":{", "},\"libraries\":{}}");
    for (var entry : entries) {
      components.add("\"%s\":\"%s\"".formatted(entry.getKey(), entry.getValue().text()));
    }
    return components.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static List<Finding> findings(Outcome<?> result) {
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, result);
    return refused.findings();
  }

  private static Finding.Named finding(Cause cause, String id, Fingerprint fingerprint) {
    return new Finding.Named(
        Code.LOCK_COMPONENT, cause, new Place.WholeFile(Jar.path(fingerprint)), id);
  }

  private static byte[] archive(String id, List<String> packages) throws IOException {
    String descriptor =
        """
        {"id":"%s","api":"0.5.0","requires":[],"exports":[],"entry":"%s.Entry",
         "studio":{"api":"0.1.0","entry":"studio.Entry"}}
        """
            .formatted(id, packages.getFirst());
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      entry(zip, "component.json", descriptor.getBytes(StandardCharsets.UTF_8));
      // Reaching a class or part check would produce a different refusal.
      for (String name : packages) entry(zip, name + "/Entry.class", new byte[] {0});
    }
    return bytes.toByteArray();
  }

  private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTimeLocal(LocalDateTime.of(1980, 1, 1, 0, 0));
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }
}
