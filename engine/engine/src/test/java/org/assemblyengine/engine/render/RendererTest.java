package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Scene;
import org.assemblyengine.engine.render.raster.TinyScene;
import org.assemblyengine.engine.render.raster.View;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins `ae render` as a run of the engine: the six images of the one-box plan, what `renders/`
/// holds after one run and after several, that a run is deterministic, that a failed view is
/// recorded and not refused, that a `renders/` which breaks a rule is rendered over, and that every
/// refusal leaves each file as it was. Stone has assets in the fixtures' archive, so only the
/// chest, which has no elements, is a fallback.
class RendererTest {
  private static final String RENDERS = ".ae/plans/" + RenderFixtures.ONE_BOX_PLAN + "/renders";
  private static final Pattern ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| (none|`R-RNDR-\\d+`) \\| `([a-z/-]+)` \\|.*");

  @TempDir Path site;

  private RenderOutcome render(String plan, View view, ImageKind image) throws IOException {
    return render(plan, view.text(), image);
  }

  private RenderOutcome render(String plan, String view, ImageKind image) throws IOException {
    return new Renderer(site).render(new RenderRequest(plan, "assets.zip", view, image));
  }

  private RenderOutcome renderOneBox(View view, ImageKind image) throws IOException {
    return render(RenderFixtures.ONE_BOX_PLAN, view, image);
  }

  private Map<String, String> files() throws IOException {
    return filesUnder(site);
  }

  private RendersFile.Entry.Rendered entry(View view, ImageKind image) throws IOException {
    return RenderFixtures.manifest(site.resolve(RENDERS)).entries().stream()
        .filter(entry -> entry.view().equals(view.text()) && entry.image() == image)
        .map(entry -> assertInstanceOf(RendersFile.Entry.Rendered.class, entry))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void rendersEveryViewAndImageOfThePlanAndRecordsThem() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);

    for (View view : View.values()) {
      for (ImageKind image : ImageKind.values()) {
        var rendered = assertInstanceOf(RenderOutcome.Rendered.class, renderOneBox(view, image));
        assertEquals(RENDERS + "/" + view.text() + "." + image.text() + ".png", rendered.path());
      }
    }

    // The frame is the floor at y 0. The scene is 32 by 9 by 32 cells, of which the stored snapshot
    // read the 16 by 9 by 16 of the frame's columns: so no unknown cell in the columns and 6912 in
    // the margin.
    var manifest = RenderFixtures.manifest(site.resolve(RENDERS));
    assertEquals(
        List.of("iso.after", "iso.before", "iso.change", "top.after", "top.before", "top.change"),
        manifest.entries().stream().map(e -> e.view() + "." + e.image().text()).toList());

