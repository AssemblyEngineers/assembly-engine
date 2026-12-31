package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the conformance cases cannot show of `ae component add` because they run it in the
/// process of the test: the permissions of what it stores, which follow the umask of the process,
/// and the wait for the lock of the site's components, which only another process holds against it.
/// Each run is a child JVM, started in the site by a shell that sets the umask when the test needs
/// one.
class ComponentAddProcessTest {
  private static final Path JAR =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "distribution",
          "base",
          "served",
          "components",
          "b0538aa37b6e68717365c117b58fc5cd5403df42b7bbc077ef9f114af51d76c8.jar");
  private static final String STORED =
      ".ae-world/components/b0538aa37b6e68717365c117b58fc5cd5403df42b7bbc077ef9f114af51d76c8.jar";
  private static final long WAIT_SECONDS = 60;
  private static final long HELD_SECONDS = 3;

  @TempDir Path work;

  private Process start(List<String> launcher, Path site) throws IOException {
    var command = new ArrayList<String>(launcher);
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(
        List.of(
            "-cp",
            System.getProperty("java.class.path"),
            Main.class.getName(),
            "component",
            "add",
            "--file",
            "bedrock.jar"));
    return new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
  }

  private Path site() throws IOException {
    Path site = Files.createDirectory(work.resolve("site"));
    PlanHashTest.emptyWorld(site);
    Files.copy(JAR, site.resolve("bedrock.jar"));
    return site;
  }

  @Test
  void whatItStoresIsCreatedWithTheModesTheUmaskOfTheProcessGives()
      throws IOException, InterruptedException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path site = site();

    Process process = start(List.of("sh", "-c", "umask 027 && exec \"$0\" \"$@\""), site);
    String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(0, process.waitFor(), printed);
    for (String path :
        List.of(".ae-world/components", STORED, "world.lock", ".ae-world/components.lock")) {
      assertEquals(
          Files.isDirectory(site.resolve(path)) ? "rwxr-x---" : "rw-r-----",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(site.resolve(path))),
          path);
    }
  }

  @Test
  void aRunThatEndsLeavesNoTemporaryFile() throws IOException, InterruptedException {
    Path site = site();

    Process process = start(List.of(), site);
    String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(0, process.waitFor(), printed);
    try (Stream<Path> walk = Files.walk(site)) {
      assertTrue(walk.noneMatch(path -> path.getFileName().toString().endsWith(".tmp")));
    }
  }

  // The test holds the lock the run takes first. While it does, the run is waiting and has written
  // nothing; once the test lets go, the run goes on and finishes.
  @Test
  void aRunWaitsForTheLockOfTheComponentsAnotherProcessHolds()
      throws IOException, InterruptedException {
    Path site = site();
    Path lockFile = site.resolve(".ae-world/components.lock");

    Process process;
    try (FileChannel channel =
            FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock held = channel.lock()) {
      process = start(List.of(), site);
      boolean ended = process.waitFor(HELD_SECONDS, TimeUnit.SECONDS);

      assertFalse(ended, "the run went on while another process held the lock");
      assertFalse(Files.exists(site.resolve("world.lock")), "the run wrote while it waited");
      assertTrue(held.isValid());
    }

    String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertTrue(process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS), "the run did not end");
    assertEquals(0, process.exitValue(), printed);
    assertTrue(Files.exists(site.resolve("world.lock")));
  }
}
