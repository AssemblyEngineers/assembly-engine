package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A part finding ends every way of reading the components of a site, not only a load, with the
/// findings the conformance fixtures give for a load. The fixtures run a load alone.
class ComponentPartsTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring");

  @TempDir Path site;

  @Test
  void aReadOfBlockPackDataRefusesAPartFindingAsALoadDoes() throws IOException {
    Path site = FIXTURES.resolve("undeclared-part");

    var refused = (Outcome.Refused<?>) ComponentRegistry.read(site);

    assertEquals(expected(site), lines(refused.findings()));
  }

  @Test
  void anEditorInspectionRefusesAPartFindingAsALoadDoes() throws IOException {
    Path site = FIXTURES.resolve("missing-part");

    try (var inspection = ComponentRegistry.inspect(site)) {
      var refused = (Outcome.Refused<?>) inspection.outcome();

      assertEquals(expected(site), lines(refused.findings()));
    }
  }

  @Test
  void aPartFindingIsTheCodeOfPartsAndNamesTheComponentAtItsJar() throws IOException {
    Path site = FIXTURES.resolve("missing-part");

    var refused = (Outcome.Refused<?>) ComponentRegistry.load(site);

    Finding first = refused.findings().getFirst();
    assertEquals(Code.LOCK_PART, first.code());
    assertEquals(
        "The parts of the component fixture.no_studio are not as its component.json declares them:"
            + " missing_part.",
        first.message());
    assertInstanceOf(Place.WholeFile.class, first.place());
  }

  // A block pack the registry refuses beside a component with a missing part: the load, the read
  // and the editor's inspection give the part finding alone. The same pack without the other
  // component gives its own finding, so it is the part finding that ends the load first.
  @Test
  void aPartFindingIsGivenWithNoBlockPackFindingBesideIt() throws IOException {
    Fingerprint pack =
        install(
            "example.bad_pack",
            "",
            org.assemblyengine.engine.registry.recordsfield.Entry.class,
            "{");
    Fingerprint part =
        install(
            "example.no_part",
            ", \"authoring\": {\"api\": \"0.1.0\", \"entry\": \"a.Tools\", \"exports\": []}",
            org.assemblyengine.engine.registry.choicefeature.Entry.class,
            null);

    lock("\"example.bad_pack\": \"" + pack + "\"");
    var alone = (Outcome.Refused<?>) ComponentRegistry.load(site);
    assertEquals(
        List.of("AE8010 not_a_value " + path(pack) + " example.bad_pack"), lines(alone.findings()));

    lock("\"example.bad_pack\": \"" + pack + "\", \"example.no_part\": \"" + part + "\"");
    List<String> expected = List.of("AE8021 missing_part " + path(part) + " example.no_part");
    assertEquals(expected, lines(((Outcome.Refused<?>) ComponentRegistry.load(site)).findings()));
    assertEquals(expected, lines(((Outcome.Refused<?>) ComponentRegistry.read(site)).findings()));
    try (var inspection = ComponentRegistry.inspect(site)) {
      assertEquals(expected, lines(((Outcome.Refused<?>) inspection.outcome()).findings()));
    }
  }

  private static String path(Fingerprint fingerprint) {
    return ".ae/components/" + fingerprint.digits() + ".jar";
  }

  private void lock(String components) throws IOException {
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\": {" + components + "}, \"libraries\": {}}",
        StandardCharsets.UTF_8);
  }

  // Writes the jar of a component whose one class is a test class, with the given members added to
  // its `component.json` and the given `families.json` when it is a block pack.
  private Fingerprint install(String id, String members, Class<?> entry, String families)
      throws IOException {
    String binaryName = entry.getName();
    var jar = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(jar)) {
      stored(
          zip,
          "component.json",
          ("{\"id\": \""
                  + id
                  + "\", \"api\": \"0.5.0\", \"requires\": [], \"exports\": [], \"entry\": \""
                  + binaryName
                  + "\""
                  + members
                  + "}")
              .getBytes(StandardCharsets.UTF_8));
      stored(zip, binaryName.replace('.', '/') + ".class", classFile(entry));
      if (families != null) {
        stored(zip, "families.json", families.getBytes(StandardCharsets.UTF_8));
      }
    }

    byte[] bytes = jar.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Files.write(
        Files.createDirectories(site.resolve(".ae").resolve("components"))
            .resolve(fingerprint.digits() + ".jar"),
        bytes);
    return fingerprint;
  }

  private static byte[] classFile(Class<?> type) throws IOException {
    try (var in = type.getResourceAsStream(type.getSimpleName() + ".class")) {
      return Objects.requireNonNull(in, "the class is on the test classpath").readAllBytes();
    }
  }

  private static void stored(ZipOutputStream zip, String name, byte[] data) throws IOException {
    var crc = new CRC32();
    crc.update(data);

    var entry = new ZipEntry(name);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(data.length);
    entry.setCompressedSize(data.length);
    entry.setCrc(crc.getValue());

    zip.putNextEntry(entry);
    zip.write(data);
    zip.closeEntry();
  }

  private static List<String> expected(Path site) throws IOException {
    return Files.readString(site.resolve("findings.txt"), StandardCharsets.UTF_8).lines().toList();
  }

  private static List<String> lines(List<Finding> findings) {
    return findings.stream()
        .map(finding ->
            finding.code().text()
                + " "
                + finding.cause().text()
                + " "
                + ((Place.WholeFile) finding.place()).path()
                + " "
                + ((Finding.Named) finding).name())
        .toList();
  }
}