    for (View view : View.values()) {
      var before = entry(view, ImageKind.BEFORE);
      assertEquals(new Frame(new Position(0, 0, 0), new Position(15, 0, 15)), before.frame());
      // Stone fills y -8 to -1 below the floor and has assets. The chest stands at (0, 0, 0) and
      // has none, so it is the one fallback, at a cell of the plan.
      assertEquals(new Scene.Counts(0, 6912, 1, 1), before.counts());
      // The plan sets the 256 cells of the floor to stone, which replaces the chest.
      assertEquals(new Scene.Counts(0, 6912, 0, 0), entry(view, ImageKind.AFTER).counts());
      assertEquals(new Scene.Counts(0, 6912, 0, 0), entry(view, ImageKind.CHANGE).counts());
    }
  }

  @Test
  void aPlanOfConfirmCellsIsFramedByThemAndTintsThemOrange() throws IOException {
    RenderFixtures.lay(RenderFixtures.ADOPT_ALL, site);
    Path renders = site.resolve(".ae/plans/" + RenderFixtures.ADOPT_ALL_PLAN + "/renders");

    for (ImageKind image : ImageKind.values()) {
      assertInstanceOf(
          RenderOutcome.Rendered.class,
          render(RenderFixtures.ADOPT_ALL_PLAN, View.TOP, image),
          "a plan whose cells are all confirm cells has cells (R-RNDR-36)");
    }

    // The plan writes nothing and confirms the stone at x 0 to 1, y -2 to -1 and z 0, so those
    // cells are its frame. The scene is 18 by 10 by 17 cells from (-8, -10, -8), of
    // which the stored snapshot's one `ok` chunk reads the 10 by 10 by 9 from (0, -10, 0): the
    // frame's columns are all read and the other 2160 cells are the margin's unknown cells. Stone
    // has assets and the chest at y 0 is above the frame, so nothing is a fallback.
    for (RendersFile.Entry entry : RenderFixtures.manifest(renders).entries()) {
      var rendered = assertInstanceOf(RendersFile.Entry.Rendered.class, entry);
      assertEquals(new Frame(new Position(0, -2, 0), new Position(1, -1, 0)), rendered.frame());
      assertEquals(new Scene.Counts(0, 2160, 0, 0), rendered.counts());
    }

    byte[] before = rows(renders.resolve("top.before.png"));
    byte[] after = rows(renders.resolve("top.after.png"));
    byte[] change = rows(renders.resolve("top.change.png"));
    // The pixel (700, 450) looks down at the top of the confirm cell (0, -1, 0). A confirm cell
    // keeps the stored snapshot's stone in every image, and only `change` tints it, orange.
    int drawn = TinyScene.pixel(after, 700, 450);
    assertEquals(drawn, TinyScene.pixel(before, 700, 450));
    assertEquals(tinted(drawn, 0xFF9100), TinyScene.pixel(change, 700, 450));
    // The pixel (999, 848) looks down at the stone of (1, -1, 1), which is no cell of the plan.
    assertEquals(TinyScene.pixel(after, 999, 848), TinyScene.pixel(change, 999, 848));
  }

  // The rows of a PNG the run wrote.
  private static byte[] rows(Path image) throws IOException {
    return ((Reading.Accepted<byte[]>) PngFile.read(Files.readAllBytes(image))).value();
  }

  // A color under a tint at 40 percent, rounded down in each channel.
  private static int tinted(int drawn, int tint) {
    int color = 0;
    for (int shift = 16; shift >= 0; shift -= 8) {
      int mixed = (60 * (drawn >> shift & 0xFF) + 40 * (tint >> shift & 0xFF)) / 100;
      color |= mixed << shift;
    }
    return color;
  }

  @Test
  void everyImageFollowsTheEncodingAndItsEntryNamesTheArchive() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    renderOneBox(View.TOP, ImageKind.CHANGE);
    renderOneBox(View.ISO, ImageKind.BEFORE);

    for (RendersFile.Entry entry : RenderFixtures.manifest(site.resolve(RENDERS)).entries()) {
      var rendered = assertInstanceOf(RendersFile.Entry.Rendered.class, entry);
      byte[] file = Files.readAllBytes(site.resolve(RENDERS).resolve(rendered.imageName()));

      assertInstanceOf(Reading.Accepted.class, PngFile.read(file));
      assertEquals(
          Fingerprint.of(Files.readAllBytes(site.resolve("assets.zip"))).text(), rendered.assets());
    }
  }

  @Test
  void twoRunsOfOneImageWriteTheSameBytes() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    renderOneBox(View.ISO, ImageKind.CHANGE);
    Map<String, String> first = files();

    renderOneBox(View.ISO, ImageKind.CHANGE);

    assertEquals(first, files());
  }

  @Test
  void aRunAddsOrReplacesItsEntryAndKeepsEveryOtherEntryAndImage() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    renderOneBox(View.TOP, ImageKind.AFTER);
    Path top = site.resolve(RENDERS).resolve("top.after.png");
    byte[] image = Files.readAllBytes(top);

    renderOneBox(View.ISO, ImageKind.BEFORE);
    renderOneBox(View.ISO, ImageKind.BEFORE);

    assertArrayEquals(image, Files.readAllBytes(top));
    assertEquals(
        List.of("iso.before", "top.after"),
        RenderFixtures.manifest(site.resolve(RENDERS)).entries().stream()
            .map(e -> e.view() + "." + e.image().text())
            .toList());
    // Only `renders/` and the scratch space beside the plans are touched: no scratch file is left,
    // and `renders/` holds the record and the entries' images alone.
    assertTrue(files().keySet().stream().noneMatch(name -> name.endsWith(".tmp")));
    assertEquals(
        List.of("iso.before.png", "renders.json", "top.after.png"), names(site.resolve(RENDERS)));
    assertEquals(List.of(RenderFixtures.ONE_BOX_PLAN), names(site.resolve(".ae/plans")));
  }

  /// A directory a hand left at the name of a file of `renders/`: its path under `renders/`, and
  /// whether a file lies in it, which breaks a rule, or only a directory, which leaves `renders/`
  /// keeping every rule.
  private record Stray(String path, boolean holdsFile) {}

  @Test
  void aDirectoryAtTheNameOfAFileOfARunIsRemovedLikeAStrayFileSoEveryRunEndsRendered()
      throws IOException {
    for (Stray stray :
        List.of(
            new Stray("renders.json/note.txt", true),
            new Stray("top.after.png/note.txt", true),
            new Stray("renders.json/kept", false),
            new Stray("top.after.png/kept", false))) {
      Path scratch = Files.createTempDirectory(site, "stray");
      RenderFixtures.lay(RenderFixtures.ONE_BOX, scratch);
      Path inside = scratch.resolve(RENDERS).resolve(stray.path());
      Files.createDirectories(stray.holdsFile() ? inside.getParent() : inside);
      if (stray.holdsFile()) {
        Files.writeString(inside, "note", StandardCharsets.UTF_8);
      }
      var renderer = new Renderer(scratch);
      var request =
          new RenderRequest(RenderFixtures.ONE_BOX_PLAN, "assets.zip", "top", ImageKind.AFTER);

      // The next run keeps what the first left, so it ends rendered too.
      assertInstanceOf(RenderOutcome.Rendered.class, renderer.render(request), stray.path());
      assertInstanceOf(RenderOutcome.Rendered.class, renderer.render(request), stray.path());

      assertEquals(
          List.of("renders.json", "top.after.png"), names(scratch.resolve(RENDERS)), stray.path());
      assertTrue(Files.isRegularFile(scratch.resolve(RENDERS).resolve("top.after.png")));
      assertEquals(List.of(RenderFixtures.ONE_BOX_PLAN), names(scratch.resolve(".ae/plans")));
    }
  }

  @Test
  void aMoveThatFailsAfterTheFilesAreStagedLeavesNoScratchFileForARenderedOrAFailedView()
      throws IOException {
    // `renders/` is a directory nothing can be written in, so the files staged beside the plans
    // cannot be moved into it, and the run fails with each of them removed.
    for (Path fixtureSite : List.of(RenderFixtures.ONE_BOX, RenderFixtures.UNCHANGED)) {
      Path scratch = Files.createTempDirectory(site, "unwritable");
      RenderFixtures.lay(fixtureSite, scratch);
      String plan = names(scratch.resolve(".ae/plans")).getFirst();
      Path renders = Files.createDirectories(scratch.resolve(".ae/plans/" + plan + "/renders"));

      assumeTrue(Files.getFileAttributeView(renders, PosixFileAttributeView.class) != null);
      var originalPermissions = Files.getPosixFilePermissions(renders);
      try {
        Files.setPosixFilePermissions(renders, PosixFilePermissions.fromString("r-xr-xr-x"));
        assumeFalse(Files.isWritable(renders), "a user that can write anywhere cannot show this");

        assertThrows(
            EngineIoException.class,
            () ->
                new Renderer(scratch)
                    .render(new RenderRequest(plan, "assets.zip", "top", ImageKind.CHANGE)),
            plan);
      } finally {
        Files.setPosixFilePermissions(renders, originalPermissions);
      }

      assertEquals(List.of(plan), names(scratch.resolve(".ae/plans")), plan);
      assertEquals(List.of(), names(renders), plan);
    }
  }

  @Test
  void aMoveThatFailsAfterItsTargetCouldBeRemovedLeavesTheTargetAsItWas() throws IOException {
    // An earlier run rendered top after. The new record is staged in a directory nothing can be
    // written in, so it cannot be renamed out, while its target's directory lets the target be
    // removed. A move that removes the target before renaming loses the record.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    renderOneBox(View.TOP, ImageKind.AFTER);
    Path renders = site.resolve(RENDERS);
    Map<String, String> before = filesUnder(renders);
    Path locked = Files.createDirectory(site.resolve("locked"));
    Path newRecord = Files.write(locked.resolve("record"), new byte[] {4, 5, 6});
    var moves = List.of(new Renderer.Move(newRecord, RendersFile.NAME));

    assumeTrue(Files.getFileAttributeView(locked, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(locked);
    try {
      Files.setPosixFilePermissions(locked, PosixFilePermissions.fromString("r-xr-xr-x"));
      assumeFalse(Files.isWritable(locked), "a user that can write anywhere cannot show this");

      assertThrows(IOException.class, () -> new Renderer(site).moveAll(renders, moves));
    } finally {
      Files.setPosixFilePermissions(locked, originalPermissions);
    }

    assertEquals(before, filesUnder(renders));
  }

  private static List<String> names(Path directory) throws IOException {
    try (Stream<Path> list = Files.list(directory)) {
      return list.map(file -> file.getFileName().toString()).sorted().toList();
    }
  }

  @Test
  void aPlanWithoutCellsFailsItsViewAndRecordsTheFinding() throws IOException {
    RenderFixtures.lay(RenderFixtures.UNCHANGED, site);
    String renders = ".ae/plans/" + RenderFixtures.UNCHANGED_PLAN + "/renders";

    RenderOutcome outcome = render(RenderFixtures.UNCHANGED_PLAN, View.TOP, ImageKind.CHANGE);

    var failed = assertInstanceOf(RenderOutcome.ViewFailed.class, outcome);
    assertEquals("The view top cannot be rendered: no_cells.", failed.finding().message());
    assertEquals(Code.RENDER_VIEW, failed.finding().code());
    // The record is the canonical bytes the fixtures hold for that entry, and there is no image.
    assertEquals(
        "{\"images\":[{\"failed\":{\"cause\":\"no_cells\",\"code\":\"AE7001\","
            + "\"message\":\"The view top cannot be rendered: no_cells.\",\"name\":\"top\"},"
            + "\"image\":\"change\",\"view\":\"top\"}],\"plan_id\":\"p-134c9191082767f0\"}",
        Files.readString(site.resolve(renders).resolve("renders.json"), StandardCharsets.UTF_8));
    assertEquals(List.of("renders.json"), names(site.resolve(renders)));
  }

  @Test
  void rendersADeclaredViewWithoutCellsWhenTheSnapshotIsOfThePlansDimension() throws IOException {
    RenderFixtures.lay(RenderFixtures.RENDERS.resolve("inputs/unchanged-view"), site);
    String plan = names(site.resolve(".ae/plans")).getFirst();
    assertTrue(Files.notExists(site.resolve(".ae/plans/" + plan + "/cells")));

    var rendered =
        assertInstanceOf(RenderOutcome.Rendered.class, render(plan, "ground", ImageKind.AFTER));

    assertEquals(".ae/plans/" + plan + "/renders/ground.after.png", rendered.path());
    assertTrue(Files.isRegularFile(site.resolve(rendered.path())));
  }

  @Test
  void theNoCellsFixtureIsAcceptedAndRewrittenByteForByte() throws IOException {
    RenderFixtures.lay(RenderFixtures.UNCHANGED, site);
    Path renders = site.resolve(".ae/plans/" + RenderFixtures.UNCHANGED_PLAN + "/renders");
    RenderFixtures.copyTree(
        RenderFixtures.RENDERS.resolve("directories/no-cells/renders"), renders);
    byte[] before = Files.readAllBytes(renders.resolve("renders.json"));

    // Both entries of the fixture are replaced by what the run records for them.
    render(RenderFixtures.UNCHANGED_PLAN, View.ISO, ImageKind.BEFORE);
    render(RenderFixtures.UNCHANGED_PLAN, View.TOP, ImageKind.CHANGE);

    assertArrayEquals(before, Files.readAllBytes(renders.resolve("renders.json")));
  }

  /// The case, the site it belongs to and the requirement it breaks, from the fixtures' README.
  private record Case(String name, String site, String breaks) {}

  private static List<Case> directoryCases() throws IOException {
    var cases = new ArrayList<Case>();
    for (String line :
        Files.readAllLines(RenderFixtures.RENDERS.resolve("README.md"), StandardCharsets.UTF_8)) {
      Matcher row = ROW.matcher(line);
      if (row.matches()) {
        cases.add(new Case(row.group(1), row.group(3), row.group(2).replace("`", "")));
      }
    }

    return cases;
  }

  /// The id the fixtures' index gives the rule of a `renders/` whose breach a reason describes, in
  /// the order the reader checks them.
  private static final List<Map.Entry<Pattern, String>> RULES =
      List.of(
          Map.entry(Pattern.compile("renders\\.json is missing|the files are .*"), "R-RNDR-11"),
          Map.entry(Pattern.compile("renders\\.json .*"), "R-RNDR-13"),
          Map.entry(Pattern.compile("plan_id is not .*"), "R-RNDR-14"),
          Map.entry(
              Pattern.compile("the entries are not in strictly ascending order"), "R-RNDR-15"),
          Map.entry(Pattern.compile(".* names another asset archive"), "R-RNDR-16"),
          Map.entry(Pattern.compile(".* has another frame than its view's"), "R-RNDR-17"),
          Map.entry(Pattern.compile(".* is of no view of the plan"), "R-RNDR-72"),
          Map.entry(
              Pattern.compile(
                  ".* failed though its view has a frame"
                      + "|.* was rendered though the plan has no cells"),
              "R-RNDR-36"),
          Map.entry(Pattern.compile(".* fails with another finding"), "R-RNDR-37"),
          Map.entry(Pattern.compile(".* is not the image its entry names"), "R-RNDR-75"),
          Map.entry(Pattern.compile(".*: IHDR is not .*"), "R-RNDR-31"),
          Map.entry(Pattern.compile(".*: an IDAT chunk holds .*"), "R-RNDR-32"),
          Map.entry(Pattern.compile(".*: (the zlib .*|bytes follow the zlib stream)"), "R-RNDR-33"),
          Map.entry(
              Pattern.compile(
                  ".*: (the stream does not decompress .*|row .* has a filter type .*)"),
              "R-RNDR-34"),
          Map.entry(
              Pattern.compile(
                  ".*: (the file .*|the CRC of a .* chunk is wrong|the chunks are not .*)"),
              "R-RNDR-30"),
          Map.entry(Pattern.compile(".* has another unknown"), "R-RNDR-24"),
          Map.entry(Pattern.compile(".* has another unknown_margin"), "R-RNDR-40"),
          Map.entry(Pattern.compile(".* has another fallbacks"), "R-RNDR-27"),
          Map.entry(Pattern.compile(".* has another plan_fallbacks"), "R-RNDR-41"));

  private static String ruleOf(String reason) {
    return RULES.stream()
        .filter(rule -> rule.getKey().matcher(reason).matches())
        .map(Map.Entry::getValue)
        .findFirst()
        // A record that is not canonical JSON gives the reason of the canonical reader.
        .orElse("R-RNDR-12");
  }

  /// The first rule the plan's `renders/` breaks in a site, if it breaks one.
  private static Optional<String> brokenRule(Path scratch, String plan) throws IOException {
    String renders = ".ae/plans/" + plan + "/renders";
    var inputs = RenderFixtures.inputs(scratch, plan);

    return switch (Renderer.checked(scratch.resolve(renders), renders, inputs)) {
      case Reading.Refused<RendersFile.Manifest> refused ->
          Optional.of(ruleOf(refused.refusal().reason()));
      case Reading.Accepted<RendersFile.Manifest> _ -> Optional.empty();
    };
  }

  @Test
  void rendersOverEveryDirectoryTheFixturesBreakARuleOfAndKeepsOnlyItsOwnEntry()
      throws IOException {
    int run = 0;
    for (Case directory : directoryCases()) {
      if (directory.breaks().equals("none")) {
        continue;
      }

      Path fixtureSite =
          Path.of(System.getProperty("assembly.fixtureRoot")).resolve(directory.site());
      Path scratch = Files.createTempDirectory(site, directory.name());
      RenderFixtures.lay(fixtureSite, scratch);
      // Each fixture site holds one plan.
      String plan = names(scratch.resolve(".ae/plans")).getFirst();
      String renders = ".ae/plans/" + plan + "/renders";
      RenderFixtures.copyTree(
          RenderFixtures.RENDERS
              .resolve("directories")
              .resolve(directory.name())
              .resolve("renders"),
          scratch.resolve(renders));

      if (directory.name().equals("unknown-member")) {
        // The schema refusal returns before the directory reader consults any plan inputs.
        var broken =
            assertInstanceOf(
                Reading.Refused.class,
                Renderer.checked(
                    scratch.resolve(renders), renders, new RenderInputs(null, null, null, null)));
        assertEquals(
            "renders.json /images/0/seconds is not a member of its object",
            broken.refusal().reason(),
            directory.name());
      }
      assertEquals(Optional.of(directory.breaks()), brokenRule(scratch, plan), directory.name());

      RenderOutcome outcome =
          new Renderer(scratch)
              .render(new RenderRequest(plan, "assets.zip", "top", ImageKind.CHANGE));

      // A plan without cells fails the view and records it, and any other draws it.
      boolean drawn = outcome instanceof RenderOutcome.Rendered;
      assertTrue(drawn || outcome instanceof RenderOutcome.ViewFailed, directory.name());
      assertEquals(
          drawn ? List.of("renders.json", "top.change.png") : List.of("renders.json"),
          names(scratch.resolve(renders)),
          directory.name());
      assertEquals(
          List.of("top.change"),
          RenderFixtures.manifest(scratch.resolve(renders)).entries().stream()
              .map(e -> e.view() + "." + e.image().text())
              .toList(),
          directory.name());
      assertEquals(Optional.empty(), brokenRule(scratch, plan), directory.name());
      run++;
    }
    // 30 cases break a rule: every one of them is run, however it was drawn.
    assertEquals(30, run);
  }

  @Test
  void frameFailurePrecedesInvalidPng() throws IOException {
    Path renders = layDirectory("wrong-frame", RenderFixtures.ONE_BOX, RenderFixtures.ONE_BOX_PLAN);
    Files.write(renders.resolve("top.change.png"), new byte[] {0});

    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-17");
  }

  @Test
  void structureFailurePrecedesInvalidPng() throws IOException {
    Path renders = layDirectory("one-box", RenderFixtures.ONE_BOX, RenderFixtures.ONE_BOX_PLAN);
    Path record = renders.resolve("renders.json");
    String text = Files.readString(record, StandardCharsets.UTF_8);
    Files.writeString(
        record,
        text.replace(RenderFixtures.ONE_BOX_PLAN, RenderFixtures.UNCHANGED_PLAN),
        StandardCharsets.UTF_8);
    Files.write(renders.resolve("top.change.png"), new byte[] {0});

    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-14");
  }

  @Test
  void imageFailurePrecedesCountFailure() throws IOException {
    Path renders = layDirectory("one-box", RenderFixtures.ONE_BOX, RenderFixtures.ONE_BOX_PLAN);
    Path record = renders.resolve("renders.json");
    String text = Files.readString(record, StandardCharsets.UTF_8);
    Files.writeString(
        record, text.replace("\"unknown\":0", "\"unknown\":1"), StandardCharsets.UTF_8);
    Files.write(renders.resolve("top.change.png"), new byte[] {0});

    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-30");
  }

  @Test
  void imageFingerprintFailurePrecedesCountFailure() throws IOException {
    Path renders = layDirectory("one-box", RenderFixtures.ONE_BOX, RenderFixtures.ONE_BOX_PLAN);
    Path record = renders.resolve("renders.json");
    String text = Files.readString(record, StandardCharsets.UTF_8);
    Files.writeString(
        record,
        text.replace("\"sha256:96140a2855a0", "\"sha256:06140a2855a0")
            .replace("\"unknown\":0", "\"unknown\":1"),
        StandardCharsets.UTF_8);

    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-75");
  }

  @Test
  void viewFailureInLaterEntryPrecedesCellsFailureInEarlierEntry() throws IOException {
    Path renders =
        layDirectory("failed-with-cells", RenderFixtures.ONE_BOX, RenderFixtures.ONE_BOX_PLAN);
    Path record = renders.resolve("renders.json");
    String first = Files.readString(record, StandardCharsets.UTF_8);
    Path other = RenderFixtures.RENDERS.resolve("directories/undeclared-view/renders/renders.json");
    String second = Files.readString(other, StandardCharsets.UTF_8).replace("hall", "zall");
    String entry = second.substring(second.indexOf('[') + 1, second.indexOf("],\"plan_id\""));
    Files.writeString(
        record,
        first.replace("],\"plan_id\"", "," + entry + "],\"plan_id\""),
        StandardCharsets.UTF_8);
    Files.write(renders.resolve("zall.change.png"), new byte[] {0});

    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-72");
  }

  @Test
  void planAndOrderFailuresPrecedeFileSetFailure() throws IOException {
    for (String fixture : List.of("wrong-plan-id", "out-of-order")) {
      Path scratch = Files.createTempDirectory(site, fixture);
      RenderFixtures.lay(RenderFixtures.UNCHANGED, scratch);
      Path renders = scratch.resolve(".ae/plans/" + RenderFixtures.UNCHANGED_PLAN + "/renders");
      RenderFixtures.copyTree(
          RenderFixtures.RENDERS.resolve("directories").resolve(fixture).resolve("renders"),
          renders);
      Files.write(renders.resolve("extra"), new byte[] {0});

      String expected = fixture.equals("wrong-plan-id") ? "R-RNDR-14" : "R-RNDR-15";
      assertEquals(Optional.of(expected), brokenRule(scratch, RenderFixtures.UNCHANGED_PLAN));
    }
  }

  private Path layDirectory(String fixture, Path fixtureSite, String plan) throws IOException {
    RenderFixtures.lay(fixtureSite, site);
    Path renders = site.resolve(".ae/plans/" + plan + "/renders");
    RenderFixtures.copyTree(
        RenderFixtures.RENDERS.resolve("directories").resolve(fixture).resolve("renders"), renders);

    return renders;
  }

  private void assertDirectoryRule(String plan, String expected) throws IOException {
    assertEquals(Optional.of(expected), brokenRule(site, plan));
  }

  // The fingerprint of every file under a directory by path.
  private static Map<String, String> filesUnder(Path root) throws IOException {
    var files = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            root.relativize(file).toString().replace('\\', '/'),
            Fingerprint.of(Files.readAllBytes(file)).text());
      }
    }

    return files;
  }

  @Test
  void aDirectoryWithNoFileIsNotBroken() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Files.createDirectories(site.resolve(RENDERS));

    assertInstanceOf(RenderOutcome.Rendered.class, renderOneBox(View.TOP, ImageKind.AFTER));
  }

  @Test
  void refusesAPlanThatHasNoDirectoryAsUnknown() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Map<String, String> before = files();

    RenderOutcome outcome = render("p-0000000000000000", View.TOP, ImageKind.AFTER);

    var refused = assertInstanceOf(RenderOutcome.Refused.class, outcome);
    assertEquals(
        List.of(
            new Finding.Named(
                Code.PLAN_UNREADABLE,
                Cause.UNKNOWN,
                new Place.WholeFile(".ae/plans/p-0000000000000000"),
                "p-0000000000000000")),
        refused.findings());
    assertEquals(before, files());
  }

  @Test
  void refusesAPlanTheReaderRefusesAtTheStageItFails() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Files.writeString(
        site.resolve(".ae/plans/" + RenderFixtures.ONE_BOX_PLAN + "/registry.json"),
        "{}",
        StandardCharsets.UTF_8);

    RenderOutcome outcome = renderOneBox(View.TOP, ImageKind.AFTER);

    var refused = assertInstanceOf(RenderOutcome.Refused.class, outcome);
    assertEquals(Cause.FINGERPRINT_MISMATCH, refused.findings().getFirst().cause());
    assertEquals(Code.PLAN_UNREADABLE, refused.findings().getFirst().code());
  }

  // The path of the stored snapshot the one-box plan was compiled against.
  private Path snapshotFile() throws IOException {
    return StoredNames.first(site.resolve(StoredKind.SNAPSHOT.directory()));
  }

  @Test
  void refusesAPlanWhoseStoredSnapshotIsMissingOrNotWhatItsNameSays() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Path snapshot = snapshotFile();
    String digest = snapshot.getFileName().toString().replace(".json", "");
    Map<String, String> before = files();
    byte[] bytes = Files.readAllBytes(snapshot);

    Files.writeString(snapshot, "{}", StandardCharsets.UTF_8);
    var misnamed =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    Files.delete(snapshot);
    var missing =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    assertEquals(
        List.of(
            new Finding.Named(
                Code.STORED_FILE,
                Cause.MISNAMED,
                new Place.WholeFile(StoredKind.SNAPSHOT.directory() + "/" + digest + ".json"),
                digest)),
        misnamed.findings());

    assertEquals(
        List.of(new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, digest)),
        missing.findings());

    Files.write(snapshot, bytes);
    assertEquals(before, files());
  }

  @ParameterizedTest
  @ValueSource(strings = {"assets.zip", "missing.zip"})
  void refusesADeclaredViewOfAnotherDimensionBeforeOpeningAssets(String assets) throws IOException {
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    RenderFixtures.copyTree(fixtures.resolve("plan/blocking-other-dimension/site"), site);
    Files.copy(fixtures.resolve("plan-directory/views/views.ae"), site.resolve("views.ae"));
    var snapshot = StoredNames.selector(site.resolve(StoredKind.SNAPSHOT.directory()));
    var registry = StoredNames.selector(site.resolve(StoredKind.REGISTRY.directory()));
    var planned = new Planner(site, Fingerprint.of(new byte[0]).text()).plan(snapshot, registry);
    var published =
        assertInstanceOf(Planned.class, assertInstanceOf(Outcome.Done.class, planned).value());
    var finding =
        new Finding.Named(
            Code.STORED_FILE,
            Cause.OTHER_DIMENSION,
            new Place.WholeFile(StoredKind.SNAPSHOT.path(snapshot.digits())),
            snapshot.digits());
    assertEquals(List.of(finding), published.findings());
    assertTrue(Files.notExists(site.resolve(published.path()).resolve("cells")));
    Map<String, String> before = files();

    var refused =
        assertInstanceOf(
            RenderOutcome.Refused.class,
            new Renderer(site)
                .render(new RenderRequest(published.planId(), assets, "hall", ImageKind.AFTER)));

    assertEquals(List.of(finding), refused.findings());
    assertEquals(before, files());
  }

  @Test
  void refusesAnArchiveThatIsMissingNotAZipFileOrNamesAnEntryTwice() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Path archive = site.resolve("assets.zip");

    Files.delete(archive);
    var missing =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    Files.writeString(archive, "not a zip file", StandardCharsets.UTF_8);
    var notZip =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    Files.write(archive, twoEntriesNamedAlike());
    var twice =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    assertEquals(
        List.of(
            List.of(new Finding.Named(Code.RENDER_ASSETS, Cause.MISSING, Place.NONE, "assets.zip")),
            List.of(
                new Finding.Named(Code.RENDER_ASSETS, Cause.NOT_A_ZIP, Place.NONE, "assets.zip")),
            List.of(
                new Finding.Named(
                    Code.RENDER_ASSETS, Cause.DUPLICATE_ENTRY, Place.NONE, "assets.zip"))),
        List.of(missing.findings(), notZip.findings(), twice.findings()));
    assertTrue(Files.notExists(site.resolve(RENDERS)));
  }

  @Test
  void refusesAnArchivePathThatIsNotAFileAsNotAZipFileInsteadOfFailingToRead() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Path archive = site.resolve("assets.zip");
    Files.delete(archive);
    // An unpacked archive is the likely mistake: a directory that a zip reader cannot open.
    Files.createDirectory(archive);
    Files.writeString(archive.resolve("pack.mcmeta"), "{}", StandardCharsets.UTF_8);

    var refused =
        assertInstanceOf(RenderOutcome.Refused.class, renderOneBox(View.TOP, ImageKind.AFTER));

    assertEquals(
        List.of(new Finding.Named(Code.RENDER_ASSETS, Cause.NOT_A_ZIP, Place.NONE, "assets.zip")),
        refused.findings());
    assertTrue(Files.notExists(site.resolve(RENDERS)));
  }

  // A zip file with two entries of one name: the zip writer refuses to write that, so the file is
  // written with two names and one is renamed in the local header and the central directory, which
  // keeps every offset.
  private static byte[] twoEntriesNamedAlike() throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (String name : List.of("a.txt", "b.txt")) {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(name.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }

    return new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1)
        .replace("b.txt", "a.txt")
        .getBytes(StandardCharsets.ISO_8859_1);
  }

  @Test
  void theArchiveIsTakenToBeTheOneEveryEntryWasRenderedWithAndAnotherArchiveReplacesThem()
      throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    renderOneBox(View.TOP, ImageKind.AFTER);
    Files.write(site.resolve("assets.zip"), RenderFixtures.emptyZip());
    assertDirectoryRule(RenderFixtures.ONE_BOX_PLAN, "R-RNDR-16");

    assertInstanceOf(RenderOutcome.Rendered.class, renderOneBox(View.ISO, ImageKind.AFTER));

    assertEquals(List.of("iso.after.png", "renders.json"), names(site.resolve(RENDERS)));
    assertEquals(
        List.of("iso.after"),
        RenderFixtures.manifest(site.resolve(RENDERS)).entries().stream()
            .map(e -> e.view() + "." + e.image().text())
            .toList());
  }

  /// A member of the record the one-box run writes for top after, what a hand edit makes of it, and
  /// the rule the edit breaks.
  private record Edit(String member, String edited, String requirement) {}

  @Test
  void replacesAnAfterRecordWhoseFallbackCountsAreNotWhatItDrawsAtTheRuleOfEach()
      throws IOException {
    // The fixtures' cases for these counts edit a before image, so a count edited by hand in an
    // after record this build wrote pins the rules for the images that replace the chest.
    for (Edit edit :
        List.of(
            new Edit("\"fallbacks\":0", "\"fallbacks\":1", "R-RNDR-27"),
            new Edit("\"plan_fallbacks\":0", "\"plan_fallbacks\":1", "R-RNDR-41"))) {
      Path scratch = Files.createTempDirectory(site, "edit");
      RenderFixtures.lay(RenderFixtures.ONE_BOX, scratch);
      var renderer = new Renderer(scratch);
      renderer.render(
          new RenderRequest(RenderFixtures.ONE_BOX_PLAN, "assets.zip", "top", ImageKind.AFTER));

      Path file = scratch.resolve(RENDERS).resolve("renders.json");
      String text = Files.readString(file, StandardCharsets.UTF_8);
      assertTrue(text.contains(edit.member()), edit.member());
      Files.writeString(file, text.replace(edit.member(), edit.edited()), StandardCharsets.UTF_8);
      assertEquals(
          Optional.of(edit.requirement()),
          brokenRule(scratch, RenderFixtures.ONE_BOX_PLAN),
          edit.requirement());

      RenderRequest iso =
          new RenderRequest(RenderFixtures.ONE_BOX_PLAN, "assets.zip", "iso", ImageKind.AFTER);
      assertInstanceOf(RenderOutcome.Rendered.class, renderer.render(iso), edit.requirement());

      assertEquals(
          List.of("iso.after.png", "renders.json"),
          names(scratch.resolve(RENDERS)),
          edit.requirement());
    }
  }
}
