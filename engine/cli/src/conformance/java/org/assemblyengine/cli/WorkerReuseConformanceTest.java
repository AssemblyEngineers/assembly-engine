package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Observes worker starts at the launcher and verifies the results of the real child process.
class WorkerReuseConformanceTest {
  @TempDir Path temp;

  @Test
  void aStaleRunStartsOneWorkerForListingAndAllJobs() throws Exception {
    var site = install(temp.resolve("batch"), "batch");
    var children = new ArrayList<Process>();
    var command =
        new SolveCommand((root, inputs) -> {
          var process = new ChildLauncher(root, inputs).startStandalone();
          children.add(process);
          return process;
        });
    command.stale = true;
    var inputs = StaleRun.inputs(site);
    command.snapshot = inputs.snapshot().orElseThrow();
    command.registry = inputs.registry().orElseThrow();
    var out = new ByteArrayOutputStream();
    var events =
        new EventSink(
            Rendering.JSON,
            InputStream.nullInputStream(),
            new PrintStream(out),
            new PrintStream(new ByteArrayOutputStream()));
    assertEquals(
        ExitCode.FINISHED, command.run(site, events), out.toString(StandardCharsets.UTF_8));
    assertEquals(
        3,
        out.toString(StandardCharsets.UTF_8)
            .lines()
            .filter(line -> line.contains("\"event\":\"job\""))
            .count());
    assertEquals(1, children.size(), "worker starts");
  }

  static Path install(Path destination, String request) throws IOException {
    var root = Files.createDirectory(destination).toRealPath();
    PendingSolveSite.installStored(root);
    var component = component(request.equals("two") ? "Second" : "Entry");
    var fingerprint = Fingerprint.of(component);
    var jars = Files.createDirectories(root.resolve(".ae/components"));
    Files.write(jars.resolve(fingerprint.digits() + ".jar"), component);
    Files.writeString(
        root.resolve("ae.lock"),
        "{\"components\":{\"fixture.reuse\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
    Files.writeString(
        root.resolve("site.ae"),
        """
        site trial {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["fixture.reuse"]
        }
        """);
    Files.writeString(root.resolve("items.ae"), design(request));
    return root;
  }

  private static String design(String request) {
    return switch (request) {
      case "empty" -> "";
      case "batch" -> "item a {}\nitem b {}\nitem c {}\n";
      case "batch-failed" -> "item a {}\nitem b { mode = 1 }\nitem c {}\n";
      case "batch-crash" -> "item a {}\nitem b { mode = 3 }\nitem c {}\n";
      case "failed" -> "item a { mode = 1 }\n";
      case "cancelled" -> "item a { mode = 2 }\n";
      case "timeout", "crash" -> "item a { mode = 3 }\n";
      case "heap" -> "item a { mode = 4 }\n";
      case "encoder" -> "item a { mode = 5 }\n";
      case "closed" -> "item a { mode = 6 }\n";
      case "defaults" -> "item a { mode = 7 }\n";
      case "observed" -> "item a { mode = 8 }\n";
      case "one", "two" -> "item a {}\n";
      default -> throw new IllegalArgumentException(request);
    };
  }

  private static byte[] component(String entry) throws IOException {
    var parts = new ArrayList<FixtureZip.Entry>();
    parts.add(compiled("authoring/Entry"));
    if (entry.equals("Second")) parts.add(compiled("authoring/Second"));
    var descriptor =
        """
        {"id":"fixture.reuse","api":"0.5.25","entry":"fixture.reuse.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.11",
         "entry":"fixture.reuse.authoring.%s","exports":[]}}
        """
            .formatted(entry);
    return FixtureZip.write(
        List.of(
            compiled("engine/Entry"),
            new FixtureZip.Entry(
                "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(FixtureZip.write(parts))),
            new FixtureZip.Entry(
                "component.json",
                new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8)))));
  }

  private static FixtureZip.Entry compiled(String name) throws IOException {
    String path = "fixture/reuse/" + name + ".class";
    try (var input =
        Objects.requireNonNull(WorkerReuseConformanceTest.class.getResourceAsStream("/" + path))) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
