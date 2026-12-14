package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that the files and directories `ae plan` stores follow the umask of the process. A JVM
/// cannot set its own umask, so the plan is made by a child JVM that a shell starts after `umask
/// 027`: a stored directory is then `rwxr-x---` and a stored file `rw-r-----`, whatever the umask
/// of the shell that runs the build.
class PlanUmaskTest {
  @TempDir Path work;

  @Test
  void thePlanIsStoredWithTheModesTheUmaskOfTheProcessGives()
      throws IOException, InterruptedException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    Path site = work.resolve("site");
    PlanHashTest.copyWithoutPlans(PlanHashTest.ONE_BOX, site);

    String printed =
        PlanHashTest.run(List.of("sh", "-c", "umask 027 && exec \"$0\" \"$@\""), List.of(), site);

    assertTrue(printed.startsWith("planned: .ae/plans/p-"), printed);
    for (String path : List.of(".ae/protections.json", ".ae/.publish.lock")) {
      assertEquals(
          "rw-r-----",
          PosixFilePermissions.toString(Files.getPosixFilePermissions(site.resolve(path))),
          path);
    }
    try (Stream<Path> walk = Files.walk(site.resolve(".ae/plans"))) {
      List<Path> stored = walk.toList();
      assertTrue(stored.size() > 1);
      for (Path entry : stored) {
        assertEquals(
            Files.isDirectory(entry) ? "rwxr-x---" : "rw-r-----",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(entry)),
            site.relativize(entry).toString());
      }
    }
  }
}
