package org.assemblyengine.engine.registry.isolation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Runs the same origin and route observations with classes on each supported path.
class PlatformLookupLaunchTest {
  @Test
  void classpathAndNamedModuleLookupsMatchTheCases(@TempDir Path tests) throws Exception {
    for (Class<?> type :
        List.of(
            PlatformLookupProbe.class,
            fixture.reach.ReachSubject.class,
            fixture.own.Own.class,
            fixture.dependency.Dependency.class)) {
      String resource = type.getName().replace('.', '/') + ".class";
      Path destination = tests.resolve(resource);
      Files.createDirectories(destination.getParent());
      try (var in = type.getResourceAsStream("/" + resource)) {
        Files.copy(in, destination);
      }
    }
    for (String mode : List.of("classpath", "module")) {
      var paths =
          List.of(
              location(Reach.class),
              location(Component.class),
              location(CodePointOrder.class),
              location(Content.class),
              location(Coordinates.class));
      String modules = String.join(File.pathSeparator, paths);
      var command = new ArrayList<String>();
      command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
      command.addAll(List.of("--add-modules", "java.sql"));
      if (mode.equals("module")) {
        command.addAll(
            List.of(
                "--module-path",
                modules,
                "--patch-module",
                "org.assemblyengine.engine=" + tests,
                "--module",
                "org.assemblyengine.engine/" + PlatformLookupProbe.class.getName()));
      } else {
        command.addAll(
            List.of(
                "--class-path",
                modules + File.pathSeparator + tests,
                PlatformLookupProbe.class.getName()));
      }
      command.add(mode);
      command.add(
          Path.of(
                  System.getProperty("assembly.fixtureRoot"),
                  "components-platform-lookup",
                  "cases.txt")
              .toAbsolutePath()
              .toString());

      Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      assertEquals(0, process.waitFor(), mode + ": " + output);
      System.out.print(output);
      assertTrue(output.contains(mode + " bootstrap other yes bootstrap"), output);
      assertTrue(output.contains(mode + " platform other yes platform"), output);
      if (mode.equals("module")) {
        assertTrue(output.contains("module application api no api"), output);
        assertTrue(output.contains("module application dependency no dependency"), output);
        assertTrue(output.contains("module application own no own"), output);
        assertTrue(output.contains("module application other no missing"), output);
      }
    }
  }

  private static String location(Class<?> type) throws Exception {
    return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
  }
}
