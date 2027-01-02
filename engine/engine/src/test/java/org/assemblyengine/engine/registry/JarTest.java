package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The first refusal for a jar that breaks more than one rule.
class JarTest {
  @TempDir Path site;

  @Test
  void capturedJarBytesRemainThoseCheckedAfterTheFileChanges() throws IOException {
    byte[] bytes =
        archive(
            descriptor("example.part", "0.5.0", "[]", "[]", "a.Entry"),
            entry("a/Entry.class", "class"));
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Path path = components.resolve(fingerprint.digits() + ".jar");
    Files.write(path, bytes);

    var captured =
        ((Reading.Accepted<Jar.Captured>)
                Jar.inspect(site, "example.part", fingerprint, Set.of()).result())
            .value();
    Files.write(path, new byte[] {1});
    byte[] copy = captured.bytes();
    assertArrayEquals(bytes, copy);
    copy[0] = 0;
    assertArrayEquals(bytes, captured.bytes());
  }

  @Test
  void capturesTheResolvedExternalJarIdentityWithTheBytes() throws IOException {
    byte[] bytes =
        archive(
            descriptor("example.part", "0.5.0", "[]", "[]", "a.Entry"),
            entry("a/Entry.class", "class"));
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path external = Files.createTempFile(site.getParent(), "editor-jar-", ".jar");
    Files.write(external, bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Path link = components.resolve(fingerprint.digits() + ".jar");
    Files.createSymbolicLink(link, external);

    var captured =
        ((Reading.Accepted<Jar.Captured>)
                Jar.inspect(site, "example.part", fingerprint, Set.of()).result())
            .value();
    Files.delete(link);

    assertEquals(external.toRealPath().toUri().toString(), captured.inputPath());
    assertArrayEquals(bytes, captured.bytes());
  }

  @Test
  void namesTheMissingTargetOfAnExternalJarLink() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path external =
        Files.createTempFile(site.getParent(), "missing-editor-jar-", ".jar").toRealPath();
    Path link =
        Files.createDirectories(site.resolve(".ae/components"))
            .resolve(fingerprint.digits() + ".jar");
    Files.createSymbolicLink(link, external);
    Files.delete(external);

    var captured = Jar.inspect(site, "example.part", fingerprint, Set.of());

    assertEquals(external.toUri().toString(), captured.inputPath());
    assertEquals(Optional.empty(), captured.bytes());
  }

  @Test
  void resolvesDirectoryLinksBeforeParentComponents() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path external = Files.createTempDirectory(site.getParent(), "jar-parent-").toRealPath();
    Files.createDirectory(external.resolve("nested"));
    Path target = Files.createFile(external.resolve("missing.jar"));
    Path alias = site.toRealPath().resolve("alias");
    Files.createSymbolicLink(alias, external.resolve("nested"));
    Path link = componentLink(fingerprint);
    Files.createSymbolicLink(link, alias.resolve("../missing.jar"));

