package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Competing failures retain their established precedence in registry reads.
class RegistryReadOrderTest {
  @TempDir Path site;

  @Test
  void manifestPrecedesVersionedEntryAndDescriptor() throws IOException {
    byte[] jar =
        jar(
            Map.of(
                "META-INF/MANIFEST.MF",
                "bad line\n",
                "META-INF/versions/9/a",
                "",
                "component.json",
                "{"));
    Fingerprint fingerprint = install(jar);

    assertEquals(
        Cause.INVALID_MANIFEST,
        assertInstanceOf(
                Reading.Refused.class,
                Jar.inspect(site, "example.a", fingerprint, Set.of()).result())
            .refusal()
            .cause());
  }

  @Test
  void fingerprintPrecedesInvalidZip() throws IOException {
    Fingerprint locked = Fingerprint.of("locked bytes".getBytes(StandardCharsets.UTF_8));
    byte[] bytes = "not a zip".getBytes(StandardCharsets.UTF_8);
    Path file = site.resolve(Jar.path(locked));
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);

    assertInstanceOf(Reading.Refused.class, Zip.read(bytes));
    assertEquals(
        Cause.FINGERPRINT_MISMATCH,
        assertInstanceOf(
                Reading.Refused.class, Jar.inspect(site, "example.a", locked, Set.of()).result())
            .refusal()
            .cause());
  }

  @Test
  void zipChecksEachRuleAcrossEntriesBeforeTheNext() throws IOException {
    byte[] bytes = jar(Map.of("a", "one", "b", "two"));
    int firstCentral = signature(bytes, 0x02014b50, 0);
    int secondCentral = signature(bytes, 0x02014b50, firstCentral + 4);
    int secondLocal = littleEndian(bytes, secondCentral + 42);

    byte[] crcAndName = bytes.clone();
    crcAndName[firstCentral + 16] ^= 1;
    crcAndName[secondLocal + 30] ^= 1;
    assertEquals(
        Cause.NAME_MISMATCH,
        ((Reading.Refused<Zip.Entries>) Zip.read(crcAndName)).refusal().cause());

    byte[] nameAndStructure = crcAndName.clone();
    nameAndStructure[secondCentral + 10] = 99;
    assertEquals(
        Cause.NOT_A_ZIP,
        ((Reading.Refused<Zip.Entries>) Zip.read(nameAndStructure)).refusal().cause());

    byte[] structureAndSize = nameAndStructure.clone();
    structureAndSize[firstCentral + 27] = 5;
    assertEquals(
        Cause.ENTRIES_TOO_LARGE,
        ((Reading.Refused<Zip.Entries>) Zip.read(structureAndSize)).refusal().cause());

    byte[] sizeAndDirectory = structureAndSize.clone();
    sizeAndDirectory[firstCentral] = 0;
    assertEquals(
        Cause.NOT_A_ZIP,
        ((Reading.Refused<Zip.Entries>) Zip.read(sizeAndDirectory)).refusal().cause());
  }

  @Test
  void descriptorSchemaPrecedesItsSemanticRules() throws IOException {
    byte[] jar =
        jar(
            Map.of(
                "component.json",
                "{\"id\":\"wrong.id\",\"api\":\"999.0.0\",\"requires\":[],\"exports\":[],\"entry\":1}"));
    Fingerprint fingerprint = install(jar);

    assertEquals(
        Cause.INVALID_MEMBERS,
        assertInstanceOf(
                Reading.Refused.class,
                Jar.inspect(site, "example.a", fingerprint, Set.of()).result())
            .refusal()
            .cause());
  }

  @Test
  void librarySchemaPrecedesLockedMembership() throws IOException {
    byte[] bytes = "{\"uses\":[\"example.missing\", 1]}".getBytes(StandardCharsets.UTF_8);
    Fingerprint fingerprint =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(bytes).text()))))));
    Path directory = Files.createDirectories(site.resolve(LockedLibraries.path(fingerprint)));
    Files.write(directory.resolve("library.json"), bytes);

    assertEquals(
        Cause.INVALID_MEMBERS,
        assertInstanceOf(Reading.Refused.class, Library.check(site, fingerprint, Set.of()))
            .refusal()
            .cause());
  }

  @Test
  void libraryDescriptorMustMatchTheCheckedManifestOnItsSecondRead() throws IOException {
    byte[] bytes = "{\"uses\":[]}".getBytes(StandardCharsets.UTF_8);
    Fingerprint fingerprint =
        Fingerprint.of(
            new JsonArray(
                List.of(
                    new JsonArray(
                        List.of(
                            new JsonString("library.json"),
                            new JsonString(Fingerprint.of(bytes).text()))))));
    Path directory = Files.createDirectories(site.resolve(LockedLibraries.path(fingerprint)));
    Files.write(directory.resolve("library.json"), bytes);
    var result =
        Library.check(
            site,
            fingerprint,
            Set.of(),
            path -> {
              assertEquals(directory.resolve("library.json"), path);
              return "{\"uses\":[\"example.missing\"]}".getBytes(StandardCharsets.UTF_8);
            });
    assertEquals(
        Cause.FINGERPRINT_MISMATCH,
        assertInstanceOf(Reading.Refused.class, result).refusal().cause());
  }

  @Test
  void schemaAndSharedBlockFindingsPrecedeFamilyRules() {
    String shared =
        "{\"minecraft:stone\":{\"mask\":{\"fields\":[],\"properties\":[],\"transition\":[]},\"merge\":[]}}";
    var packs = new TreeMap<String, Jar.Held>();
    packs.put("example.a", pack("a.jar", shared));
    packs.put("example.b", pack("b.jar", shared));
    packs.put("example.c", pack("c.jar", "{"));

    Outcome<List<Family>> result = BlockPacks.check(packs);
    var refused = (Outcome.Refused<List<Family>>) result;

    assertEquals(
        List.of(Cause.NOT_A_VALUE, Cause.SHARED_FAMILY, Cause.SHARED_FAMILY),
        refused.findings().stream().map(f -> f.cause()).toList());
  }

  private Fingerprint install(byte[] bytes) throws IOException {
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path file = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
    return fingerprint;
  }

  private static int signature(byte[] bytes, int value, int from) {
    for (int i = from; i <= bytes.length - 4; i++) {
      if (littleEndian(bytes, i) == value) {
        return i;
      }
    }
    throw new AssertionError("missing ZIP signature");
  }

  private static int littleEndian(byte[] bytes, int at) {
    return (bytes[at] & 0xff)
        | ((bytes[at + 1] & 0xff) << 8)
        | ((bytes[at + 2] & 0xff) << 16)
        | ((bytes[at + 3] & 0xff) << 24);
  }

  private static byte[] jar(Map<String, String> entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (var entry : new TreeMap<>(entries).entrySet()) {
        byte[] data = entry.getValue().getBytes(StandardCharsets.UTF_8);
        var crc = new CRC32();
        crc.update(data);

        var stored = new ZipEntry(entry.getKey());
        stored.setMethod(ZipEntry.STORED);
        stored.setSize(data.length);
        stored.setCompressedSize(data.length);
        stored.setCrc(crc.getValue());

        zip.putNextEntry(stored);
        zip.write(data);
        zip.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  private static Jar.Held pack(String path, String text) {
    return new Jar.Held(
        path,
        new Jar.Descriptor(
            List.of(), List.of(), "fixture.Entry", Optional.empty(), Optional.empty()),
        new TreeMap<>(),
        new TreeSet<>(),
        Optional.of(text.getBytes(StandardCharsets.UTF_8)),
        new TreeSet<>());
  }
}
