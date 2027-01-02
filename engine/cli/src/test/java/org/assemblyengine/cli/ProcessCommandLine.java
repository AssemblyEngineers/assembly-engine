package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.condition.OS;

/// The command line of a running process, by which a test tells the children of `ae` apart.
final class ProcessCommandLine {
  private static final Pattern WORD = Pattern.compile("\"([^\"]*)\"|(\\S+)");

  private ProcessCommandLine() {}

  /// The program and its arguments, or nothing once the process has ended.
  static List<String> of(ProcessHandle process) {
    if (OS.WINDOWS.isCurrentOs()) {
      return words(reportedByWindows(process.pid()));
    }
    ProcessHandle.Info info = process.info();
    var words = new ArrayList<String>();
    info.command().ifPresent(words::add);
    info.arguments().ifPresent(arguments -> words.addAll(List.of(arguments)));
    return words;
  }

  /// Java never reports the arguments of another process on Windows, so the system is asked.
  private static String reportedByWindows(long pid) {
    try {
      Process query =
          new ProcessBuilder(
                  "powershell.exe",
                  "-NoProfile",
                  "-NonInteractive",
                  "-Command",
                  "(Get-CimInstance Win32_Process -Filter 'ProcessId=" + pid + "').CommandLine")
              .redirectError(ProcessBuilder.Redirect.INHERIT)
              .start();
      query.getOutputStream().close();
      String line = new String(query.getInputStream().readAllBytes(), Charset.defaultCharset());
      int status = query.waitFor();
      if (status != 0) {
        throw new IllegalStateException("PowerShell ended with status " + status);
      }
      return line;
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
