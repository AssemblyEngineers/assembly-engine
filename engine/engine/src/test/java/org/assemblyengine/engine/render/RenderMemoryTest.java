package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderCamera;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.asset.CellDrawings;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.TinyScene;
import org.assemblyengine.engine.render.raster.View;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a view whose drawing the heap cannot hold, or a `renders/` it cannot check, ends the
/// run with an engine fault and not an out-of-memory error, so the run still ends with `failed` and
/// writes no file, whichever of the scene's cells, what builds them, the image's rows or the PNG
/// the heap refuses. The check of a `renders/` frees its pictures before it builds the scenes of
/// the counts, so a run that the heap holds draws.
class RenderMemoryTest {
  private static final String DIGEST = "sha256:" + "0".repeat(64);
  private static final String DRAWN = "drawn";
  private static final String FAULT = "render-fits-in-memory";

  @TempDir Path logs;

  /// The inputs of a plan whose two cells, at opposite corners, frame the size given from the
  /// origin, over a stored snapshot of one chunk of air.
  private static RenderInputs inputs(int x, int y, int z) {
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld",
            TinyScene.TICK,
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(TinyScene.air(0, 0)));

    var units =
        List.of(
            List.of(new Cell(new Position(0, 0, 0), TinyScene.AIR, TinyScene.AIR)),
            List.of(new Cell(new Position(x - 1, y - 1, z - 1), TinyScene.AIR, TinyScene.AIR)));

