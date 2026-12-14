package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/// Plan directories the reader refuses, for tests of the commands that read a plan.
final class DamagedPlans {
  /// The plan directory of the one-box plan directory fixture.
  private static final Path ONE_BOX =
      Path.of(
          System.getProperty("assembly.fixtureRoot"),
          "plan-directory",
          "one-box",
          ".ae",
          "plans",
          "p-fa33de085ac59a25");

  private DamagedPlans() {}

  /// Puts a plan directory under the id given in the site, with the `{}` manifest the reader
  /// refuses as `invalid_members` before it reads anything else of the plan.
  static void put(Path site, String planId) throws IOException {
    Path plan = site.resolve(".ae/plans").resolve(planId);
    copyTree(ONE_BOX, plan);
    Files.writeString(plan.resolve("manifest.json"), "{}");
  }

  static void copyTree(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.walk(from)) {
      for (Path file : files.sorted(Comparator.naturalOrder()).toList()) {
        Path target = to.resolve(from.relativize(file).toString());
        if (Files.isDirectory(file)) {
          Files.createDirectories(target);
        } else {
          Files.copy(file, target);
        }
      }
    }
  }
}
