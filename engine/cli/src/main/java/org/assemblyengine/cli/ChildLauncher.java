package org.assemblyengine.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Launcher;

/// Starts the child processes of `ae serve`: Java processes of this one's runtime, modules and
/// class path that run [ServeChild] in the site's directory, the compile process with the stored
/// files the command line selected. What a child writes on standard error goes to this process's.
final class ChildLauncher implements Launcher {
  private final Path site;
  private final EditorInputs startup;

  ChildLauncher(Path site, EditorInputs startup) {
    this.site = site;
    this.startup = startup;
  }

  @Override
  public Process start(Role role) throws IOException {
    return builder(role).redirectError(Redirect.INHERIT).start();
  }

  /// Starts a child for a session that shares this process with others, so the child takes the
  /// session's environment and its standard error goes to the session's.
  Process start(Role role, Map<String, String> environment, PrintStream error) throws IOException {
    var builder = builder(role);
    builder.environment().clear();
    builder.environment().putAll(environment);
    var process = builder.start();
    Thread.ofVirtual()
        .start(() -> {
          try (var from = process.getErrorStream()) {
            from.transferTo(error);
          } catch (IOException ended) {
            // The child or the session has ended, and nobody reads the rest.
          }
        });
    return process;
  }

  private ProcessBuilder builder(Role role) {
    var command = new ArrayList<>(java(role));
    command.add(role.name().toLowerCase(Locale.ROOT));
    if (role == Role.COMPILE) {
      startup.snapshot().ifPresent(selector -> option(command, "--snapshot", selector));
      startup.registry().ifPresent(selector -> option(command, "--registry", selector));
    }
    return new ProcessBuilder(command).directory(site.toFile());
  }

  /// Starts the worker that runs one standalone solve from a captured checkpoint.
  Process startStandalone() throws IOException {
    var command = new ArrayList<>(java(Role.WORKER));
    command.add("standalone");
    return new ProcessBuilder(command)
        .directory(site.toFile())
        .redirectError(Redirect.DISCARD)
        .start();
  }

  /// The command line that runs [ServeChild] as this process runs `ae`: from its module path when
  /// it has one, and from its class path otherwise.
  private static List<String> java(Role role) {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String modules = System.getProperty("jdk.module.path");
    var command = new ArrayList<String>();
    command.add(java);
    if (role == Role.WORKER) {
      command.addAll(List.of("--add-modules", "ALL-DEFAULT"));
      if (modules != null) {
        command.add("--enable-native-access=" + ServeChild.class.getModule().getName());
      } else if (ServeChild.class.getModule().isNativeAccessEnabled()) {
        // A classpath worker needs the same descriptor operations as its parent. Carry the
        // caller's explicit grant only when the parent already runs with native access.
        command.add("--enable-native-access=ALL-UNNAMED");
      }
    }
    if (modules != null) {
      String main = ServeChild.class.getModule().getName() + "/" + ServeChild.class.getName();
      command.addAll(List.of("--module-path", modules, "--module", main));
    } else {
      command.addAll(
          List.of("-cp", System.getProperty("java.class.path"), ServeChild.class.getName()));
    }
    return List.copyOf(command);
  }

  private static void option(List<String> command, String name, DigestPrefix selector) {
    command.add(name);
    command.add(selector.digits());
  }
}