    var plan =
        new PlanReading.Accepted(
            "p-0000000000000000",
            "minecraft:overworld",
            new PlanReading.Origin(DIGEST, DIGEST),
            false,
            new PlanReading.Cells(units, List.of(), List.of(), Map.of(), Map.of()),
            new PlanReading.Declared(Collections.emptySortedSet(), Collections.emptySortedMap()),
            new PlanReading.Supports(List.of(), List.of()),
            Optional.empty(),
            new PlanReading.Releases(List.of(), 0),
            Set.of(),
            new PlanReading.PlanMetadata(Collections.emptySortedMap(), List.of(), List.of()));
    return new RenderInputs(plan, snapshot, DIGEST, new CellDrawings(Map.of()));
  }

  /// What a program prints for an engine fault: its invariant, if the fault keeps the full heap as
  /// its cause, which tells the command line to add the limit and the way out.
  private static String ending(EngineFault fault) {
    return fault.getCause() instanceof OutOfMemoryError ? fault.invariant() : fault.toString();
  }

  /// The program of a drawing JVM: draws the top after view of the plan of [#inputs] for the size
  /// the arguments give, and prints `drawn` or [#ending] of the engine fault.
  static final class Draw {
    private Draw() {}

    /// Takes the frame's size along x, y and z.
    public static void main(String[] arguments) {
      int x = Integer.parseInt(arguments[0]);
      int y = Integer.parseInt(arguments[1]);
      int z = Integer.parseInt(arguments[2]);

      RenderInputs inputs = inputs(x, y, z);
      Frame frame = inputs.frame(View.TOP.text()).orElseThrow();

      try {
        Renderer.drawn(
            new Renderer.Drawing(
                inputs, frame, View.TOP.text(), View.TOP, ImageKind.AFTER, RenderCamera.DEFAULT));
        System.out.println(DRAWN);
      } catch (EngineFault fault) {
        System.out.println(ending(fault));
      }
    }
  }

  /// The program of a rendering JVM: one run of the renderer's steps over a `renders/` that the
  /// earlier runs left, which are checking it, drawing the view and writing the image and the
  /// record. It prints `drawn` once the files are written, or [#ending] of the engine fault with no
  /// file written.
  static final class Render {
    private Render() {}

    /// Takes the `renders/` directory, the frame's size along x and y, and z equal to x, then the
    /// view and the image kind as the command line writes them.
    public static void main(String[] arguments) throws IOException {
      Path directory = Path.of(arguments[0]);
      int size = Integer.parseInt(arguments[1]);
      int height = Integer.parseInt(arguments[2]);
      View view = View.parse(arguments[3]).orElseThrow();
      ImageKind image = ImageKind.parse(arguments[4]).orElseThrow();

      RenderInputs inputs = inputs(size, height, size);
      Files.createDirectories(directory);

      try {
        var checked =
            (Reading.Accepted<RendersFile.Manifest>) Renderer.checked(directory, "renders", inputs);
        Renderer.Drawn drawn =
            Renderer.drawn(
                new Renderer.Drawing(
                    inputs,
                    inputs.frame(view.text()).orElseThrow(),
                    view.text(),
                    view,
                    image,
                    RenderCamera.DEFAULT));

        var entries = new ArrayList<>(checked.value().entries());
        entries.removeIf(other -> other.view().equals(view.text()) && other.image() == image);
        entries.add(drawn.entry());
        entries.sort(RendersFile.Entry.ORDER);

        Files.write(directory.resolve(drawn.entry().imageName()), drawn.png());
        Files.write(
            directory.resolve(RendersFile.NAME),
            RendersFile.write(new RendersFile.Manifest(inputs.plan().planId(), entries)));
        System.out.println(DRAWN);
      } catch (EngineFault fault) {
        System.out.println(ending(fault));
      }
    }
  }

  /// How a JVM ended.
  private record Run(String label, int exit, String output, String errors) {
    /// Whether it printed one of the two endings and exited normally.
    boolean ended() {
      return exit == 0 && (output.equals(DRAWN + "\n") || output.equals(FAULT + "\n"));
    }
  }

  /// Runs a program in a JVM with the heap given under G1, which the command line runs, so the
  /// outcome does not depend on the heap of the test JVM. The JVM's own warnings go to the error
  /// file, so a refused heap shows in the explanation of a failure.
  private Run run(String label, String heap, Class<?> program, String... arguments)
      throws IOException, InterruptedException {
    Path errors = logs.resolve(label + ".txt");

    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx" + heap,
                "-XX:+UseG1GC",
                "-Xlog:all=warning:stderr",
                "-cp",
                System.getProperty("java.class.path"),
                program.getName()));
    command.addAll(List.of(arguments));

    Process process = new ProcessBuilder(command).redirectError(errors.toFile()).start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    int exit = process.waitFor();

    return new Run(label, exit, output, Files.readString(errors, StandardCharsets.UTF_8));
  }

  private Run draw(int size, int height) throws IOException, InterruptedException {
    return run(
        Integer.toString(size),
        "64m",
        Draw.class,
        Integer.toString(size),
        Integer.toString(height),
        Integer.toString(size));
  }

  /// A run of [Render] over `renders/` of the test, which the heap given holds or does not.
  private Run render(String heap, int size, String view, String image)
      throws IOException, InterruptedException {
    return run(
        view + "-" + image + "-" + size + "-" + heap,
        heap,
        Render.class,
        logs.resolve("renders").toString(),
        Integer.toString(size),
        "128",
        view,
        image);
  }

  @Test
  void aDrawingTheHeapCannotHoldIsAnEngineFaultAndNotAnOutOfMemoryError()
      throws IOException, InterruptedException {
    // Each drawing runs in a JVM with a heap of 64 MiB under G1, which the command line runs, so
    // the outcome does not depend on the heap of the test JVM. The frames are square, 128 cells
    // high, and grow from one the heap draws to one whose cells it cannot hold. Between the two,
    // the cells fit but leave too little for what is allocated after them, so the heap refuses
    // the builder's map, the rows or the PNG instead.
    var runs = new ArrayList<Run>();
    for (int size = 300; size <= 360; size += 4) {
      runs.add(draw(size, 128));
    }

    String explanation = runs.toString();
    assertTrue(runs.stream().allMatch(Run::ended), explanation);
    assertEquals(DRAWN + "\n", runs.getFirst().output(), explanation);
    assertEquals(FAULT + "\n", runs.getLast().output(), explanation);
  }

  @Test
  void aSceneFarLargerThanTheHeapIsAnEngineFault() throws IOException, InterruptedException {
    // A frame of 2000 by 384 by 2000 cells has a scene of about 6.2 GB of `int`, a hundred times
    // the heap.
    Run run = draw(2000, 384);

    assertEquals(0, run.exit(), run.toString());
    assertEquals(FAULT + "\n", run.output(), run.toString());
  }

  @Test
  void aFourthRunDrawsOverThePicturesOfThreeImagesTheHeapHolds()
      throws IOException, InterruptedException {
    // Three images of a frame the heap draws one of are in `renders/`. Checking them decodes each
    // picture, about 4.3 MB, and the counts rules then build a scene of about 44 MB, so a check
    // that keeps the pictures leaves the scene too little room. The images are drawn in a large
    // heap, and the fourth run is made in 64 MiB.
    for (String[] made : new String[][] {{"iso", "after"}, {"iso", "before"}, {"iso", "change"}}) {
      Run run = render("512m", 296, made[0], made[1]);
      assertEquals(DRAWN + "\n", run.output(), run.toString());
    }

    Run fourth = render("64m", 296, "top", "after");

    assertEquals(0, fourth.exit(), fourth.toString());
    assertEquals(DRAWN + "\n", fourth.output(), fourth.toString());
  }

  @Test
  void aDirectoryTheHeapCannotCheckIsAnEngineFaultAndLeavesItAsItWas()
      throws IOException, InterruptedException {
    // The one image in `renders/` is of a frame whose scene is larger than a heap of 64 MiB, so
    // the counts rules cannot build it, whatever else the heap holds.
    Run made = render("512m", 360, "iso", "after");
    assertEquals(DRAWN + "\n", made.output(), made.toString());
    Path renders = logs.resolve("renders");
    byte[] record = Files.readAllBytes(renders.resolve(RendersFile.NAME));

    Run run = render("64m", 360, "top", "after");

    assertEquals(0, run.exit(), run.toString());
    assertEquals(FAULT + "\n", run.output(), run.toString());
    assertEquals(List.of("iso.after.png", RendersFile.NAME), names(renders));
    assertArrayEquals(record, Files.readAllBytes(renders.resolve(RendersFile.NAME)));
  }

  private static List<String> names(Path directory) throws IOException {
    try (var list = Files.list(directory)) {
      return list.map(file -> file.getFileName().toString()).sorted().toList();
    }
  }
}
