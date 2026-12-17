package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.WatchedInput;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the editor facade's discovered identities and refusal behavior.
class EditorDocumentPathTest {
  @TempDir Path site;

  @Test
  void acceptsExactlyTheDiscoveredAndSafeNewFiles() throws Exception {
    String library = ".ae/libraries/" + "c".repeat(64);
    Path target = Files.createTempDirectory(site.getParent(), "editor-library-");
    Files.createDirectories(site.resolve(".ae/libraries"));
    Files.createSymbolicLink(site.resolve(library), target);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.absent\":\"sha256:"
            + "d".repeat(64)
            + "\"},\"libraries\":{\"fixture.halls\":\"sha256:"
            + "c".repeat(64)
            + "\"}}");
    Files.createDirectories(site.resolve("nested"));
    Files.writeString(site.resolve("nested/existing.ae"), "disk");
    Files.writeString(target.resolve("existing.ae"), "library");
    Files.createSymbolicLink(site.resolve("link"), site.resolve("nested"));
    Files.createSymbolicLink(target.resolve("link"), site.resolve("nested"));
    var engine = new Engine(site);
    List<Path> before;
    try (var paths = Files.walk(site)) {
      before = paths.sorted().toList();
    }

    for (String path :
        List.of(
            "site.ae",
            "nested/existing.ae",
            "new.ae",
            "nested/data/new.ae",
            library + "/existing.ae",
            library + "/new.ae")) {
      assertEquals(Optional.of(path), engine.editorDocumentPath(site.resolve(path)), path);
      assertEquals(
          true,
          SiteDirectory.captureWithDisk(site, List.of(library), Map.of(path, new byte[0]))
              .effective()
              .containsKey(path),
          path);
    }
    for (String path :
        List.of(
            "data/new.ae",
            ".hidden/new.ae",
            "nested/.hidden/new.ae",
            "note.txt",
            ".ae/libraries/unlocked/new.ae",
            library + "/data/new.ae",
            library + "/link/new.ae",
            "link/new.ae",
            "link/../new.ae")) {
      assertEquals(Optional.empty(), engine.editorDocumentPath(site.resolve(path)), path);
      assertEquals(
          false,
          SiteDirectory.captureWithDisk(site, List.of(library), Map.of(path, new byte[0]))
              .effective()
              .containsKey(path),
          path);
    }
    assertEquals(
        Optional.of("new.ae"), engine.editorDocumentPath(site.resolve("nested/../new.ae")));
    assertEquals(Optional.empty(), engine.editorDocumentPath(site.resolve("../outside.ae")));
    assertEquals(Optional.empty(), engine.editorDocumentPath(Path.of("relative.ae")));
    assertEquals(Optional.empty(), engine.editorDocumentPath(site));
    assertEquals("disk", Files.readString(site.resolve("nested/existing.ae")));
    assertEquals("library", Files.readString(target.resolve("existing.ae")));
    assertEquals(false, Files.exists(site.resolve("new.ae")));
    try (var paths = Files.walk(site)) {
      assertEquals(before, paths.sorted().toList());
    }
  }

  @Test
  void acceptsSitePathsWithInvalidLockAndReportsListingFailure() throws Exception {
    var engine = new Engine(site);
    Files.writeString(site.resolve("ae.lock"), "{");
    Files.writeString(site.resolve("existing.ae"), "disk");
    assertEquals(
        Optional.of("existing.ae"), engine.editorDocumentPath(site.resolve("existing.ae")));
    assertEquals(Optional.of("new.ae"), engine.editorDocumentPath(site.resolve("new.ae")));
    assertEquals(
        Optional.empty(),
        engine.editorDocumentPath(site.resolve(".ae/libraries/" + "c".repeat(64) + "/new.ae")));

    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{},\"libraries\":{\"fixture.halls\":\"sha256:" + "c".repeat(64) + "\"}}");
    assertThrows(EngineIoException.class, () -> engine.editorDocumentPath(site.resolve("new.ae")));
  }

  @Test
  void reportsLockReadIoFailure() throws Exception {
    Path archive = site.resolve("lock.zip");
    byte[] lock = "{\"components\":{},\"libraries\":{}}".getBytes(StandardCharsets.UTF_8);
    try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
      zip.putNextEntry(new ZipEntry("ae.lock"));
      zip.write(lock);
      zip.closeEntry();
    }

    byte[] bytes = Files.readAllBytes(archive);
    int nameLength = unsignedShort(bytes, 26);
    int extraLength = unsignedShort(bytes, 28);
    bytes[30 + nameLength + extraLength] = (byte) 0xff;
    Files.write(archive, bytes);

    try (var fileSystem = FileSystems.newFileSystem(archive, Map.of())) {
      Path archiveSite = fileSystem.getPath("/");
      assertTrue(Files.isRegularFile(archiveSite.resolve("ae.lock")));

      EngineIoException failure =
          assertThrows(
              EngineIoException.class,
              () -> new Engine(archiveSite).editorDocumentPath(archiveSite.resolve("new.ae")));

      assertEquals("ae.lock", failure.path());
      assertEquals("reading the lock failed: ZipException", failure.getMessage());
      assertInstanceOf(IOException.class, failure.getCause());
    }
  }

  @Test
  void validatesWithoutExecutingLockedComponent() throws Exception {
    String componentId = "fixture.execution_trap";
    Fingerprint fingerprint = install(componentId, ExecutionTrap.class);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"" + componentId + "\":\"" + fingerprint + "\"},\"libraries\":{}}");

    assertEquals(
        Optional.of("new.ae"), new Engine(site).editorDocumentPath(site.resolve("new.ae")));
    assertEquals(
        Optional.of(new WatchedInput(WatchedInput.Kind.DESIGN, "new.ae")),
        new Engine(site).editorWatchedPath(site.resolve("new.ae")));
  }

  private Fingerprint install(String id, Class<?> entry) throws IOException {
    String binaryName = entry.getName();
    byte[] descriptor =
        ("{\"id\":\""
                + id
                + "\",\"api\":\"0.5.0\",\"requires\":[],\"exports\":[],\"entry\":\""
                + binaryName
                + "\"}")
            .getBytes(StandardCharsets.UTF_8);
    byte[] classFile;
    try (var input = entry.getResourceAsStream("/" + binaryName.replace('.', '/') + ".class")) {
      classFile = input.readAllBytes();
    }

    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      zip.putNextEntry(new ZipEntry("component.json"));
      zip.write(descriptor);
      zip.closeEntry();
      zip.putNextEntry(new ZipEntry(binaryName.replace('.', '/') + ".class"));
      zip.write(classFile);
      zip.closeEntry();
    }

    byte[] jar = bytes.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.text().substring(7) + ".jar"), jar);
    return fingerprint;
  }

  private static int unsignedShort(byte[] bytes, int offset) {
    return (bytes[offset] & 0xff) | ((bytes[offset + 1] & 0xff) << 8);
  }

  /// A locked component that fails if validation initializes its entry class.
  public static final class ExecutionTrap implements Component {
    static {
      failIfInitialized();
    }

    private static void failIfInitialized() {
      throw new AssertionError("path validation executed a component");
    }

    @Override
    public void register(Registry registry) {}
  }
}
