package org.assemblyengine.cli;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.IdentityHashMap;
import java.util.List;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.render.scene.DesignFacts;

/// Runs a scene writer or server in a separate process with controlled filesystem operations.
final class SceneRecoveryChild {
  private SceneRecoveryChild() {}

  public static void main(String[] args) throws Exception {
    Path site = Path.of(args[1]);
    Path control = Path.of(args[2]);
    switch (args[0]) {
      case "writer" -> write(site, control);
      case "serve" -> serve(site, control, args[3]);
      case "exit" -> {}
      default -> throw new IllegalArgumentException(args[0]);
    }
  }

  /// Writes the single requested grid tile through the actual scene request.
  private static void write(Path site, Path control) throws Exception {
    Path wrapped = RecoveryFileSystem.wrap(site, control, "writer");
    var request = SceneCases.json(Files.readString(control.resolve("request.json")));
    var engine = new Engine(wrapped);
    SceneReply reply =
        engine.sceneTiles(request.members().get("params"), DesignFacts.read(List.of()));
    if (!(reply instanceof SceneReply.Result)) {
      throw new AssertionError("scene request failed: " + reply);
    }
  }

  /// Records the first input read and any checked failure at the server boundary.
  private static void serve(Path site, Path control, String mode) throws IOException {
    Path wrapped = RecoveryFileSystem.wrap(site, control, mode);
    InputStream source = System.in;
    Path prepared = control.resolve("initialize");
    if (Files.exists(prepared)) {
      source =
          new SequenceInputStream(new ByteArrayInputStream(Files.readAllBytes(prepared)), source);
    }
    InputStream input = new FirstRead(source, control);
    try {
      // Exercise the original pre-initialization recovery boundary independently of world clients.
      var streams = new org.assemblyengine.serve.ServeServer.Streams(input, System.out, System.err);
      var launcher = new ChildLauncher(wrapped, org.assemblyengine.engine.editor.EditorInputs.NONE);
      org.assemblyengine.serve.ServeServer.run(streams, new RelayedProtocol(), launcher, wrapped);
    } catch (EngineIoException failure) {
      var injected = new IdentityHashMap<Throwable, Boolean>();
      injected.put(RecoveryFileSystem.injected(wrapped), Boolean.TRUE);
      signal(
          control,
          "error",
          failure.getClass().getName()
              + "\n"
              + failure.path()
              + "\n"
              + failure.getCause().getClass().getName()
              + "\n"
              + injected.containsKey(failure.getCause()));
    }
  }

  private static void signal(Path control, String name, String value) throws IOException {
    Path temporary = control.resolve(name + ".new");
    Files.writeString(temporary, value);
    Files.move(temporary, control.resolve(name), StandardCopyOption.ATOMIC_MOVE);
  }

  /// Captures the recovery checkpoint before delivering any client input.
  private static final class FirstRead extends FilterInputStream {
    private final Path control;
    private boolean recorded;

    FirstRead(InputStream input, Path control) {
      super(input);
      this.control = control;
    }

    private void checkpoint() throws IOException {
      if (!recorded) {
        recorded = true;
        Path scratch = control.resolve("dead-scratch");
        String state =
            Files.exists(scratch) && Files.exists(Path.of(Files.readString(scratch)))
                ? "present"
                : "absent";
        signal(control, "first-read", state);
      }
    }

    @Override
    public int read() throws IOException {
      checkpoint();
      return super.read();
    }

    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      checkpoint();
      return in.read(bytes, offset, length);
    }
  }
}
