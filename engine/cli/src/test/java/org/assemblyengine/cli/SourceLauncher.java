package org.assemblyengine.cli;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.OS;

/// Starts `ae` as a program of its own from the jars of this checkout, with the options of the
/// packaged one.
final class SourceLauncher {
  private static final List<String> MODULES =
      List.of(
          "cli",
          "engine",
          "lsp",
          "serve",
          "workspace",
          "canonical-json",
          "extension-api",
          "authoring",
          "authoring-api",
          "logging",
          "sync-protocol",
          "world");

  private SourceLauncher() {}

  /// The command that runs `ae` with these arguments. The modules are named one by one, because
  /// test fixtures lie beside their jars.
  static List<String> command(Path engine, List<String> arguments) {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String modules =
        Stream.concat(
                MODULES.stream().map(name -> engine.resolve(name + "/build/libs/" + name + ".jar")),
                Stream.of(engine.resolve("cli/build/library-jars")))
            .map(Path::toString)
            .collect(Collectors.joining(File.pathSeparator));
    var command = new ArrayList<String>();
    if (OS.WINDOWS.isCurrentOs()) {
      // Windows cannot start the launcher, a shell script, so Java gets the same options from here.
      command.add(java);
      if (arguments.contains("solve")) {
        command.add("--enable-native-access=org.assemblyengine.cli");
      }
      command.addAll(
          List.of(
              "--module-path",
              modules,
              "--module",
              "org.assemblyengine.cli/" + Main.class.getName()));
    } else {
      command.addAll(List.of(engine.resolve("../bin/ae-java").toString(), java, modules));
    }
    command.addAll(arguments);
    return command;
  }
}
