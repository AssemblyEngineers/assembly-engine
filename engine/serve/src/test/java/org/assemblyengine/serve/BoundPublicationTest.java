package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.OpenBuffers;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The workspace delivers a binding only after its checkpoint crosses the front pipe.
class BoundPublicationTest {
  @TempDir Path site;

  @Test
  void aSecondBindingWaitsForItsPipeAcknowledgmentBeforePublicationAndAnswer() throws Exception {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(fixture.resolve("floor.ae"), site.resolve("floor.ae"));
    var input = new TestPipe();
    var output = new TestPipe();
    var channel = new ChildChannel(input.input(), output.output());
    var publications = new CopyOnWriteArrayList<Integer>();
    var publisher =
        new Workspace.Publisher() {
          @Override
          public void prepareBound(int compile, BoundSnapshot snapshot) {
            try {
              channel.prepareBound(compile, snapshot.id(), CheckpointCodec.write(snapshot));
            } catch (java.io.IOException failure) {
              throw new java.io.UncheckedIOException(failure);
            }
          }

          @Override
          public void publish(Workspace.Ready ready) {
            publications.add(ready.compile());
          }
        };
    try (var timer = Executors.newSingleThreadScheduledExecutor();
        var workers = Executors.newFixedThreadPool(2);
        var workspace =
            new Workspace(
                site,
                EditorContext.start(new EditorInputs(Optional.empty(), Optional.empty())),
                new Workspace.Threads(timer, workers),
                publisher)) {
      try {
        workspace.start();
        var first = workspace.currentView();
        var a = readPreparation(output);
        Frames.writeControl(input.output(), Controls.boundAck(a.compile(), a.snapshot()));
        assertEquals(1, ((Workspace.Ready) first.get(10, TimeUnit.SECONDS).stage()).compile());

        String text = Files.readString(site.resolve("floor.ae")) + " ".repeat(70_000);
        workspace.open("floor.ae", new OpenBuffers.Buffer(1, text));
        var second = workspace.currentView();
        var b = readPreparation(output);
        assertEquals(2, b.compile());
        assertEquals(
            List.of(1),
            publications,
            "B must not be published while its acknowledgment is withheld");
        assertFalse(second.isDone(), "B's answer must wait for its acknowledgment");
        Frames.writeControl(input.output(), Controls.boundAck(b.compile(), b.snapshot()));
        assertEquals(2, ((Workspace.Ready) second.get(10, TimeUnit.SECONDS).stage()).compile());
        assertEquals(List.of(1, 2), publications);
      } finally {
        channel.close();
      }
    } finally {
      channel.close();
    }
  }

  /// Reads one complete checkpoint transfer from the pipe.
  private static Controls.PrepareBound readPreparation(TestPipe pipe) throws Exception {
    var frame = Frames.read(pipe.input(), Long.MAX_VALUE).orElseThrow();
    var control = assertInstanceOf(Frames.Control.class, frame);
    return assertInstanceOf(Controls.PrepareBound.class, Controls.report(control.value()));
  }
}