    assertPresentThenDeleted(fingerprint, link, target);
  }

  @Test
  void resolvesRelativeLinkChainsBeforeParents() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path external = Files.createTempDirectory(site.getParent(), "jar-relative-").toRealPath();
    Files.createDirectory(external.resolve("nested"));
    Path target = Files.createFile(external.resolve("missing.jar"));
    Path alias = site.toRealPath().resolve("alias");
    Files.createSymbolicLink(alias, site.toRealPath().relativize(external.resolve("nested")));
    Path second = site.toRealPath().resolve("second");
    Files.createSymbolicLink(second, Path.of("alias"));
    Path link = componentLink(fingerprint);
    Files.createSymbolicLink(
        link, link.getParent().toRealPath().relativize(second).resolve("../missing.jar"));

    assertPresentThenDeleted(fingerprint, link, target);
  }

  @Test
  void retainsIdentityAfterTargetAndAncestorDisappear() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path external = Files.createTempDirectory(site.getParent(), "jar-ancestor-").toRealPath();
    Path directory = Files.createDirectory(external.resolve("nested"));
    Path target = Files.createFile(directory.resolve("missing.jar"));
    Path link = componentLink(fingerprint);
    Files.createSymbolicLink(link, external.resolve("nested/missing.jar"));
    String present = Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath();
    Files.delete(target);
    Files.delete(directory);

    assertEquals(target.toUri().toString(), present);
    assertEquals(present, Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath());
  }

  private Path componentLink(Fingerprint fingerprint) throws IOException {
    return Files.createDirectories(site.resolve(".ae/components"))
        .resolve(fingerprint.digits() + ".jar");
  }

  private void assertPresentThenDeleted(Fingerprint fingerprint, Path link, Path target)
      throws IOException {
    String present = Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath();
    assertEquals(target.toRealPath(), link.toRealPath());
    Files.delete(target);

    assertEquals(target.toUri().toString(), present);
    assertEquals(present, Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath());
  }

  @Test
  void resolvesEveryLinkToAMissingExternalJar() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path external =
        Files.createTempFile(site.getParent(), "missing-editor-chain-", ".jar").toRealPath();
    Path alias = site.toRealPath().resolve("alias.jar");
    Files.createSymbolicLink(alias, external);
    Path link =
        Files.createDirectories(site.resolve(".ae/components"))
            .resolve(fingerprint.digits() + ".jar");
    Files.createSymbolicLink(link, alias);
    Files.delete(external);

    var captured = Jar.inspect(site, "example.part", fingerprint, Set.of());

    assertEquals(external.toUri().toString(), captured.inputPath());
    assertEquals(Optional.empty(), captured.bytes());
  }

  @Test
  void namesExternalTargetWithMissingParent() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path target = site.getParent().toRealPath().resolve("missing-directory/nested.jar");
    Path link =
        Files.createDirectories(site.resolve(".ae/components"))
            .resolve(fingerprint.digits() + ".jar");
    Files.createSymbolicLink(link, target);

    assertEquals(
        target.toUri().toString(),
        Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath());
  }

  @Test
  void usesSiteIdentityForCyclicLinks() throws IOException {
    Fingerprint fingerprint = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path link =
        Files.createDirectories(site.resolve(".ae/components"))
            .resolve(fingerprint.digits() + ".jar");
    Path alias = site.resolve("alias.jar");
    Files.createSymbolicLink(link, alias);
    Files.createSymbolicLink(alias, link);

    assertEquals(
        Jar.path(fingerprint),
        Jar.inspect(site, "example.part", fingerprint, Set.of()).inputPath());
  }

  @Test
  void capturesActualMismatchedBytesAndAbsenceOnRefusal() throws IOException {
    Fingerprint expected = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Path path = components.resolve(expected.digits() + ".jar");
    byte[] bytes = "different".getBytes(StandardCharsets.UTF_8);
    Files.write(path, bytes);

    var mismatched = Jar.inspect(site, "example.part", expected, Set.of());
    Files.delete(path);
    var absent = Jar.inspect(site, "example.part", expected, Set.of());
    mismatched.bytes().orElseThrow()[0] = 0;

    assertEquals(
        Cause.FINGERPRINT_MISMATCH, ((Reading.Refused<?>) mismatched.result()).refusal().cause());
    assertArrayEquals(bytes, mismatched.bytes().orElseThrow());
    assertEquals(Cause.MISSING, ((Reading.Refused<?>) absent.result()).refusal().cause());
    assertEquals(Optional.empty(), absent.bytes());
  }

  @Test
  void registryInspectionRetainsMismatchedAndAbsentJarInputs() throws IOException {
    Fingerprint expected = Fingerprint.of("expected".getBytes(StandardCharsets.UTF_8));
    String path = Jar.path(expected);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"example.part\":\"" + expected.text() + "\"},\"libraries\":{}}");
    Files.createDirectories(site.resolve(".ae/components"));
    byte[] actual = "different".getBytes(StandardCharsets.UTF_8);
    Files.write(site.resolve(path), actual);

    var mismatched = ComponentRegistry.inspect(site);
    Files.delete(site.resolve(path));
    var missing = ComponentRegistry.inspect(site);

    assertInstanceOf(org.assemblyengine.engine.core.Outcome.Refused.class, mismatched.outcome());
    assertArrayEquals(actual, mismatched.jarBytes().get(path));
    assertInstanceOf(org.assemblyengine.engine.core.Outcome.Refused.class, missing.outcome());
    assertEquals(Set.of(path), missing.absentJars());
  }

  @Test
  void rechecksTheSameBytesForAnotherLockedIdAfterDiskChanges() throws IOException {
    byte[] bytes =
        archive(
            descriptor("example.part", "0.5.0", "[]", "[]", "a.Entry"),
            entry("a/Entry.class", "class"));
    Fingerprint expected = Fingerprint.of(bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Path path = components.resolve(expected.digits() + ".jar");
    Files.write(path, bytes);

    var captured = Jar.inspect(site, "example.part", expected, Set.of());
    Files.writeString(path, "changed");
    var again = Jar.recheck(captured, "example.other", expected, Set.of());

    assertEquals(Cause.WRONG_ID, ((Reading.Refused<?>) again.result()).refusal().cause());
    assertArrayEquals(bytes, again.bytes().orElseThrow());
  }

  @Test
  void duplicateClassesPrecedeManifestRules() throws IOException {
    assertCause(
        Cause.DUPLICATE_CLASS,
        entry("a/B.class", "first"),
        entry("a.B.class", "second"),
        entry("META-INF/MANIFEST.MF", "Class-Path: outside.jar\n\n"));
  }

  @Test
  void manifestRulesPrecedeVersionedEntries() throws IOException {
    assertCause(
        Cause.CLASS_PATH,
        entry("META-INF/MANIFEST.MF", "Class-Path: outside.jar\n\n"),
        entry("META-INF/versions/9/a/A.class", "class"));
  }

  @Test
  void versionedEntriesPrecedeMissingDescriptor() throws IOException {
    assertCause(Cause.VERSIONED_CLASSES, entry("META-INF/versions/9/a/A.class", "class"));
  }

  @Test
  void descriptorSchemaPrecedesItsId() throws IOException {
    assertCause(Cause.INVALID_MEMBERS, entry("component.json", "{\"id\":\"other.part\"}"));
  }

  @Test
  void descriptorIdPrecedesApiLevel() throws IOException {
    assertCause(Cause.WRONG_ID, descriptor("other.part", "9.0.0", "[]", "[]", "a.Entry"));
  }

  @Test
  void acceptsTheSocketLevelAndRefusesTheNextPatch() throws IOException {
    for (String api :
        List.of(
            "0.5.30", "0.5.31", "0.5.32", "0.5.33", "0.5.34", "0.5.35", "0.5.36", "0.5.37",
            "0.5.38", "0.5.39", "0.5.40", "0.5.41")) {
      assertInstanceOf(
          Reading.Accepted.class,
          inspect(
              descriptor("example.part", api, "[]", "[]", "a.Entry"),
              entry("a/Entry.class", "class")));
    }
    assertCause(Cause.UNSUPPORTED_API, descriptor("example.part", "0.5.42", "[]", "[]", "a.Entry"));
  }

  @Test
  void apiLevelPrecedesRequirements() throws IOException {
    assertCause(
        Cause.UNSUPPORTED_API,
        descriptor("example.part", "9.0.0", "[\"missing.part\"]", "[]", "a.Entry"));
  }

  @Test
  void requirementsPrecedeExports() throws IOException {
    assertCause(
        Cause.UNKNOWN_REQUIREMENT,
        descriptor("example.part", "0.5.0", "[\"missing.part\"]", "[\"missing.pkg\"]", "a.Entry"));
  }

  @Test
  void exportsPrecedeEntryClass() throws IOException {
    assertCause(
        Cause.UNKNOWN_EXPORT,
        descriptor("example.part", "0.5.0", "[]", "[\"missing.pkg\"]", "a.Missing"));
  }

  private void assertCause(Cause expected, Entry... entries) throws IOException {
    var refused = assertInstanceOf(Reading.Refused.class, inspect(entries));
    assertEquals(expected, refused.refusal().cause());
  }

  private Reading<Jar.Captured> inspect(Entry... entries) throws IOException {
    byte[] bytes = archive(entries);
    Fingerprint fingerprint = Fingerprint.of(bytes);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), bytes);

    return Jar.inspect(site, "example.part", fingerprint, Set.of()).result();
  }

  private static byte[] archive(Entry... entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (Entry entry : entries) {
        stored(zip, entry.name(), entry.text().getBytes(StandardCharsets.UTF_8));
      }
    }
    return bytes.toByteArray();
  }

  private static Entry entry(String name, String text) {
    return new Entry(name, text);
  }

  private static Entry descriptor(
      String id, String api, String requires, String exports, String entry) {
    return entry(
        "component.json",
        "{\"id\":\""
            + id
            + "\",\"api\":\""
            + api
            + "\",\"requires\":"
            + requires
            + ",\"exports\":"
            + exports
            + ",\"entry\":\""
            + entry
            + "\"}");
  }

  private static void stored(ZipOutputStream zip, String name, byte[] data) throws IOException {
    var crc = new CRC32();
    crc.update(data);

    var member = new ZipEntry(name);
    member.setMethod(ZipEntry.STORED);
    member.setSize(data.length);
    member.setCompressedSize(data.length);
    member.setCrc(crc.getValue());

    zip.putNextEntry(member);
    zip.write(data);
    zip.closeEntry();
  }

  /// An entry used to construct a small jar.
  private record Entry(String name, String text) {}
}
