package org.assemblyengine.engine.registry;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ComponentSource;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.distribution.ComponentAdder;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The API promise belongs to the archive, even when its library is absent from the lock.
class TemplateLibraryTest {
  private static final String PREFIX = "META-INF/assembly/library/";
  private static final String DEFINITION = "template chime tune(note) { tone = $note }";
  private static final String ROWS = "chime song = tune { each first(note = 2) {} }";

  @TempDir Path site;

  @Test
  void refusesBeforePublicationInstallationOrRegistration() throws IOException {
    byte[] jar = archive("0.5.32", "notes/tune.ae", DEFINITION);
    var fingerprint = Fingerprint.of(jar);
    byte[] lock =
        """
        {"components":{"sample.music":"%s"},"libraries":{}}
        """
            .formatted(fingerprint.text())
            .getBytes(UTF_8);
    var candidate = new ComponentRegistry.Candidate(lock, Map.of(fingerprint, jar));
    assertTemplateRefusal(ComponentRegistry.read(site, candidate));
    assertTemplateRefusal(add(jar));
    assertFalse(Files.exists(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(Jar.path(fingerprint))));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));

    Path installed = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(installed.getParent());
    Files.write(installed, jar);
    Files.write(site.resolve("ae.lock"), lock);
    assertTemplateRefusal(ComponentRegistry.load(site));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"0.0.0", "0.4.0", "0.4.999999999", "0.5.32", "0.5.33", "0.5.34", "0.5.35"})
  void aSharedSegmentCannotHideTheLevelDuringRepair(String api) throws IOException {
    byte[] jar = archive(api, "tune.ae", DEFINITION);
    byte[] before = pinWithSharedSegment(jar);
    assertTemplateRefusal(add(jar));
    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.5.36", "0.5.37", "0.6.0", "1.0.0"})
  void sufficientLevelsPreserveTheExistingSegmentException(String api) throws IOException {
    byte[] jar = archive(api, "tune.ae", DEFINITION);
    pinWithSharedSegment(jar);
    assertInstanceOf(Outcome.Done.class, add(jar));
  }

  @Test
  void aSharedSegmentStillAllowsRepairOfAnOrdinaryLibrary() throws IOException {
    byte[] jar = archive("0.5.32", "tune.ae", "template tint {}");
    pinWithSharedSegment(jar);
    assertInstanceOf(Outcome.Done.class, add(jar));
    var library = CarriedLibrary.of(jar).orElseThrow();
    assertTrue(Files.readString(site.resolve("ae.lock")).contains(library.fingerprint().text()));
    assertTrue(Files.exists(site.resolve(".ae/libraries")));
  }

  private byte[] pinWithSharedSegment(byte[] jar) throws IOException {
    var fingerprint = Fingerprint.of(jar);
    Path installed = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(installed.getParent());
    Files.write(installed, jar);
    byte[] lock =
        """
        {"components":{"sample.music":"%s","other.music":"%s"},"libraries":{}}
        """
            .formatted(fingerprint.text(), Fingerprint.of(new byte[0]).text())
            .getBytes(UTF_8);
    Files.write(site.resolve("ae.lock"), lock);
    return lock;
  }

  @Test
  void aCallAloneRequiresTheLevelEvenInsideARecord() throws IOException {
    assertTemplateRefusal(
        add(archive("0.5.33", "site.ae", "chime song { notes = [{ chime lead = tune }] }")));
  }

  @Test
  void acceptsTheFirstLevelThatReadsTemplates() throws IOException {
    assertInstanceOf(Outcome.Done.class, add(archive("0.5.36", "tune.ae", DEFINITION)));
  }

  @Test
  void namedRowsRequireTheirOwnLevelBeforeInstallationOrRegistration() throws IOException {
    byte[] jar = archive("0.5.36", "notes/song.ae", ROWS);
    var fingerprint = Fingerprint.of(jar);
    byte[] lock =
        """
        {"components":{"sample.music":"%s"},"libraries":{}}
        """
            .formatted(fingerprint.text())
            .getBytes(UTF_8);
    var candidate = new ComponentRegistry.Candidate(lock, Map.of(fingerprint, jar));
    assertRowRefusal(ComponentRegistry.read(site, candidate));
    assertRowRefusal(add(jar));
    assertFalse(Files.exists(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(Jar.path(fingerprint))));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));

    Path installed = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(installed.getParent());
    Files.write(installed, jar);
    Files.write(site.resolve("ae.lock"), lock);
    assertRowRefusal(ComponentRegistry.load(site));
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.5.35", "0.5.36"})
  void repairCannotHideTheLevelForNestedRows(String api) throws IOException {
    String nested = "chime song { pulse high = tune { each west {} } }";
    byte[] jar = archive(api, "notes/song.ae", nested);
    byte[] before = pinWithSharedSegment(jar);
    assertRowRefusal(add(jar));
    assertArrayEquals(before, Files.readAllBytes(site.resolve("ae.lock")));
    assertFalse(Files.exists(site.resolve(".ae/libraries")));
  }

  @Test
  void acceptsTheFirstLevelThatReadsNamedRows() throws IOException {
    assertInstanceOf(Outcome.Done.class, add(archive("0.5.37", "notes/song.ae", ROWS)));
  }

  @Test
  void anOrdinaryEachMemberDoesNotRaiseTheTemplateLevel() throws IOException {
    String design = "template template ink { each = 2 } template pale = ink";
    assertInstanceOf(Outcome.Done.class, add(archive("0.5.36", "notes/tint.ae", design)));
  }

  @Test
  void acceptsAnOlderLibraryWithOrdinaryNamesAndData() throws IOException {
    String design =
        """
        # template chime tune {}
        template tint {
          template = tune
          each = "chime lead = tune"
        }
        """;
    assertInstanceOf(Outcome.Done.class, add(archive("0.5.24", "tint.ae", design)));
  }

  private Outcome<?> add(byte[] jar) throws IOException {
    Files.write(site.resolve("music.jar"), jar);
    return new ComponentAdder(site, Duration.ofSeconds(1))
        .add(new ComponentSource.Files(List.of("music.jar")), _ -> Optional.empty());
  }

  private static void assertTemplateRefusal(Outcome<?> result) {
    assertLevelRefusal(result, "0.5.36");
  }

  private static void assertRowRefusal(Outcome<?> result) {
    assertLevelRefusal(result, "0.5.37");
  }

  private static void assertLevelRefusal(Outcome<?> result, String required) {
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, result);
    assertEquals(1, refused.findings().size());
    var finding = refused.findings().getFirst();
    assertEquals("AE8006", finding.code().text());
    String message = finding.message();
    assertTrue(message.contains("sample.music"), message);
    assertTrue(message.contains(required), message);
    assertTrue(message.contains("component.json"), message);
    assertTrue(message.contains("rebuild"), message);
  }

  private static byte[] archive(String api, String path, String design) throws IOException {
    String name = Entry.class.getName();
    String descriptor =
        """
        {"id":"sample.music","api":"%s","requires":[],"exports":[],"entry":"%s"}
        """
            .formatted(api, name);
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      write(zip, "component.json", descriptor);
      zip.putNextEntry(new ZipEntry(name.replace('.', '/') + ".class"));
      try (var in = Entry.class.getResourceAsStream("TemplateLibraryTest$Entry.class")) {
        Objects.requireNonNull(in).transferTo(zip);
      }
      zip.closeEntry();
      write(zip, PREFIX + "library.json", "{\"uses\":[]}");
      write(zip, PREFIX + "data/sample.ae", ROWS);
      write(zip, PREFIX + "sample.txt", DEFINITION);
      write(zip, PREFIX + path, design);
    }
    return bytes.toByteArray();
  }

  private static void write(ZipOutputStream zip, String name, String text) throws IOException {
    zip.putNextEntry(new ZipEntry(name));
    zip.write(text.getBytes(UTF_8));
    zip.closeEntry();
  }

  /// A refused archive must never reach component registration.
  public static final class Entry implements Component {
    @Override
    public void register(Registry registry) {
      throw new AssertionError("The archive must be checked before registration");
    }
  }
}
