package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how `ae render` ends when it is not the plain refusal, the plain success or the plain
/// failed view that the render fixtures show: an I/O failure, and that a render of the same plan
/// and image twice leaves the same files.
class RenderCommandTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String PLAN = ".ae-world/plans/" + PlanHashTest.PLAN_ID;

  @TempDir Path site;
  private Set<PosixFilePermission> originalRendersPermissions;

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  private Result run(String... arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(arguments),
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private void layOneBox() throws IOException {
    Path assets = FIXTURES.resolve("renders").resolve("inputs").resolve("assets.zip");
    PlanHashTest.oneBoxWorld(site);
    var planned = run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2");
    assertEquals(0, planned.status(), planned.err());
    Files.copy(assets, site.resolve("assets.zip"));
  }

  private Result render(String... options) {
    var arguments = new ArrayList<>(List.of("render", PlanHashTest.PLAN_ID));
    arguments.addAll(List.of(options));
    return run(arguments.toArray(String[]::new));
  }

  // An empty renders directory that nothing can be written in.
  private Path lockRenders() throws IOException {
    Path renders = site.resolve(PLAN + "/renders");
    Files.createDirectories(renders);
    assumeTrue(Files.getFileAttributeView(renders, PosixFileAttributeView.class) != null);
    originalRendersPermissions = Files.getPosixFilePermissions(renders);
    Files.setPosixFilePermissions(renders, PosixFilePermissions.fromString("r-xr-xr-x"));
    return renders;
  }

  private void unlock(Path renders) throws IOException {
    Files.setPosixFilePermissions(renders, originalRendersPermissions);
  }

  private static List<String> names(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }

  @Test
  void aRendersDirectoryThatCannotBeWrittenIsAnIoFailureExitFourAtThatPath() throws IOException {
    layOneBox();
    Path renders = lockRenders();

    try {
      // A user that can write there anyway, such as root, cannot show the failure.
      assumeFalse(Files.isWritable(renders));
      Result text = render("--assets", "assets.zip", "--view", "top", "--image", "after");

      assertEquals(4, text.status());
      assertEquals("", text.out());
      assertEquals(
          "io failure " + PLAN + "/renders: writing the renders failed: AccessDeniedException\n",
          text.err());
      // The failed run left no file in renders/ and no scratch file beside the plans.
      assertEquals(List.of(), names(renders));
      assertEquals(List.of(PlanHashTest.PLAN_ID), names(site.resolve(".ae-world/plans")));
    } finally {
      unlock(renders);
    }
  }

  @Test
  void theIoFailureIsTheFailedEventOfTheJsonStream() throws IOException {
    layOneBox();
    Path renders = lockRenders();

    try {
      // A user that can write there anyway, such as root, cannot show the failure.
      assumeFalse(Files.isWritable(renders));
      Result json =
          run(
              "--json",
              "render",
              PlanHashTest.PLAN_ID,
              "--assets",
              "assets.zip",
              "--view",
              "iso",
              "--image",
              "change");

      assertEquals(4, json.status());
      assertEquals(
          """
          {"command":"render","event":"started","image":"change","plan_id":"p-b034edb70c1a734f","view":"iso"}
          {"event":"failed","fault":{"kind":"io","message":"writing the renders failed: AccessDeniedException","path":".ae-world/plans/p-b034edb70c1a734f/renders"}}
          """,
          json.out());
    } finally {
      unlock(renders);
    }
  }

  @Test
  void redirectedRendersAndReviewsCannotReplaceOriginalEvidence() throws IOException {
    layOneBox();
    var layout = org.assemblyengine.engine.WorldLayout.open(site);
    var original = Files.createDirectories(site.resolve(".ae/records"));
    var sentinel = Files.writeString(original.resolve("renders.json"), "keep");
    var renders = site.resolve(PLAN + "/renders");
    Files.createSymbolicLink(renders, original);
    Result blocked = render("--assets", "assets.zip", "--view", "iso", "--image", "before");
    assertEquals(4, blocked.status(), blocked.err());
    assertEquals("keep", Files.readString(sentinel));
    assertEquals(List.of("renders.json"), names(original));
    Files.delete(renders);
    assertEquals(
        0, render("--assets", "assets.zip", "--view", "iso", "--image", "before").status());
    Files.createSymbolicLink(layout.store().resolve("reviews"), original);
    var notes = new org.assemblyengine.engine.apply.InspectionNote(layout);
    assertThrows(
        org.assemblyengine.engine.core.EngineIoException.class,
        () ->
            notes.note(PlanHashTest.PLAN_ID, "reader", List.of(PLAN + "/renders/iso.before.png")));
    assertEquals("keep", Files.readString(sentinel));
    assertEquals(List.of("renders.json"), names(original));
  }

  @Test
  void aSecondRunOfTheSameImageLeavesTheSameFilesAndPrintsTheSameLine() throws IOException {
    layOneBox();
    Result first = render("--assets", "assets.zip", "--view", "iso", "--image", "before");
    byte[] image = Files.readAllBytes(site.resolve(PLAN + "/renders/iso.before.png"));
    byte[] record = Files.readAllBytes(site.resolve(PLAN + "/renders/renders.json"));

    Result second = render("--image", "before", "--view", "iso", "--assets", "assets.zip");

    assertEquals(0, first.status());
    assertEquals("rendered: " + PLAN + "/renders/iso.before.png\n", first.out());
    assertEquals(first, second);
    assertArrayEquals(image, Files.readAllBytes(site.resolve(PLAN + "/renders/iso.before.png")));
    assertArrayEquals(record, Files.readAllBytes(site.resolve(PLAN + "/renders/renders.json")));
  }

  @Test
  void aMovedCameraWritesTheCameraSlotAndTakesNegativeValues() throws IOException {
    layOneBox();

    Result moved =
        render(
            "--assets",
            "assets.zip",
            "--view",
            "iso",
            "--image",
            "after",
            "--tilt",
            "-45",
            "--shift",
            "-1,-2,-3",
            "--orbit",
            "359",
            "--distance",
            "400");

    assertEquals(0, moved.status(), moved.err());
    assertEquals("rendered: " + PLAN + "/renders/iso.after.camera.png\n", moved.out());
    assertEquals(
        List.of("iso.after.camera.png", "renders.json"), names(site.resolve(PLAN + "/renders")));
    String record =
        Files.readString(site.resolve(PLAN + "/renders/renders.json"), StandardCharsets.UTF_8);
    assertEquals(
        true,
        record.contains(
            "\"camera\":{\"distance\":400,\"orbit\":359,\"shift\":[-1,-2,-3],\"tilt\":-45}"),
        record);
  }

  @Test
  void theEdgesOfEachRangeAreAcceptedAndOnePastThemIsAUsageError() throws IOException {
    layOneBox();
    String[][] accepted = {
      {"--orbit", "0"},
      {"--orbit", "359"},
      {"--tilt", "-90"},
      {"--tilt", "90"},
      {"--distance", "1"},
      {"--distance", "400"},
      {"--shift", "-30000000,0,30000000"},
    };
    String[][] refused = {
      {"--orbit", "-1"},
      {"--orbit", "360"},
      {"--tilt", "-91"},
      {"--tilt", "91"},
      {"--distance", "0"},
      {"--distance", "401"},
      {"--distance", "99999999999999999999"},
      {"--shift", "30000001,0,0"},
      {"--shift", "1,2"},
      {"--shift", "1,2,3,4"},
      {"--orbit", "1.5"},
      {"--orbit", "+5"},
    };
    var base = List.of("--assets", "assets.zip", "--view", "top", "--image", "change");

    for (String[] option : accepted) {
      assertEquals(0, render(withOption(base, option)).status(), String.join(" ", option));
    }
    for (String[] option : refused) {
      var json = new ArrayList<>(List.of("--json", "render", PlanHashTest.PLAN_ID));
      json.addAll(List.of(withOption(base, option)));
      Result result = run(json.toArray(String[]::new));
      assertEquals(2, result.status(), String.join(" ", option));
      assertEquals(
          "AE1003 invalid_value: The command line is not accepted: invalid_value.\n",
          result.err(),
          String.join(" ", option));
    }
  }

  private static String[] withOption(List<String> base, String[] option) {
    var arguments = new ArrayList<>(base);
    arguments.addAll(List.of(option));
    return arguments.toArray(String[]::new);
  }

  @Test
  void aCameraThatSpellsTheDefaultLeavesTheDefaultSlotAndItsBytes() throws IOException {
    layOneBox();
    Result plain = render("--assets", "assets.zip", "--view", "iso", "--image", "after");
    byte[] image = Files.readAllBytes(site.resolve(PLAN + "/renders/iso.after.png"));
    byte[] record = Files.readAllBytes(site.resolve(PLAN + "/renders/renders.json"));

    Result spelled =
        render(
            "--assets",
            "assets.zip",
            "--view",
            "iso",
            "--image",
            "after",
            "--orbit",
            "0",
            "--tilt",
            "0",
            "--distance",
            "100",
            "--shift",
            "0,0,0");

    assertEquals(plain, spelled);
    assertArrayEquals(image, Files.readAllBytes(site.resolve(PLAN + "/renders/iso.after.png")));
    assertArrayEquals(record, Files.readAllBytes(site.resolve(PLAN + "/renders/renders.json")));
  }
}
