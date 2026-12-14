package org.assemblyengine.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/// Marks where JVM startup ends and the packaged worker takes over stderr.
public final class WorkerDiagnosticsProbe {
  public static final String STARTED = "assembly worker starting";
  public static final String DIRECT_DIAGNOSTIC = "assembly.workerDiagnosticsProbe.direct";

  private WorkerDiagnosticsProbe() {}

  /// Marks the boundary without changing either the Java stream or its file descriptor.
  public static void main(String[] arguments) throws IOException {
    System.err.println(STARTED);
    System.err.flush();
    String diagnostic = System.getProperty(DIRECT_DIAGNOSTIC);
    if (diagnostic != null) {
      // Keep fd 2 open while the worker runs; its entry point exits the process.
      try (var stderr = new FileOutputStream(FileDescriptor.err)) {
        String line = diagnostic + System.lineSeparator();
        stderr.write(line.getBytes(StandardCharsets.UTF_8));
        ServeChild.main(arguments);
      }
      return;
    }

    ServeChild.main(arguments);
  }
}
