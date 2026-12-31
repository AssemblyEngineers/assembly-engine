package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The determinism gate of the extension API. The site of the `plan-determinism` fixture uses one
/// component that declares every addition a component can declare (settings, optional members and
/// choices, lists of records and of elements, exact numbers, digest reads, a seam terminal, a
/// positioned rule, a requires chain that its classes reach through, and the collections and
/// `StrictMath` of the allow-list) and a plan of it also sets sand over water, which the plan
/// writes after the water. The site plans to the same directory byte for byte in separate JVMs
/// under different default locales, time zones and identity hash seeds, from different working
/// directories, after `ae fmt` rewrote its design files, and under a time limit. The design files
/// are laid out badly on purpose, so a reformat has something to change.
class ExtensionPlanDeterminismTest {
  private static final Path SITE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "plan-determinism", "site");
  private static final String PLAN_ID = "p-6706e9163ce062fa";
  private static final List<String> PLAN =
      List.of("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "4b69");
  private static final List<String> DESIGN_FILES =
      List.of(
          "bay/decks.ae",
          "bay/ends.ae",
          "bay/pool.ae",
          "bay/settings.ae",
          "bay/assembly.ae",
          "world.ae");

  // The findings of the plan, in order. The markers that the crossing sets at the top of its higher
  // arm stand at y 7 over nothing, which is both a component built in the air and a falling block,
  // with their cells. Then the finding the positioned rule gives the steep deck, with its cells,
  // the refusal of the element that reads a list its block left out, and the finding of the sand
  // over the water, with its cell.
  private static final List<String> CODES =
      List.of("AE4091", "AE4160", "AE4360", "AE3003", "AE4160");
  private static final String MARKER_CELLS = "\"cells\":[[6,7,4],[6,7,5]]";
  private static final String STEEP_CELLS = "\"cells\":[[3,3,7],[8,3,9]]";
  private static final String FALLING_CELLS = "\"cells\":[[13,1,13]]";

  // The water and the sand over it, as units of order.json.
  private static final String WATER = "[[13,0,13]]";
  private static final String SAND = "[[13,1,13]]";

  // Far longer than a plan takes, so that only a run that hangs fails by it.
  private static final Duration TIMEOUT = Duration.ofMinutes(3);

  @TempDir Path work;

  /// One way to run: the JVM options that change what a program could depend on, the name of the
  /// directory the site is copied to, whether `ae fmt` rewrites its design files first, and the
  /// command line after the program name.
  private record Variant(
      String directory, List<String> options, boolean reformat, List<String> command) {}

  private static final List<String> ENGLISH =
      List.of("-Duser.language=en", "-Duser.country=US", "-Duser.timezone=UTC");
  private static final List<String> TURKISH =
      List.of(
          "-Duser.language=tr",
          "-Duser.country=TR",
          "-Duser.timezone=Asia/Kolkata",
          "-XX:+UnlockExperimentalVMOptions",
          "-XX:hashCode=2");
  private static final List<String> ARABIC =
      List.of(
          "-Duser.language=ar",
          "-Duser.country=EG",
          "-Duser.timezone=Pacific/Kiritimati",
          "-XX:+UnlockExperimentalVMOptions",
          "-XX:hashCode=0");

  private static final List<Variant> VARIANTS =
      List.of(
          new Variant("english", ENGLISH, false, PLAN),
          new Variant("turkish", TURKISH, false, PLAN),
          new Variant("arabic", ARABIC, false, PLAN),
          new Variant("reformatted", TURKISH, true, PLAN),
          new Variant("limited", ARABIC, false, limited()));

  // The limit is far longer than the plan takes, and `--json` shows the findings with their cells.
  private static List<String> limited() {
    var command = new ArrayList<String>(List.of("--json"));
    command.addAll(PLAN);
    command.addAll(List.of("--time-limit", "1h"));
    return command;
  }

  @Test
  void theSamePlanComesFromEveryJvmDirectoryLayoutAndTimeLimit()
      throws IOException, InterruptedException {
    Map<String, byte[]> first = null;
    for (Variant variant : VARIANTS) {
      Path site = work.resolve(variant.directory()).resolve("site");
      PlanHashTest.copyWithoutPlans(SITE, site);
      PlanHashTest.convertBase(site);
      if (variant.reformat()) {
        reformat(variant, site);
      }

      String printed = run(variant.options(), site, variant.command());

      checkPrinted(variant, printed);
      Map<String, byte[]> plan = plans(site);
      if (first == null) {
        first = plan;
        checkPlan(plan);
      } else {
        assertSame(first, plan, variant.directory());
      }
    }
  }

  // The site's files are not in canonical form, so every one is rewritten, and a plan of the
  // rewritten files is the plan of the files as they were.
  private void reformat(Variant variant, Path site) throws IOException, InterruptedException {
    Map<String, byte[]> before = designFiles(site);

    String printed = run(variant.options(), site, List.of("fmt"));

    assertTrue(printed.contains("files: 6, rewritten:"), printed);
    Map<String, byte[]> after = designFiles(site);
    assertEquals(before.keySet(), after.keySet());
    for (String name : before.keySet()) {
      if (name.startsWith("bay/") && !name.equals("bay/assembly.ae"))
        assertFalse(Arrays.equals(before.get(name), after.get(name)), name + " was kept");
    }
  }

  private static void checkPrinted(Variant variant, String printed) {
    if (variant.command().contains("--json")) {
      assertTrue(printed.contains("\"plan_id\":\"" + PLAN_ID + "\""), printed);
      assertTrue(printed.contains(MARKER_CELLS), printed);
      assertTrue(printed.contains(STEEP_CELLS), printed);
      assertTrue(printed.contains(FALLING_CELLS), printed);
      return;
    }
    List<String> lines = printed.lines().toList();
    assertEquals("planned: .ae-world/plans/" + PLAN_ID, lines.getLast(), variant.directory());
    List<String> codes =
        lines.subList(0, lines.size() - 1).stream()
            .filter(line -> line.matches("(error|warning|pending)\\[AE[0-9]{4}\\]: .*"))
            .map(line -> line.substring(line.indexOf('[') + 1, line.indexOf(']')))
            .toList();
    assertEquals(CODES, codes, variant.directory());
  }

  // Checks that the plan is the one this site is meant to give, so that agreeing runs agree on
  // something: one plan directory, with the water written before the sand it holds back. A plan
  // made with no falling blocks in mind writes the water after every solid, the sand included.
  private static void checkPlan(Map<String, byte[]> plan) {
    String directory = ".ae-world/plans/" + PLAN_ID + "/";
    assertTrue(plan.containsKey(directory + "manifest.json"), plan.keySet().toString());
    assertTrue(plan.keySet().stream().allMatch(name -> name.startsWith(directory)));
    String order = new String(plan.get(directory + "order.json"), StandardCharsets.UTF_8);
    int water = order.indexOf(WATER);
    int sand = order.indexOf(SAND);
    assertTrue(water > 0 && sand > 0 && water < sand, order);
  }

  /// Runs `ae` in a new JVM from the class path of this test, in the site's directory, and returns
  /// what it printed. The engine build in the manifest is the same in every JVM.
  private static String run(List<String> options, Path site, List<String> command)
      throws IOException, InterruptedException {
    var line = new ArrayList<String>();
    line.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    line.addAll(options);
    line.addAll(List.of("-cp", System.getProperty("java.class.path"), Main.class.getName()));
    line.addAll(command);

    // The output goes to a file beside the site, so that a wait with a bound is possible.
    Path printed = Files.createTempFile(site.getParent(), "printed", ".txt");
    var builder =
        new ProcessBuilder(line)
            .directory(site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(printed.toFile());
    // A launcher option from the environment makes the JVM print a line of its own first.
    for (String option : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
      builder.environment().remove(option);
    }
    Process process = builder.start();

    if (!process.waitFor(TIMEOUT.toSeconds(), TimeUnit.SECONDS)) {
      process.destroyForcibly();
      fail("ae " + command + " did not end in " + TIMEOUT + ": " + Files.readString(printed));
    }
    String output = Files.readString(printed);
    assertEquals(0, process.exitValue(), output);
    return output;
  }

  private static void assertSame(
      Map<String, byte[]> expected, Map<String, byte[]> actual, String name) {
    assertEquals(expected.keySet(), actual.keySet(), name);
    for (Map.Entry<String, byte[]> file : expected.entrySet()) {
      assertArrayEquals(file.getValue(), actual.get(file.getKey()), name + " " + file.getKey());
    }
  }

  private static Map<String, byte[]> designFiles(Path site) throws IOException {
    var files = new TreeMap<String, byte[]>();
    for (String name : DESIGN_FILES) {
      files.put(name, Files.readAllBytes(site.resolve(name)));
    }
    return files;
  }

  // Every file under the world's plan directory, by path.
  private static Map<String, byte[]> plans(Path site) throws IOException {
    var files = new TreeMap<String, byte[]>();
    try (Stream<Path> walk = Files.walk(site.resolve(".ae-world/plans"))) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            site.relativize(file).toString().replace(File.separatorChar, '/'),
            Files.readAllBytes(file));
      }
    }
    return files;
  }
}
