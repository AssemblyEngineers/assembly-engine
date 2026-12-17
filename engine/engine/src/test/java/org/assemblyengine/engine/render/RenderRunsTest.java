package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.raster.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how runs of one plan share its `renders/`, which keeps no lock and no journal: a run
/// stopped after any file operation leaves a `renders/` the next run keeps or renders over, and the
/// image is moved in before the record.
class RenderRunsTest {
  private static final String PLAN = RenderFixtures.ONE_BOX_PLAN;
  private static final String RENDERS = ".ae/plans/" + PLAN + "/renders";
  private static final String RENDERED = "rendered";
  // The status of a process that a SIGKILL ended.
  private static final int KILLED = 137;
  // The listing of `renders/` is the first file operation the renderer's step follows.
  private static final int LISTED = 1;

  @TempDir Path site;

  private RenderOutcome render(View view, ImageKind image) throws IOException {
    return render(site, view, image);
  }

  private Path renders() {
    return site.resolve(RENDERS);
  }

  /// The program of a render run of another `ae` process that may be killed: it renders the view
  /// and image given on the site given and prints `rendered`, unless it halts first, as a kill
  /// stops it, after the number of file operations its last argument gives.
  static final class Run {
    private Run() {}

    /// Takes the site, the view and the image as the command line writes them, and the number of
    /// file operations of its listing, its moves and its clearing after which to halt.
    public static void main(String[] arguments) throws IOException {
      Path at = Path.of(arguments[0]);
      ImageKind image = ImageKind.parse(arguments[2]).orElseThrow();
      var halt = new Halt(Integer.parseInt(arguments[3]));

      new Renderer(at, halt).render(new RenderRequest(PLAN, "assets.zip", arguments[1], image));

      System.out.println(RENDERED);
    }
  }

  /// Halts the process after a number of file operations, as a kill would.
  private static final class Halt implements Runnable {
    private final int point;
    private int steps;

    Halt(int point) {
      this.point = point;
    }

    @Override
    public void run() {
      steps++;
      if (steps == point) {
        Runtime.getRuntime().halt(KILLED);
      }
    }
  }

  /// How a run of another process ended: its exit status and what it printed.
  private record Child(int exit, String output) {}

