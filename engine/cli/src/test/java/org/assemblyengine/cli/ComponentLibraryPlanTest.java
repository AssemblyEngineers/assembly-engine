package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A plan of a site reads the library that adding a component brought, with nothing done in
/// between: the design uses an element of the library, and the plan writes the cells that both
/// give.
class ComponentLibraryPlanTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "lowering");
  // The site of the lowering cases, whose lock and jar are left out so that the run adds its own.
  private static final Path SITE = FIXTURES.resolve("base").resolve("site");
  private static final Path COMPONENTS = SITE.resolve(".ae").resolve("components");
  // The library of the case that reads a data file: a reader of fixture.shapes named `tablet`.
  private static final Path LIBRARIES =
      FIXTURES.resolve("data-file-library").resolve("site").resolve(".ae").resolve("libraries");

  @TempDir Path site;

  private void run(String... arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(arguments),
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    assertEquals(
        0, status, out.toString(StandardCharsets.UTF_8) + err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void aPlanUsesAnElementOfTheLibraryThatAddingAComponentBrought() throws IOException {
    PlanHashTest.emptyWorld(site);
    for (String kept : List.of(".ae/snapshots", ".ae/registry")) {
      copy(SITE.resolve(kept), site.resolve(kept.replace(".ae/", ".ae-world/")));
    }
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { language = 1 format = 2 uses = [\"fixture.shapes\"] }");
    Files.writeString(
        site.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,-8,0] max = [47,15,15] } }");
    // fixture.shapes lowers only elements with names it lists, `tile` among them.
    Files.writeString(site.resolve("bay/tile.ae"), "shadow tile {\n  mode = 0\n  on = tablet\n}\n");
    writeJarWithLibrary(site.resolve("shapes.jar"));

    run("component", "add", "--file", "shapes.jar");
    run("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "9e13");

    String order;
    try (Stream<Path> made = Files.list(site.resolve(".ae-world").resolve("plans"))) {
      order = Files.readString(made.findFirst().orElseThrow().resolve("order.json"));
    }
    // The two cells of the library's `tablet`, which its data file makes, and east of them the
    // design's copy of the far one.
    assertEquals("{\"units\":[[[2,0,2]],[[3,0,2]],[[4,0,2]]]}", order.strip());
  }

  // The component's jar of the site with the files of the library added as its library.
  private static void writeJarWithLibrary(Path target) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var out = new ZipOutputStream(bytes)) {
      try (Stream<Path> jars = Files.list(COMPONENTS);
          var in = new ZipInputStream(Files.newInputStream(jars.findFirst().orElseThrow()))) {
        for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
          out.putNextEntry(new ZipEntry(entry.getName()));
          in.transferTo(out);
          out.closeEntry();
        }
      }
      Path library;
      try (Stream<Path> libraries = Files.list(LIBRARIES)) {
        library = libraries.findFirst().orElseThrow();
      }
      try (Stream<Path> walk = Files.walk(library)) {
        for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
          String path = library.relativize(file).toString().replace('\\', '/');
          out.putNextEntry(new ZipEntry("META-INF/assembly/library/" + path));
          Files.copy(file, out);
          out.closeEntry();
        }
      }
    }
    Files.write(target, bytes.toByteArray());
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        Path target = to.resolve(from.relativize(file));
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }
}
