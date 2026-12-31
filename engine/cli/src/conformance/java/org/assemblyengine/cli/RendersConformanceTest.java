package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the cases of `engine/conformance/fixtures/renders` through the `ae` command, as the README
/// of the fixtures says a conformance test of `ae render` does. Each entry of the record of each
/// case that breaks nothing, declared views included, is rendered on a copy of the case's site with
/// the asset archive, and the run must write the entry's members but its `sha256` (the images of
/// the fixtures are stand-ins, so they are not the images of a drawing), the event stream and, for
/// a rendered entry, a PNG of the fixed byte layout checked below whose fingerprint is the entry's
/// `sha256`; a second run over what the first left shows that `renders/` reads back, counts
/// included. Every other directory case is copied into the plan and each run, at each view of the
/// plan, must finish and leave a `renders/` that holds its own entry and image alone. The cases are
/// the directories under `directories/`, with the site and requirement of each from the fixtures'
/// README, so a new one runs without a change here, and none is an error. The comparison cases are
/// not run here: they compare two renders made on different platforms, which `DhashTest` in the
/// engine does. Each archive case under `archives/` is laid over the asset archive and the one-box
/// plan rendered with it, so its cells are fallbacks exactly when the case breaks a rule. Each
/// bounds case under `bounds/` is the whole asset archive of a run, which must finish when the case
/// breaks nothing and be refused, with no file changed, when it breaks the bound on an entry the
/// run reads. Each totals case under `totals/` is too, run by `ae` in a JVM of its own, which must
/// finish when the case breaks nothing and be refused, with no file changed, when the entries the
/// run reads break the bound on their total. Each colors case under `colors/` gives one block of
/// the colors site a model with a `tintindex` and the same model without it, the block color
/// multiplied into its texture, and the site's `before` image must be the same with either and, for
/// a block with a color, differ from the one without the color. Each overlays case under
/// `overlays/` gives one block of the colors site a model of a cube and an element on its planes
/// and a model of the cube alone with the overlay's pixels in its side textures, and the site's
/// `before` image must be the same with either.
class RendersConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path RENDERS = FIXTURES.resolve("renders");
  private static final Path ASSETS = RENDERS.resolve("inputs").resolve("assets.zip");
  private static final Pattern ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| (none|`R-RNDR-\\d+`) \\| `([a-z/-]+)` \\|.*");
  private static final Pattern ARCHIVE_ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| (none|`R-RNDR-\\d+`) \\| `R-RNDR-\\d+`.*");
  private static final String ARCHIVES_HEADING = "## Archives";
  private static final String BOUNDS_HEADING = "## Bounds";
  private static final String BOUND_RULE = "R-RNDR-52";
  private static final String TOTALS_HEADING = "## Totals";
  private static final String TOTAL_RULE = "R-RNDR-53";
  private static final String COLORS_HEADING = "## Colors";
  private static final Pattern COLOR_ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| `[^`]+` \\| -?\\d+ \\| (none|`[0-9A-F]{6}`) \\|.*");
  private static final String OVERLAYS_HEADING = "## Overlays";
  private static final Pattern OVERLAY_ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| (`[^`]+`) \\| `R-RNDR-70` \\|.*");
  private static final String COLORS_PLAN = "p-50b3815b86228b61";
  private static final String COLORS_SITE = "renders/inputs/colors";
  // Room for the 512 MiB of entries a totals case's run holds and for the copy `readNBytes` makes
  // of one entry, beside the render itself.
  private static final String TOTALS_HEAP = "-Xmx1g";
  private static final String ONE_BOX_PLAN = "p-fa33de085ac59a25";
  private static final String ONE_BOX_SITE = "plan-directory/one-box";
  private static final String LEGACY = ".ae-world/history/legacy/plans/";
  private static final List<String> KERNEL_VIEWS = List.of("top", "iso");
  // The one-box plan writes stone at each of its cells, so an `after` image counts every one of
  // them as a fallback when stone has no assets.
  private static final long ONE_BOX_CELLS = 256;
  // A fixed time for an entry a case adds, so the archive's bytes do not depend on the clock.
  private static final LocalDateTime ADDED_ENTRY_TIME = LocalDateTime.of(1980, 1, 1, 0, 0);

  /// A row of the directories table: the case, the requirement it breaks or `none`, and its site.
  private record Case(String name, String breaks, String site) {
    // The one plan of the case's site.
    String plan() throws IOException {
      try (Stream<Path> list = Files.list(FIXTURES.resolve(site).resolve(".ae/plans"))) {
        List<String> plans = list.map(p -> p.getFileName().toString()).toList();
        assertEquals(1, plans.size(), site + " holds one plan");
        return plans.getFirst();
      }
    }

    // The views of the case's plan: `top`, `iso` and each its `views.json` holds.
    List<String> views() throws IOException {
      var views = new ArrayList<>(KERNEL_VIEWS);
      Path file = FIXTURES.resolve(site).resolve(".ae/plans").resolve(plan()).resolve("views.json");
      if (Files.exists(file)) {
        var read =
            assertInstanceOf(
                ReadResult.Accepted.class, CanonicalJson.read(Files.readAllBytes(file)));
        var declared = (JsonArray) ((JsonObject) read.value()).members().get("views");
        declared.elements().forEach(v -> views.add(text((JsonObject) v, "name")));
      }
      return views;
    }
  }

  /// The one entry a run wrote and the bytes of its image, which compare by their content.
  private record Drawn(JsonObject entry, ByteBuffer image) {}

  // The case directories, each with the row of the README that gives its site and what it breaks.
  // A directory without a row is an error, and so is none at all.
  private static List<Case> cases() throws IOException {
    var rows = new LinkedHashMap<String, Case>();
    for (String line : Files.readAllLines(RENDERS.resolve("README.md"), StandardCharsets.UTF_8)) {
      Matcher row = ROW.matcher(line);
      if (row.matches()) {
        rows.put(row.group(1), new Case(row.group(1), row.group(2).replace("`", ""), row.group(3)));
      }
    }
    List<Path> directories;
    try (Stream<Path> list = Files.list(RENDERS.resolve("directories"))) {
      directories = list.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(directories.isEmpty(), "the renders fixtures hold no directory case");
    var cases = new ArrayList<Case>();
    for (Path directory : directories) {
      String name = directory.getFileName().toString();
      cases.add(Objects.requireNonNull(rows.get(name), "the README has no row for " + name));
    }
    return cases;
  }

  // The cases under a directory of the fixtures, each with what its row under the heading says it
  // breaks. A directory without a row is an error, and so is none at all.
  private static Map<String, String> rowCases(String heading, String kind) throws IOException {
    return rowCases(heading, kind, ARCHIVE_ROW);
  }

  // The cases under a directory of the fixtures, each with the second group of its row under the
  // heading. A directory without a row is an error, and so is none at all.
  private static Map<String, String> rowCases(String heading, String kind, Pattern rowPattern)
      throws IOException {
    var rows = new LinkedHashMap<String, String>();
    boolean within = false;
    for (String line : Files.readAllLines(RENDERS.resolve("README.md"), StandardCharsets.UTF_8)) {
      if (line.startsWith("## ")) {
        within = line.equals(heading);
      }
      Matcher row = rowPattern.matcher(line);
      if (within && row.matches()) {
        rows.put(row.group(1), row.group(2).replace("`", ""));
      }
    }
    List<Path> directories;
    try (Stream<Path> list = Files.list(RENDERS.resolve(kind))) {
      directories = list.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(directories.isEmpty(), "the renders fixtures hold no case in " + kind);
    var cases = new LinkedHashMap<String, String>();
    for (Path directory : directories) {
      String name = directory.getFileName().toString();
      cases.put(name, Objects.requireNonNull(rows.get(name), "the README has no row for " + name));
    }
    return cases;
  }

  @TestFactory
  Stream<DynamicTest> everyArchiveCaseDrawsThePlansCellsAsItsRowSays() throws IOException {
    Map<String, String> cases = rowCases(ARCHIVES_HEADING, "archives");
    assertTrue(cases.containsValue("none"), "no archive case breaks nothing");
    assertTrue(
        cases.values().stream().anyMatch(breaks -> !breaks.equals("none")),
        "no archive case breaks a rule");

    return cases.entrySet().stream()
        .map(c -> dynamicTest(c.getKey(), () -> runArchive(c.getKey(), c.getValue())));
  }

  @TestFactory
  Stream<DynamicTest> everyBoundsCaseFinishesOrIsRefusedAsItsRowSays() throws IOException {
    Map<String, String> cases = rowCases(BOUNDS_HEADING, "bounds");
    assertTrue(cases.containsValue("none"), "no bounds case breaks nothing");
    assertTrue(cases.containsValue(BOUND_RULE), "no bounds case breaks " + BOUND_RULE);

    return cases.entrySet().stream()
        .map(c -> dynamicTest(c.getKey(), () -> runBounds(c.getKey(), c.getValue())));
  }

  @TestFactory
  Stream<DynamicTest> everyTotalsCaseFinishesOrIsRefusedAsItsRowSays() throws IOException {
    Map<String, String> cases = rowCases(TOTALS_HEADING, "totals");
    assertTrue(cases.containsValue("none"), "no totals case breaks nothing");
    assertTrue(cases.containsValue(TOTAL_RULE), "no totals case breaks " + TOTAL_RULE);

    return cases.entrySet().stream()
        .map(c -> dynamicTest(c.getKey(), () -> runTotals(c.getKey(), c.getValue())));
  }

  @TestFactory
  Stream<DynamicTest> everyColorsCaseDrawsTheSameWithItsColorInTheTextureAsWithItsTintindex()
      throws IOException {
    Map<String, String> cases = rowCases(COLORS_HEADING, "colors", COLOR_ROW);
    assertTrue(cases.containsValue("none"), "no colors case takes no color");
    assertTrue(
        cases.values().stream().anyMatch(color -> !color.equals("none")),
        "no colors case takes a color");

    return cases.entrySet().stream()
        .map(c ->
            dynamicTest(c.getKey(), () -> runColors(c.getKey(), !c.getValue().equals("none"))));
  }

  @TestFactory
  Stream<DynamicTest> everyOverlaysCaseDrawsTheSameWithItsOverlayAsAnElementAsInItsTexture()
      throws IOException {
    return rowCases(OVERLAYS_HEADING, "overlays", OVERLAY_ROW).keySet().stream()
        .map(name -> dynamicTest(name, () -> runOverlays(name)));
  }

  @TestFactory
  Stream<DynamicTest> everyEntryOfTheCasesThatBreakNothingRendersAsItsRecordSays()
      throws IOException {
    List<Case> accepted = cases().stream().filter(c -> c.breaks().equals("none")).toList();
    assertFalse(accepted.isEmpty(), "the renders fixtures hold no case that breaks nothing");

    var tests = new ArrayList<DynamicTest>();
    for (Case directory : accepted) {
      List<JsonObject> entries = entries(directory);
      assertFalse(entries.isEmpty(), directory.name() + " holds no entry");
      List<String> findings = findings(directory);
      int failed = 0;
      for (JsonObject entry : entries) {
        String view = text(entry, "view");
        String image = text(entry, "image");
        int at = entry.members().containsKey("failed") ? failed++ : -1;
        tests.add(
            dynamicTest(
                directory.name() + " " + view + " " + image,
                () -> runEntry(directory, entry, at < 0 ? null : findings.get(at))));
      }
      assertEquals(findings.size(), failed, directory.name() + " findings.txt");
    }
    return tests.stream();
  }

  @TestFactory
  Stream<DynamicTest> everyCaseThatBreaksARuleIsRenderedOver() throws IOException {
    List<Case> broken = cases().stream().filter(c -> !c.breaks().equals("none")).toList();
    assertFalse(broken.isEmpty(), "the renders fixtures hold no case that breaks a rule");
    return broken.stream().map(c -> dynamicTest(c.name(), () -> runReplacement(c)));
  }

  @Test
  void aRunReplacesAnImageAndItsRecordByMoveNeverByWritingInPlace() throws IOException {
    // `wrong-image-hash` holds an image and a record that disagree, so a run renders over both. A
    // hard link to each keeps the file the run replaced, where a file written in place would show
    // its new bytes through the link.
    Case directory =
        cases().stream().filter(c -> c.name().equals("wrong-image-hash")).findFirst().orElseThrow();
    Path work = site(directory);
    try {
      String plan = directory.plan();
      Path renders = work.resolve(LEGACY + plan + "/renders");
      CaseFiles.copy(directoryOf(directory).resolve("renders"), renders);
      Path imageLink =
          Files.createLink(work.resolve("image-link"), renders.resolve("top.change.png"));
      Path recordLink =
          Files.createLink(work.resolve("record-link"), renders.resolve("renders.json"));
      byte[] image = Files.readAllBytes(imageLink);
      byte[] record = Files.readAllBytes(recordLink);

      CaseFiles.Run run = render(work, plan, "top", "change", true);

      assertEquals(0, run.status(), run.out());
      assertArrayEquals(image, Files.readAllBytes(imageLink), "R-RNDR-74 image");
      assertArrayEquals(record, Files.readAllBytes(recordLink), "R-RNDR-74 record");
      assertFalse(Arrays.equals(image, Files.readAllBytes(renders.resolve("top.change.png"))));
      assertFalse(Arrays.equals(record, Files.readAllBytes(renders.resolve("renders.json"))));
    } finally {
      CaseFiles.delete(work);
    }
  }

  private static List<JsonObject> entries(Case directory) throws IOException {
    byte[] bytes = Files.readAllBytes(directoryOf(directory).resolve("renders/renders.json"));
    var read = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes));
    var images = (JsonArray) ((JsonObject) read.value()).members().get("images");
    return images.elements().stream().map(JsonObject.class::cast).toList();
  }

  // The finding lines of a case's `findings.txt`, none when it has no such file.
  private static List<String> findings(Case directory) throws IOException {
    Path file = directoryOf(directory).resolve("findings.txt");
    return Files.exists(file) ? CaseFiles.lines(file) : List.of();
  }

  private static Path directoryOf(Case directory) {
    return RENDERS.resolve("directories").resolve(directory.name());
  }

  private static String text(JsonObject object, String member) {
    return ((JsonString) object.members().get(member)).value();
  }

  // A fresh site: the case's site and the asset archive as `assets.zip`.
  private static Path site(Case directory) throws IOException {
    Path work = Files.createTempDirectory("renders-case");
    CaseFiles.copy(FIXTURES.resolve(directory.site()), work);
    WorldPlanCases.convert(work);
    Files.copy(ASSETS, work.resolve("assets.zip"));
    return work;
  }

  private static CaseFiles.Run render(
      Path work, String plan, String view, String image, boolean json) {
    return render(work, plan, view, image, json, List.of());
  }

  private static CaseFiles.Run render(
      Path work, String plan, String view, String image, boolean json, List<String> camera) {
    var arguments = new ArrayList<String>();
    if (json) {
      arguments.add("--json");
    }
    arguments.addAll(List.of("render", plan, "--assets", "assets.zip"));
    arguments.addAll(List.of("--view", view, "--image", image));
    arguments.addAll(camera);
    return CaseFiles.run(arguments, work);
  }

  // The options that give an entry's camera, none for an entry in the default slot.
  private static List<String> cameraOptions(JsonObject entry) {
    if (!entry.members().containsKey("camera")) {
      return List.of();
    }

    var camera = (JsonObject) entry.members().get("camera");
    var shift = (JsonArray) camera.members().get("shift");
    return List.of(
        "--orbit", number(camera.members().get("orbit")),
        "--tilt", number(camera.members().get("tilt")),
        "--distance", number(camera.members().get("distance")),
        "--shift",
            shift.elements().stream()
                .map(RendersConformanceTest::number)
                .collect(Collectors.joining(",")));
  }

  private static String number(JsonValue value) {
    return Long.toString(((JsonInteger) value).value());
  }

  // Renders one entry of a record that breaks nothing, as a stream and as text, and checks them.
  private void runEntry(Case directory, JsonObject entry, String findingLine) throws IOException {
    Path work = site(directory);
    try {
      String plan = directory.plan();
      String view = text(entry, "view");
      String image = text(entry, "image");
      String slot = entry.members().containsKey("camera") ? ".camera" : "";
      String path = LEGACY + plan + "/renders/" + view + "." + image + slot + ".png";
      boolean failed = entry.members().containsKey("failed");
      List<String> camera = cameraOptions(entry);

      CaseFiles.Run json = render(work, plan, view, image, true, camera);

      assertEquals("", json.err(), "stderr");
      assertEquals(0, json.status(), json.out());
      String started =
          "{\"command\":\"render\",\"event\":\"started\",\"image\":\""
              + image
              + "\",\"plan_id\":\""
              + plan
              + "\",\"view\":\""
              + view
              + "\"}\n";
      String finished =
          failed
              ? "{\"event\":\"finished\",\"findings\":["
                  + new String(
                      CanonicalJson.write(entry.members().get("failed")), StandardCharsets.UTF_8)
                  + "]}\n"
              : "{\"event\":\"finished\",\"findings\":[],\"path\":\"" + path + "\"}\n";
      assertEquals(started + finished, json.out());
      JsonObject written = onlyEntry(work, plan);
      assertEquals(withoutImageHash(entry), withoutImageHash(written));
      if (failed) {
        assertFalse(Files.exists(work.resolve(path)), "a failed view writes no image");
      } else {
        byte[] file = Files.readAllBytes(work.resolve(path));
        assertSectionSevenPng(file);
        assertEquals(Fingerprint.of(file).text(), text(written, "sha256"), "R-RNDR-75");
      }

      // A second run reads the record and image the first left, and prints for text.
      CaseFiles.Run text = render(work, plan, view, image, false, camera);
      assertEquals("", text.err(), "stderr");
      assertEquals(0, text.status(), text.out());
      if (failed) {
        assertEquals(List.of(findingLine), CaseFiles.printedFindings(text.out()), "findings");
        assertTrue(text.out().lines().noneMatch(l -> l.startsWith("rendered: ")), text.out());
      } else {
        assertEquals("rendered: " + path + "\n", text.out());
      }
    } finally {
      CaseFiles.delete(work);
    }
  }

  // The one entry of the record a run left in a site that had none.
  private static JsonObject onlyEntry(Path work, String plan) throws IOException {
    byte[] bytes = Files.readAllBytes(work.resolve(LEGACY + plan + "/renders/renders.json"));
    var read = assertInstanceOf(ReadResult.Accepted.class, CanonicalJson.read(bytes));
    var root = (JsonObject) read.value();
    assertEquals(plan, text(root, "plan_id"));
    var images = (JsonArray) root.members().get("images");
    assertEquals(1, images.elements().size());
    return (JsonObject) images.elements().getFirst();
  }

  // Renders the one-box plan's `after` image from the top with the archive case's files laid over
  // the asset archive: stone is a fallback at every cell of the plan when the case breaks a rule
  // of the archive, and at none when it breaks nothing.
  private void runArchive(String name, String breaks) throws IOException {
    Path work = Files.createTempDirectory("renders-archive");
    try {
      CaseFiles.copy(FIXTURES.resolve(ONE_BOX_SITE), work);
      WorldPlanCases.convert(work);
      Map<String, byte[]> files = CaseFiles.read(RENDERS.resolve("archives").resolve(name));
      assertFalse(files.isEmpty(), name + " holds no file");
      Files.write(work.resolve("assets.zip"), laidOver(Files.readAllBytes(ASSETS), files));

      CaseFiles.Run run = render(work, ONE_BOX_PLAN, "top", "after", true);

      assertEquals("", run.err(), "stderr");
      assertEquals(0, run.status(), run.out());
      var fallbacks = (JsonInteger) onlyEntry(work, ONE_BOX_PLAN).members().get("plan_fallbacks");
      assertEquals(
          breaks.equals("none") ? 0 : ONE_BOX_CELLS, fallbacks.value(), name + " breaks " + breaks);
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Renders the one-box plan's `after` image from the top with the bounds case's archive. A case
  // that breaks nothing finishes; one that breaks the size bound on an entry emits `started` and
  // then `refused`
  // with the one finding `AE7003` `entry_too_large`, and changes no file.
  private void runBounds(String name, String breaks) throws IOException {
    Path work = Files.createTempDirectory("renders-bounds");
    try {
      CaseFiles.copy(FIXTURES.resolve(ONE_BOX_SITE), work);
      WorldPlanCases.convert(work);
      Files.copy(
          RENDERS.resolve("bounds").resolve(name).resolve("assets.zip"),
          work.resolve("assets.zip"));
      Map<String, byte[]> before = CaseFiles.read(work);

      CaseFiles.Run run = render(work, ONE_BOX_PLAN, "top", "after", true);

      assertEquals("", run.err(), "stderr");
      String started =
          "{\"command\":\"render\",\"event\":\"started\",\"image\":\"after\",\"plan_id\":\""
              + ONE_BOX_PLAN
              + "\",\"view\":\"top\"}\n";
      if (breaks.equals("none")) {
        String path = LEGACY + ONE_BOX_PLAN + "/renders/top.after.png";
        assertEquals(0, run.status(), run.out());
        assertEquals(
            started + "{\"event\":\"finished\",\"findings\":[],\"path\":\"" + path + "\"}\n",
            run.out());
      } else {
        assertEquals(BOUND_RULE, breaks, name);
        assertEquals(1, run.status(), run.out());
        assertEquals(
            started
                + "{\"event\":\"refused\",\"findings\":[{\"cause\":\"entry_too_large\","
                + "\"code\":\"AE7003\",\"message\":\"The asset archive assets.zip cannot be read:"
                + " entry_too_large.\",\"name\":\"assets.zip\"}]}\n",
            run.out());
        CaseFiles.assertSameFiles(before, CaseFiles.read(work));
      }
    } finally {
      CaseFiles.delete(work);
    }
  }

  // Renders the one-box plan's `after` image from the top with the totals case's archive, in a JVM
  // of its own whose heap holds the 512 MiB a run may read, so the outcome does not depend on the
  // test JVM's heap. A case that breaks nothing finishes; one that breaks the bound on the total of
  // the entries emits `started` and then `refused` with the one finding `AE7003`
  // `entries_too_large`, and changes no file.
  private void runTotals(String name, String breaks) throws IOException, InterruptedException {
    Path work = Files.createTempDirectory("renders-totals");
    Path errors = Files.createTempFile("renders-totals", ".stderr");
    try {
      CaseFiles.copy(FIXTURES.resolve(ONE_BOX_SITE), work);
      WorldPlanCases.convert(work);
      Files.copy(
          RENDERS.resolve("totals").resolve(name).resolve("assets.zip"),
          work.resolve("assets.zip"));
      Map<String, byte[]> before = CaseFiles.read(work);

      Process process =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  TOTALS_HEAP,
                  "-XX:+UseSerialGC",
                  "-cp",
                  System.getProperty("java.class.path"),
                  Main.class.getName(),
                  "--json",
                  "render",
                  ONE_BOX_PLAN,
                  "--assets",
                  "assets.zip",
                  "--view",
                  "top",
                  "--image",
                  "after")
              .directory(work.toFile())
              .redirectError(errors.toFile())
              .start();
      String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      int status = process.waitFor();

      // Notes the JVM prints on its own, such as the one for `JDK_JAVA_OPTIONS`, go to stderr and
      // must not change what is asserted, so stderr only explains a failure.
      String explanation = out + Files.readString(errors, StandardCharsets.UTF_8);
      String started =
          "{\"command\":\"render\",\"event\":\"started\",\"image\":\"after\",\"plan_id\":\""
              + ONE_BOX_PLAN
              + "\",\"view\":\"top\"}\n";
      if (breaks.equals("none")) {
        String path = LEGACY + ONE_BOX_PLAN + "/renders/top.after.png";
        assertEquals(0, status, explanation);
        assertEquals(
            started + "{\"event\":\"finished\",\"findings\":[],\"path\":\"" + path + "\"}\n",
            out,
            explanation);
      } else {
        assertEquals(TOTAL_RULE, breaks, name);
        assertEquals(1, status, explanation);
        assertEquals(
            started
                + "{\"event\":\"refused\",\"findings\":[{\"cause\":\"entries_too_large\","
                + "\"code\":\"AE7003\",\"message\":\"The asset archive assets.zip cannot be read:"
                + " entries_too_large.\",\"name\":\"assets.zip\"}]}\n",
            out,
            explanation);
        CaseFiles.assertSameFiles(before, CaseFiles.read(work));
      }
    } finally {
      CaseFiles.delete(work);
      Files.deleteIfExists(errors);
    }
  }

  // Renders the colors site's `before` image in the iso view with the case's `tinted/` laid over
  // the asset archive, then with its `untinted/` laid over that too, and then with only the models
  // of `untinted/`. The first two draw the same image, and for a case
  // with a color the third does not, so the color shows in the scene.
  private void runColors(String name, boolean colored) throws IOException {
    Path directory = RENDERS.resolve("colors").resolve(name);
    Map<String, byte[]> tinted = CaseFiles.read(directory.resolve("tinted"));
    Map<String, byte[]> untinted = CaseFiles.read(directory.resolve("untinted"));
    assertFalse(tinted.isEmpty(), name + " holds no tinted file");
    var both = new TreeMap<>(tinted);
    both.putAll(untinted);
    var models = new TreeMap<>(tinted);
    untinted.forEach((entry, bytes) -> {
      if (entry.endsWith(".json")) {
        models.put(entry, bytes);
      }
    });

    Drawn withTintindex = drawColors(tinted);
    Drawn withColor = drawColors(both);
    Drawn withNeither = drawColors(models);

    assertEquals(
        withoutAssets(withTintindex.entry()), withoutAssets(withColor.entry()), name + " entry");
    assertEquals(withTintindex.image(), withColor.image(), name + " image");
    if (colored) {
      assertFalse(
          withTintindex.image().equals(withNeither.image()),
          name + " draws the same without its color");
    }
  }

  // Renders the colors site's `before` image in the iso view with the case's `layered/` laid over
  // the asset archive and then with its `flat/`. The overlay element lies on the planes of the
  // cube's sides, so the two draw the same image only if the later of two faces at one distance
  // shows.
  private void runOverlays(String name) throws IOException {
    Path directory = RENDERS.resolve("overlays").resolve(name);
    Map<String, byte[]> layered = CaseFiles.read(directory.resolve("layered"));
    Map<String, byte[]> flat = CaseFiles.read(directory.resolve("flat"));
    assertFalse(layered.isEmpty(), name + " holds no layered file");
    assertFalse(flat.isEmpty(), name + " holds no flat file");

    Drawn withElement = drawColors(layered);
    Drawn withTexture = drawColors(flat);

    assertEquals(
        withoutAssets(withElement.entry()), withoutAssets(withTexture.entry()), name + " entry");
    assertEquals(withElement.image(), withTexture.image(), name + " image");
  }

  // The colors site's `before` image in the iso view, rendered with these files laid over the asset
  // archive.
  private static Drawn drawColors(Map<String, byte[]> files) throws IOException {
    Path work = Files.createTempDirectory("renders-colors");
    try {
      CaseFiles.copy(FIXTURES.resolve(COLORS_SITE), work);
      WorldPlanCases.convert(work);
      Files.write(work.resolve("assets.zip"), laidOver(Files.readAllBytes(ASSETS), files));

      CaseFiles.Run run = render(work, COLORS_PLAN, "iso", "before", true);

      assertEquals("", run.err(), "stderr");
      assertEquals(0, run.status(), run.out());
      byte[] image =
          Files.readAllBytes(work.resolve(LEGACY + COLORS_PLAN + "/renders/iso.before.png"));
      assertSectionSevenPng(image);
      return new Drawn(onlyEntry(work, COLORS_PLAN), ByteBuffer.wrap(image).asReadOnlyBuffer());
    } finally {
      CaseFiles.delete(work);
    }
  }

  // An entry without its `assets`, the fingerprint of an archive that differs by design.
  private static JsonObject withoutAssets(JsonObject entry) {
    Map<String, JsonValue> members = new LinkedHashMap<>(entry.members());
    members.remove("assets");
    return new JsonObject(members);
  }

  // An entry without its `sha256`: the images of the fixtures are stand-ins, so a run writes the
  // bytes of its own drawing.
  private static JsonObject withoutImageHash(JsonObject entry) {
    Map<String, JsonValue> members = new LinkedHashMap<>(entry.members());
    members.remove("sha256");
    return new JsonObject(members);
  }

  // The bytes of a zip archive whose entries are those of `archive`, in order and with their times,
  // each that `files` names holding the file's bytes, followed by the files it does not name.
  private static byte[] laidOver(byte[] archive, Map<String, byte[]> files) throws IOException {
    var out = new ByteArrayOutputStream();
    var left = new TreeMap<>(files);
    try (var in = new ZipInputStream(new ByteArrayInputStream(archive));
        var zip = new ZipOutputStream(out)) {
      for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
        byte[] bytes = in.readAllBytes();
        byte[] replaced = left.remove(entry.getName());
        var copy = new ZipEntry(entry.getName());
        copy.setTime(entry.getTime());
        zip.putNextEntry(copy);
        zip.write(replaced == null ? bytes : replaced);
        zip.closeEntry();
      }
      for (Map.Entry<String, byte[]> file : left.entrySet()) {
        var added = new ZipEntry(file.getKey());
        added.setTimeLocal(ADDED_ENTRY_TIME);
        zip.putNextEntry(added);
        zip.write(file.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  // Copies the case's `renders/` into its plan and runs every view of the plan with the image
  // `change`, each on a fresh copy: the run finishes, and `renders/` is left holding the record of
  // its entry alone and the entry's image when it drew one.
  private void runReplacement(Case directory) throws IOException {
    for (String view : directory.views()) {
      Path work = site(directory);
      try {
        String plan = directory.plan();
        String renders = LEGACY + plan + "/renders";
        CaseFiles.copy(directoryOf(directory).resolve("renders"), work.resolve(renders));

        CaseFiles.Run run = render(work, plan, view, "change", true);

        String where = directory.name() + " " + view;
        assertEquals("", run.err(), where);
        assertEquals(0, run.status(), where + " " + run.out());
        JsonObject entry = onlyEntry(work, plan);
        assertEquals(view, text(entry, "view"), where);
        assertEquals("change", text(entry, "image"), where);

        Map<String, byte[]> left = CaseFiles.read(work.resolve(renders));
        boolean drawn = !entry.members().containsKey("failed");
        assertEquals(
            drawn ? Set.of("renders.json", view + ".change.png") : Set.of("renders.json"),
            left.keySet(),
            where);
        if (drawn) {
          assertEquals(
              Fingerprint.of(left.get(view + ".change.png")).text(), text(entry, "sha256"), where);
        }
      } finally {
        CaseFiles.delete(work);
      }
    }
  }

  // Checks the bytes against the fixed PNG layout: the chunks with their CRCs, the header, the
  // sizes of the
  // IDAT chunks, the zlib header 78 da and its single stream, and 900 rows of filter type 0.
  private static void assertSectionSevenPng(byte[] file) {
    byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    assertArrayEquals(signature, Arrays.copyOf(file, 8), "R-RNDR-30 signature");
    var types = new ArrayList<String>();
    var data = new ByteArrayOutputStream();
    List<Integer> idatSizes = new ArrayList<>();
    byte[] header = null;
    int at = 8;
    while (at < file.length) {
      int length = ByteBuffer.wrap(file, at, 4).getInt();
      String type = new String(file, at + 4, 4, StandardCharsets.ISO_8859_1);
      byte[] chunk = Arrays.copyOfRange(file, at + 8, at + 8 + length);
      var crc = new CRC32();
      crc.update(file, at + 4, 4 + length);
      assertEquals((int) crc.getValue(), ByteBuffer.wrap(file, at + 8 + length, 4).getInt(), type);
      types.add(type);
      if (type.equals("IHDR")) {
        header = chunk;
      } else if (type.equals("IDAT")) {
        data.writeBytes(chunk);
        idatSizes.add(length);
      }
      at += 12 + length;
    }
    assertEquals(at, file.length, "nothing after IEND");
    assertEquals("IHDR", types.getFirst(), "R-RNDR-30");
    assertEquals("IEND", types.getLast(), "R-RNDR-30");
    assertTrue(types.subList(1, types.size() - 1).stream().allMatch("IDAT"::equals), "R-RNDR-30");
    assertFalse(types.size() < 3, "one or more IDAT");
    var expected = ByteBuffer.allocate(13).putInt(1600).putInt(900).put(new byte[] {8, 2, 0, 0, 0});
    assertArrayEquals(expected.array(), header, "R-RNDR-31");
    for (int i = 0; i < idatSizes.size() - 1; i++) {
      assertEquals(65_536, idatSizes.get(i), "R-RNDR-32");
    }
    assertTrue(idatSizes.getLast() >= 1 && idatSizes.getLast() <= 65_536, "R-RNDR-32");
    byte[] zlib = data.toByteArray();
    assertEquals(0x78, zlib[0] & 0xFF, "R-RNDR-33");
    assertEquals(0xDA, zlib[1] & 0xFF, "R-RNDR-33");
    byte[] rows = new byte[900 * 4801 + 1];
    try (var inflater = new Inflater()) {
      inflater.setInput(zlib);
      int total = 0;
      while (!inflater.finished() && total < rows.length) {
        total += inflater.inflate(rows, total, rows.length - total);
      }
      assertTrue(inflater.finished(), "R-RNDR-33");
      assertEquals(0, inflater.getRemaining(), "nothing after the zlib stream");
      assertEquals(900 * 4801, total, "R-RNDR-34");
    } catch (DataFormatException e) {
      throw new AssertionError("R-RNDR-33: the zlib stream is corrupt", e);
    }
    for (int row = 0; row < 900; row++) {
      assertEquals(0, rows[row * 4801], "R-RNDR-34 filter type of row " + row);
    }
  }
}