  /// A run of [Run] in another JVM.
  private static Child child(Path at, View view, ImageKind image, int point)
      throws IOException, InterruptedException {
    Process process =
        new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp",
                System.getProperty("java.class.path"),
                Run.class.getName(),
                at.toString(),
                view.text(),
                image.text(),
                Integer.toString(point))
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();

    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    return new Child(process.waitFor(), output);
  }

  @Test
  void aRunMovesItsImageInBeforeItsRecord() throws IOException, InterruptedException {
    // Killed after its first move, a run of top after has moved the image and not the record, so
    // the earlier record is untouched and the image is whole.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render(View.ISO, ImageKind.BEFORE);
    byte[] record = Files.readAllBytes(renders().resolve(RendersFile.NAME));

    Child child = child(site, View.TOP, ImageKind.AFTER, LISTED + 1);

    assertEquals(new Child(KILLED, ""), child);
    assertArrayEquals(record, Files.readAllBytes(renders().resolve(RendersFile.NAME)));
    assertInstanceOf(
        Reading.Accepted.class,
        PngFile.read(Files.readAllBytes(renders().resolve("top.after.png"))));
  }

  @Test
  void aRunKilledAfterAnyFileOperationOfItsMovesIsKeptOrRenderedOverByTheNextRun()
      throws IOException, InterruptedException {
    // An image the killed run moved in that its record does not list breaks a rule, so the next run
    // renders over everything; an image that replaced one of the same name leaves the record
    // true, so the next run keeps every entry. A first run of top after has no record, and a run
    // of iso change after top after adds an image its record does not list.
    killEachStep("first-top-after", List.of(), View.TOP, ImageKind.AFTER, true);

    killEachStep("iso-change", List.of(View.TOP), View.ISO, ImageKind.CHANGE, true);

    killEachStep("top-after-again", List.of(View.TOP), View.TOP, ImageKind.AFTER, false);
  }

  /// Kills a run of the view and image after each file operation of its moves in turn, on a site
  /// where the views `before` gives were rendered as `after` images, and checks that the next run
  /// renders `iso before` and leaves `renders/` as the killed run's state needs. The first
  /// operation after the listing moves the image, so a run killed after it leaves an image its
  /// record does not list when `orphaned` is set, and the next run renders over `renders/`: it
  /// holds the `iso before` entry alone. A run killed after its second move had moved both files,
  /// and the next run keeps whole what it wrote.
  private void killEachStep(
      String name, List<View> before, View view, ImageKind image, boolean orphaned)
      throws IOException, InterruptedException {
    Path alone = laid(name + "-alone", List.of());
    render(alone, View.ISO, ImageKind.BEFORE);

    Path all = laid(name + "-all", before);
    render(all, view, image);
    render(all, View.ISO, ImageKind.BEFORE);

    int imageMoved = LISTED + 1;
    for (int step = imageMoved; ; step++) {
      assertTrue(step < 20, name + " never finished");
      Path killed = laid(name + "-" + step, before);
      Child child = child(killed, view, image, step);
      // A run killed before it moved its record leaves the record's scratch file.
      assertEquals(
          step == imageMoved ? 1 : 0, scratchFiles(killed), name + " killed after step " + step);

      RenderOutcome next = render(killed, View.ISO, ImageKind.BEFORE);

      String at = name + " killed after step " + step + ": " + child;
      assertInstanceOf(RenderOutcome.Rendered.class, next, at);
      Path expected = step == imageMoved && orphaned ? alone : all;
      assertEquals(filesUnder(expected.resolve(RENDERS)), filesUnder(killed.resolve(RENDERS)), at);

      if (child.exit() != KILLED) {
        assertEquals(new Child(0, RENDERED + "\n"), child, at);
        return;
      }
    }
  }

  @Test
  void aRunKilledWhileClearingARenderedOverDirectoryLeavesItBrokenUntilTheNextRunFinishes()
      throws IOException, InterruptedException {
    // `renders/` holds a note and a directory with a file in it, so it breaks a rule and a run of
    // top after renders over it: it moves its image and record in, then removes the note, the file
    // and the directory. Killed after any of those operations, `renders/` holds a valid record and
    // image beside what is left, which still breaks a rule until the last removal.
    int imageMoved = LISTED + 1;
    for (int step = imageMoved; ; step++) {
      assertTrue(step < 20, "the clearing never finished");
      Path killed = Files.createDirectory(site.resolve("clear-" + step));
      RenderFixtures.lay(RenderFixtures.ONE_BOX, killed);
      Files.createDirectories(killed.resolve(RENDERS).resolve("sub"));
      Files.writeString(
          killed.resolve(RENDERS).resolve("note.txt"), "note", StandardCharsets.UTF_8);
      Files.writeString(
          killed.resolve(RENDERS).resolve("sub/inner.txt"), "inner", StandardCharsets.UTF_8);

      Child child = child(killed, View.TOP, ImageKind.AFTER, step);
      // From the removal of the last file on, its record is true and the next run keeps the entry
      // the killed run wrote.
      boolean cleared =
          filesUnder(killed.resolve(RENDERS))
              .keySet()
              .equals(Set.of("renders.json", "top.after.png"));
      assertEquals(step == imageMoved ? 1 : 0, scratchFiles(killed), "killed after step " + step);

      RenderOutcome next = render(killed, View.ISO, ImageKind.BEFORE);

      String at = "killed after step " + step + ": " + child;
      assertInstanceOf(RenderOutcome.Rendered.class, next, at);
      assertEquals(
          cleared
              ? List.of("iso.before.png", "renders.json", "top.after.png")
              : List.of("iso.before.png", "renders.json"),
          List.copyOf(filesUnder(killed.resolve(RENDERS)).keySet()),
          at);

      if (child.exit() != KILLED) {
        assertTrue(cleared, at);
        return;
      }
    }
  }

  @Test
  void aRecordThatLostAnEntryToARunAtOnceLeavesAnImageTheNextRunRendersOver() throws IOException {
    // Two runs at once each read the record before the other moved its own in. The run of iso
    // before moved its image and record in; the run of top after, which read the record first,
    // then moved its own in over it, so the record lists top after alone beside both images.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render(View.TOP, ImageKind.AFTER);
    byte[] listsTopAfterAlone = Files.readAllBytes(renders().resolve(RendersFile.NAME));
    render(View.ISO, ImageKind.BEFORE);
    Files.write(renders().resolve(RendersFile.NAME), listsTopAfterAlone);

    assertInstanceOf(RenderOutcome.Rendered.class, render(View.TOP, ImageKind.CHANGE));

    assertEquals(List.of("renders.json", "top.change.png"), names(renders()));
    assertEquals(
        List.of("top.change"),
        RenderFixtures.manifest(renders()).entries().stream()
            .map(e -> e.view() + "." + e.image().text())
            .toList());
    assertEquals(0, scratchFiles(site));
  }

  @Test
  void aRunRemovesOnlyWhatItListedSoTheImageOfARunAtOnceStays() throws IOException {
    // The run of top after finds a note in `renders/` and renders over it. The image of the run of
    // iso before arrives once the run of top after has moved its own files in, and its record would
    // list it, so removing it would leave a record that names a missing image.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Files.createDirectories(renders());
    Files.writeString(renders().resolve("note.txt"), "note", StandardCharsets.UTF_8);
    var steps = new AtomicInteger();
    Runnable otherRun =
        () -> {
          if (steps.incrementAndGet() == LISTED + 2) {
            write(renders().resolve("iso.before.png"), "image");
          }
        };

    var outcome =
        new Renderer(site, otherRun)
            .render(new RenderRequest(PLAN, "assets.zip", View.TOP.text(), ImageKind.AFTER));

    assertInstanceOf(RenderOutcome.Rendered.class, outcome);
    assertEquals(List.of("iso.before.png", "renders.json", "top.after.png"), names(renders()));
  }

  @Test
  void aRunThatFindsWhatItListedAlreadyRemovedByARunAtOnceStillEnds() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Files.createDirectories(renders());
    Files.writeString(renders().resolve("note.txt"), "note", StandardCharsets.UTF_8);
    Files.writeString(renders().resolve("other.txt"), "other", StandardCharsets.UTF_8);
    var steps = new AtomicInteger();
    Runnable otherRun =
        () -> {
          if (steps.incrementAndGet() == LISTED + 2) {
            remove(renders().resolve("note.txt"));
            remove(renders().resolve("other.txt"));
          }
        };

    var outcome =
        new Renderer(site, otherRun)
            .render(new RenderRequest(PLAN, "assets.zip", View.TOP.text(), ImageKind.AFTER));

    assertInstanceOf(RenderOutcome.Rendered.class, outcome);
    assertEquals(List.of("renders.json", "top.after.png"), names(renders()));
  }

  @Test
  void aFileThatArrivesAfterTheListingBreaksTheDirectoryButIsNotRemoved() throws IOException {
    // `renders/` keeps every rule when the run lists it. A note arrives straight after, so the
    // run's check finds `renders/` broken and renders over it, but the run removes only what it
    // listed: the earlier entry goes with its image and the note stays.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render(View.ISO, ImageKind.BEFORE);
    var steps = new AtomicInteger();
    Runnable otherRun =
        () -> {
          if (steps.incrementAndGet() == LISTED) {
            write(renders().resolve("late.txt"), "late");
          }
        };

    var outcome =
        new Renderer(site, otherRun)
            .render(new RenderRequest(PLAN, "assets.zip", View.TOP.text(), ImageKind.AFTER));

    assertInstanceOf(RenderOutcome.Rendered.class, outcome);
    assertEquals(List.of("late.txt", "renders.json", "top.after.png"), names(renders()));
    assertEquals(
        List.of("top.after"),
        RenderFixtures.manifest(renders()).entries().stream()
            .map(e -> e.view() + "." + e.image().text())
            .toList());
  }

  @Test
  void aNameThatDiffersFromTheRunsImageInCaseAloneNeverRemovesTheImage() throws IOException {
    // On a volume that ignores case, `TOP.after.png` is the run's own `top.after.png`, and
    // removing the stray name would remove the image.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    Files.createDirectories(renders());
    write(renders().resolve("TOP.after.png"), "stray");

    assertInstanceOf(RenderOutcome.Rendered.class, render(View.TOP, ImageKind.AFTER));

    assertInstanceOf(
        Reading.Accepted.class,
        PngFile.read(Files.readAllBytes(renders().resolve("top.after.png"))));
    assertInstanceOf(RenderOutcome.Rendered.class, render(View.TOP, ImageKind.AFTER));
  }

  @Test
  void aRunOfAnotherArchiveKilledBetweenItsMovesLeavesAnImageNoRunAcceptsAsTheRecords()
      throws IOException, InterruptedException {
    // The run of the other archive moves its image over the first archive's and stops before it
    // moves its record. The record still names the first archive and passes every rule but the one
    // on the image's fingerprint, so the next run of the first archive renders over it.
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);
    render(View.TOP, ImageKind.AFTER);
    Path image = renders().resolve("top.after.png");
    byte[] first = Files.readAllBytes(image);
    byte[] archive = Files.readAllBytes(site.resolve("assets.zip"));

    Files.write(site.resolve("assets.zip"), RenderFixtures.emptyZip());
    Child child = child(site, View.TOP, ImageKind.AFTER, LISTED + 1);
    Files.write(site.resolve("assets.zip"), archive);

    assertEquals(KILLED, child.exit());
    assertFalse(Arrays.equals(first, Files.readAllBytes(image)));
    var inputs = RenderFixtures.inputs(site, PLAN);
    var broken =
        assertInstanceOf(Reading.Refused.class, Renderer.checked(renders(), RENDERS, inputs));
    assertEquals("top.after.png is not the image its entry names", broken.refusal().reason());

    assertInstanceOf(RenderOutcome.Rendered.class, render(View.TOP, ImageKind.AFTER));

    assertArrayEquals(first, Files.readAllBytes(image));
    assertInstanceOf(Reading.Accepted.class, Renderer.checked(renders(), RENDERS, inputs));
  }

  private static void write(Path file, String text) {
    try {
      Files.writeString(file, text, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void remove(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void aRunThatKeepsEveryRuleKeepsEveryOtherEntryAndLeavesNoScratchFile() throws IOException {
    RenderFixtures.lay(RenderFixtures.ONE_BOX, site);

    assertFalse(Files.exists(renders()));
    render(View.TOP, ImageKind.AFTER);
    render(View.ISO, ImageKind.CHANGE);
    render(View.TOP, ImageKind.AFTER);

    assertEquals(List.of("iso.change.png", "renders.json", "top.after.png"), names(renders()));
    assertEquals(List.of(PLAN), names(site.resolve(".ae/plans")));
    assertEquals(
        List.of("iso.change", "top.after"),
        RenderFixtures.manifest(renders()).entries().stream()
            .map(e -> e.view() + "." + e.image().text())
            .toList());
  }

  /// A fresh site under the test's one, on which the `after` image of each view given was rendered.
  private Path laid(String name, List<View> views) throws IOException {
    Path at = Files.createDirectory(site.resolve(name));
    RenderFixtures.lay(RenderFixtures.ONE_BOX, at);

    for (View view : views) {
      render(at, view, ImageKind.AFTER);
    }
    return at;
  }

  private static RenderOutcome render(Path at, View view, ImageKind image) throws IOException {
    return new Renderer(at).render(new RenderRequest(PLAN, "assets.zip", view.text(), image));
  }

  // The scratch files beside the plan directories. A run that ends leaves none of its own, so only
  // a killed run's are there: the record's, when it was killed before moving it.
  private static long scratchFiles(Path at) throws IOException {
    return names(at.resolve(".ae/plans")).stream().filter(name -> name.endsWith(".tmp")).count();
  }

  private static List<String> names(Path directory) throws IOException {
    try (Stream<Path> list = Files.list(directory)) {
      return list.map(file -> file.getFileName().toString()).sorted().toList();
    }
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
}
