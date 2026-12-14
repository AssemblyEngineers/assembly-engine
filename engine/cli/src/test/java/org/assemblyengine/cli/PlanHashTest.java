package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The plan-hash test: the same site planned in separate JVMs under different default locales, time
/// zones, identity hash seeds and site paths gives the same plan directory byte for byte. Each JVM
/// runs `ae plan` as a user would, from the class path of this test, so the engine build in the
/// manifest is the same too.
class PlanHashTest {
  static final Path ONE_BOX =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
  private static final String SNAPSHOT =
      "bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7";
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final String PLAN_ID = "p-fa33de085ac59a25";

  @TempDir Path work;

  /// One way to run a JVM: the JVM options that change what a program could depend on, and the name
  /// of the directory the site is copied to.
  private record Setting(String directory, List<String> options) {}

  // A default locale that spells digits and cases letters its own way, an hour-fraction time zone
  // far from UTC, and identity hash codes that are all alike or all random.
  private static final List<Setting> SETTINGS =
      List.of(
          new Setting(
              "english", List.of("-Duser.language=en", "-Duser.country=US", "-Duser.timezone=UTC")),
          new Setting(
              "turkish",
              List.of(
                  "-Duser.language=tr",
                  "-Duser.country=TR",
                  "-Duser.timezone=Asia/Kolkata",
                  "-XX:+UnlockExperimentalVMOptions",
                  "-XX:hashCode=2")),
          new Setting(
              "arabic",
              List.of(
                  "-Duser.language=ar",
                  "-Duser.country=EG",
                  "-Duser.timezone=Pacific/Kiritimati",
                  "-XX:+UnlockExperimentalVMOptions",
                  "-XX:hashCode=0")));

  @Test
  void theSamePlanComesFromEveryDefaultLocaleTimeZoneAndHashSeed()
      throws IOException, InterruptedException {
    Map<String, byte[]> first = null;
    for (Setting setting : SETTINGS) {
      Path site = work.resolve(setting.directory()).resolve("site");
      copyWithoutPlans(ONE_BOX, site);

      String printed = run(setting, site);

      assertEquals("planned: .ae/plans/" + PLAN_ID + "\n", printed, setting.directory());
      Map<String, byte[]> plan = plans(site);
      assertTrue(plan.containsKey(".ae/plans/" + PLAN_ID + "/manifest.json"));
      if (first == null) {
        first = plan;
      } else {
        assertSame(first, plan, setting.directory());
      }
    }
  }

  private static String run(Setting setting, Path site) throws IOException, InterruptedException {
    return run(List.of(), setting.options(), site);
  }

  /// Runs `ae plan` on the site in a new JVM, started by the launcher command if there is one (a
  /// shell that sets the umask, say), and returns what it printed.
  static String run(List<String> launcher, List<String> options, Path site)
      throws IOException, InterruptedException {
    var command = new ArrayList<String>(launcher);
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(options);
    command.addAll(
        List.of(
            "-cp",
            System.getProperty("java.class.path"),
            Main.class.getName(),
            "plan",
            "--snapshot",
            SNAPSHOT,
            "--registry",
            REGISTRY));

    Process process =
        new ProcessBuilder(command).directory(site.toFile()).redirectErrorStream(true).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

    assertEquals(0, process.waitFor(), output);
    return output;
  }

  private static void assertSame(
      Map<String, byte[]> expected, Map<String, byte[]> actual, String name) {
    assertEquals(expected.keySet(), actual.keySet(), name);
    for (Map.Entry<String, byte[]> file : expected.entrySet()) {
      assertArrayEquals(file.getValue(), actual.get(file.getKey()), name + " " + file.getKey());
    }
  }

  // Every file under `.ae/plans/` of the site, by path.
  private static Map<String, byte[]> plans(Path site) throws IOException {
    var files = new TreeMap<String, byte[]>();
    try (Stream<Path> walk = Files.walk(site.resolve(".ae/plans"))) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            site.relativize(file).toString().replace(File.separatorChar, '/'),
            Files.readAllBytes(file));
      }
    }
    return files;
  }

  static void copyWithoutPlans(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path relative = from.relativize(file);
        if (!relative.startsWith(Path.of(".ae", "plans"))) {
          Files.createDirectories(to.resolve(relative).getParent());
          Files.copy(file, to.resolve(relative));
        }
      }
    }
  }
}
