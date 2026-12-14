package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Worker;

/// Runs the staged tool handler in a separate worker process for the pipe test.
public final class WorkerToolsChild {
  private WorkerToolsChild() {}

  /// Serves the same child channel as the worker entry point.
  public static void main(String[] arguments) throws Exception {
    Path site = Path.of(".");
    var lists = new WorkerLists(site);
    Worker.run(new ChildChannel(System.in, System.out), lists, new WorkerTools(site, lists));
  }
}
