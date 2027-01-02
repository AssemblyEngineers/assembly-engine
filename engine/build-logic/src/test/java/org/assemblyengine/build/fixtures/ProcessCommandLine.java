package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/// The command line of a running process, by which a test tells the children of `ae` apart.
public final class ProcessCommandLine {
  private static final Pattern WORD = Pattern.compile("\"([^\"]*)\"|(\\S+)");

  private ProcessCommandLine() {}

  /// The program and its arguments, or nothing once the process has ended.
  public static List<String> of(ProcessHandle process) {
    if (System.getProperty("os.name").startsWith("Windows")) {
      return words(reportedByWindows(process.pid()));
    }
    ProcessHandle.Info info = process.info();
    var words = new ArrayList<String>();
    info.command().ifPresent(words::add);
    info.arguments().ifPresent(arguments -> words.addAll(List.of(arguments)));
    return words;
  }

  /// Java never reports the arguments of another process on Windows, so the system is asked.
  ///
  /// A question that fails must not read as a process that has ended, so an error ends PowerShell
  /// with its own status. The answer goes to a file, since a read from a PowerShell that hangs
  /// would have no time limit.
  private static String reportedByWindows(long pid) {
    String question =
        "$ErrorActionPreference = 'Stop';"
            + " [Console]::OutputEncoding = New-Object Text.UTF8Encoding $false;"
            + " $found = Get-CimInstance Win32_Process -Filter 'ProcessId="
            + pid
            + "'; if ($found) { [Console]::Out.Write($found.CommandLine) }";
    try {
      Path answer = Files.createTempFile("command-line-", ".txt");
      try {
        var command =
            new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", question)
                .redirectOutput(answer.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT);
        // A build started from PowerShell 7 passes on module folders that powershell.exe can't
        // load.
        command.environment().remove("PSModulePath");
        Process query = command.start();
        query.getOutputStream().close();
        if (!query.waitFor(60, TimeUnit.SECONDS)) {
          query.destroyForcibly().waitFor();
          throw new IllegalStateException("PowerShell gave no command line within a minute");
        }
        if (query.exitValue() != 0) {
          throw new IllegalStateException("PowerShell ended with status " + query.exitValue());
        }
        return Files.readString(answer);
      } finally {
        Files.delete(answer);
      }
    } catch (IOException failure) {
      throw new IllegalStateException("Could not ask for a command line", failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while asking for a command line", failure);
    }
  }

  private static List<String> words(String line) {
    return WORD.matcher(line)
        .results()
        .map(word -> word.group(1) == null ? word.group(2) : word.group(1))
        .toList();
  }
}
