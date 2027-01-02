package org.assemblyengine.cli;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins the part of the protection of a world's folders that [StoreDirectory] is responsible for:
/// no swap while it opens folders or works in one leads to a folder it did not open. A system may
/// refuse the swap or keep working in the moved folder, even outside the world, so the tests accept
/// both.
class WorldFoldersTest {
  private static final Path JOBS = Path.of(".ae-world/jobs");
  private static final Path JOB = JOBS.resolve("job");
  private static final Path OLD = Path.of("old");
  private static final Path NEXT = Path.of("next");
  private static final Path ADDED = Path.of("added");

  @TempDir Path temp;
  private Path world;
  private Path outside;

  @BeforeEach
  void prepare() throws IOException {
    world = temp.toRealPath().resolve("world");
    outside = temp.toRealPath().resolve("outside");
    // Whichever folder is swapped, a command that followed the link would find files to replace.
    for (Path folder :
        List.of(
            world.resolve(JOB),
            outside,
            outside.resolve("job"),
            outside.resolve("jobs/job"),
            outside.resolve(JOB))) {
      Files.createDirectories(folder);
      Files.writeString(folder.resolve(OLD), "old");
      Files.writeString(folder.resolve(NEXT), "next");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".ae-world", ".ae-world/jobs", ".ae-world/jobs/job"})
  void aSwapWhileTheFolderIsHeldChangesNothingOutside(String swapped) throws IOException {
    List<String> before = below(outside);
    Path moved = temp.toRealPath().resolve("moved");
    Path folder = world.resolve(swapped);
    boolean swap;
    try (var held = job()) {
      swap = swap(folder, moved);
      try (var file = held.channel(ADDED, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
        file.write(ByteBuffer.wrap("added".getBytes(StandardCharsets.UTF_8)));
      }
      held.replace(NEXT, OLD);
      held.deleteFile(ADDED);
    }

    Path job = swap ? moved.resolve(folder.relativize(world.resolve(JOB))) : world.resolve(JOB);
    assertEquals(List.of("old=next"), below(job));
    assertEquals(before, below(outside));
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae-world", ".ae-world/jobs", ".ae-world/jobs/job"})
  void aFolderSwappedBeforeItIsHeldIsRefused(String swapped) throws IOException {
    List<String> before = below(outside);
    assertTrue(swap(world.resolve(swapped), temp.toRealPath().resolve("moved")));

    assertThrows(IOException.class, () -> job().close());

    assertEquals(before, below(outside));
  }

  /// The folders down to `.ae-world` are open when the swap happens. The two below are not.
  @ParameterizedTest
  @CsvSource({"'',true", ".ae-world,true", ".ae-world/jobs,false", ".ae-world/jobs/job,false"})
  void aSwapOnTheWayDownChangesNothingOutside(String swapped, boolean open) throws IOException {
    List<String> before = below(outside);
    Path moved = temp.toRealPath().resolve("moved");
    Path folder = world.resolve(swapped);
    boolean swap;
    try (var root = StoreDirectory.open(world);
        var store = root.child(JOBS.getName(0))) {
      swap = swap(folder, moved);
      if (open) replaceBelow(store);
      else assertThrows(IOException.class, () -> replaceBelow(store));
    }

    Path job = swap ? moved.resolve(folder.relativize(world.resolve(JOB))) : world.resolve(JOB);
    assertEquals(open ? List.of("old=next") : List.of("next=next", "old=old"), below(job));
    assertEquals(before, below(outside));
  }

  private static void replaceBelow(StoreDirectory store) throws IOException {
    try (var jobs = store.child(JOBS.getName(1));
        var held = jobs.child(JOB.getFileName())) {
      held.replace(NEXT, OLD);
    }
  }

  @Test
  void twoCommandsWorkInOneFolder() throws IOException {
    try (var first = jobs();
        var second = jobs()) {
      for (var holder : List.of(first, second)) {
        try (var file = holder.channel(ADDED, Set.of(CREATE_NEW, WRITE, NOFOLLOW_LINKS))) {
          file.write(ByteBuffer.wrap("added".getBytes(StandardCharsets.UTF_8)));
        }
        holder.replace(ADDED, Path.of("record"));
      }
      first.deleteFile(Path.of("record"));
      assertTrue(second.entry(Path.of("record")).isEmpty());
    }
  }

  private StoreDirectory jobs() throws IOException {
    try (var root = StoreDirectory.open(world);
        var store = root.child(JOBS.getName(0))) {
      return store.child(JOBS.getName(1));
    }
  }

  private StoreDirectory job() throws IOException {
    try (var jobs = jobs()) {
      return jobs.child(JOB.getFileName());
    }
  }

  /// Returns false when the system refuses to move the folder, which keeps its path true. Only
  /// Windows may refuse. Elsewhere a failed move would leave the test without a swap.
  private boolean swap(Path folder, Path moved) throws IOException {
    try {
      Files.move(folder, moved);
    } catch (IOException refused) {
      if (!OS.WINDOWS.isCurrentOs()) throw refused;
      assertTrue(Files.isDirectory(folder, NOFOLLOW_LINKS));
      return false;
    }
    Files.createSymbolicLink(folder, outside);
    return true;
  }

  private static List<String> below(Path folder) throws IOException {
    try (var files = Files.walk(folder)) {
      return files
          .filter(Files::isRegularFile)
          .map(file -> folder.relativize(file) + "=" + read(file))
          .sorted()
          .toList();
    }
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException problem) {
      throw new UncheckedIOException(problem);
    }
  }
}
