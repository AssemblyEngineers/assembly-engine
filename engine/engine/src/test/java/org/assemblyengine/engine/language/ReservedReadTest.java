package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Deterministic input changes at both sides of a local reserved read.
final class ReservedReadTest {
  @TempDir Path site;

  @Test
  void openingAlwaysRequestsTheNoFollowOption() throws IOException {
    Path file = Files.writeString(site.resolve("input"), "bytes");
    var observed = ReservedRead.prepare(site, file);
    byte[] bytes =
        observed.read(
            _ -> {},
            (path, options) -> {
              assertEquals(List.of(LinkOption.NOFOLLOW_LINKS), List.of(options));
              return Files.newInputStream(path, options);
            });
    assertArrayEquals(Files.readAllBytes(file), bytes);
  }

  @Test
  void anIdenticalReplacementBeforeOpenNeverReachesTheOpener() throws IOException {
    Path file = Files.writeString(site.resolve("input"), "same");
    Path replacement = Files.writeString(site.resolve("replacement"), "same");
    var observed = ReservedRead.prepare(site, file);
    assertThrows(
        IOException.class,
        () ->
            observed.read(
                phase -> {
                  if (phase == ReservedRead.Phase.BEFORE_OPEN) replace(file, replacement);
                },
                (_, _) -> {
                  throw new AssertionError("opened a different file");
                }));
  }

  @Test
  void anIdenticalReplacementAfterReadDiscardsTheBytes() throws IOException {
    Path file = Files.writeString(site.resolve("input"), "same");
    Path replacement = Files.writeString(site.resolve("replacement"), "same");
    var observed = ReservedRead.prepare(site, file);
    assertThrows(
        IOException.class,
        () ->
            observed.read(
                phase -> {
                  if (phase == ReservedRead.Phase.AFTER_READ) replace(file, replacement);
                },
                Files::newInputStream));
  }

  @Test
  void linkedLeafAndOwnerAreRefusedAtEitherBoundary() throws IOException {
    for (var phase : ReservedRead.Phase.values()) {
      for (String changed : List.of("owner", "file")) {
        Path root = Files.createDirectory(site.resolve(phase + changed));
        Path owner = Files.createDirectory(root.resolve("owner"));
        Path file = Files.writeString(owner.resolve("file"), "local");
        Path entry = changed.equals("owner") ? owner : file;
        Path held = root.resolve("held");
        var observed = ReservedRead.prepare(root, file);
        assertThrows(
            IOException.class,
            () ->
                observed.read(
                    at -> {
                      if (at == phase) {
                        Files.move(entry, held);
                        Files.createSymbolicLink(entry, held);
                      }
                    },
                    Files::newInputStream));
      }
    }
  }

  @Test
  void listingIsNotPermissionToReadAndDoesNotDetermineTheLaterType() throws IOException {
    Path original = Files.writeString(site.resolve("original"), "local");
    Path link = Files.createSymbolicLink(site.resolve("input"), original);
    try (var listed = Files.list(site)) {
      assertTrue(listed.toList().contains(link));
    }
    assertThrows(IOException.class, () -> ReservedRead.prepare(site, link));
    replace(link, original);
    assertArrayEquals(
        Files.readAllBytes(link),
        ReservedRead.prepare(site, link).read(_ -> {}, Files::newInputStream));
  }

  @Test
  void bindingAndReplayUseTheCurrentRegularFileWhenAListedLinkIsReplacedBeforeObservation()
      throws Exception {
    Path solved = Files.createDirectories(site.resolve("data/solved"));
    Path regular = Files.writeString(site.resolve("regular"), "local");
    String path = "data/solved/rail.grade";
    Path link = Files.createSymbolicLink(solved.resolve("rail.grade"), regular);
    var inventory =
        SolvedFiles.observe(
            site,
            List.of(),
            (root, file) -> {
              assertEquals(link, file);
              replace(file, regular);
              return ReservedRead.prepare(root, file);
            });
    var capture = SolvedFiles.capture(inventory);
    assertEquals(List.of(new SolvedFiles.Entry(path, true, "")), capture.solved());
    assertArrayEquals(Files.readAllBytes(link), capture.bytes().get(path));
    assertArrayEquals(capture.bytes().get(path), inventory.read(path).orElseThrow());
  }

  @Test
  void initialOwnerLinkAndDirectoryLeafAreRefusedBeforeAnOpen() throws IOException {
    Path owner = Files.createDirectory(site.resolve("owner"));
    Files.writeString(owner.resolve("file"), "local");
    Path link = Files.createSymbolicLink(site.resolve("alias"), owner);
    assertThrows(IOException.class, () -> ReservedRead.prepare(site, link.resolve("file")));
    assertThrows(IOException.class, () -> ReservedRead.prepare(site, owner));
  }

  @Test
  void providersWithoutFileKeysCompareSizeAndLastModificationIndependently() throws IOException {
    Path zip = site.resolve("local.zip");
    try (var fs =
        java.nio.file.FileSystems.newFileSystem(zip, java.util.Map.of("create", "true"))) {
      Path root = fs.getPath("/");
      Path file = Files.writeString(root.resolve("input"), "old");
      var attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
      assertNull(attrs.fileKey());
      for (String change : List.of("time", "size")) {
        var observed = ReservedRead.prepare(root, file);
        assertThrows(
            IOException.class,
            () ->
                observed.read(
                    phase -> {
                      if (phase == ReservedRead.Phase.AFTER_READ) {
                        var time = Files.getLastModifiedTime(file);
                        if (change.equals("time"))
                          Files.setLastModifiedTime(
                              file,
                              java.nio.file.attribute.FileTime.fromMillis(time.toMillis() + 4000));
                        else {
                          Files.writeString(file, "longer");
                          Files.setLastModifiedTime(file, time);
                        }
                      }
                    },
                    (path, _) -> Files.newInputStream(path)));
      }
    }
  }

  private static void replace(Path path, Path replacement) throws IOException {
    Files.move(replacement, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
  }
}
