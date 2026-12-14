package org.assemblyengine.serve;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.function.UnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;

/// Drives the real front with manual deadlines and worker process lifetimes.
public final class JobFront implements Closeable {
  private static final long QUEUE_BOUND = 1 << 20;
  private final JobLedger ledger;
  private final Front front;

  public JobFront(Path site) throws Exception {
    ledger = JobLedger.open(site);
    try {
      front = Front.initialized(QUEUE_BOUND, ledger);
    } catch (Exception | Error failure) {
      try {
        ledger.close();
      } catch (IOException close) {
        failure.addSuppressed(close);
      }
      throw failure;
    }
  }

  /// Supplies a bound result produced by the real compile handler.
  public void bind(int compile, String snapshot, JsonObject checkpoint) throws Exception {
    Front.within(() -> {
      front.compile().channel().prepareBound(compile, snapshot, checkpoint);
      return null;
    });
  }

  public void send(long id, String method, String params) {
    front.send(Front.request(Long.toString(id), "ae/job/" + method, params));
  }

  public JsonObject response(long id) throws Exception {
    while (true) {
      JsonObject message = read();
      if (new JsonInteger(id).equals(message.members().get("id"))) return message;
      if (message.members().containsKey("id")) {
        throw new AssertionError("unexpected response: " + message);
      }
    }
  }

  public JsonObject read() throws Exception {
    var value = CanonicalJson.readValue(front.read().getBytes(StandardCharsets.UTF_8));
    return (JsonObject) ((ReadResult.Accepted) value).value();
  }

  public void fireCancelTimeout() {
    front.fire(Duration.ofSeconds(10));
  }

  public int workersStarted() {
    synchronized (front.router) {
      return front.children.of(Launcher.Role.WORKER).size();
    }
  }

  public WorkerProcess worker() {
    return new WorkerProcess(front.worker());
  }

  @Override
  public void close() throws IOException {
    try (ledger) {
      front.router.finish();
    }
  }

  /// Lets the test play the worker or attach the real handler to its process pipes.
  public static final class WorkerProcess {
    private final FakeChildren.FakeChild process;

    private WorkerProcess(FakeChildren.FakeChild process) {
      this.process = process;
    }

    public ChildChannel channel() {
      return process.channel();
    }

    public ChildChannel channel(UnaryOperator<OutputStream> reports) {
      return process.channel(reports);
    }

    public Delivery take() throws Exception {
      return Front.within(() -> channel().take().orElseThrow());
    }

    public void holdExit() {
      process.delayExit();
    }

    public void releaseExit() {
      process.releaseExit();
    }

    public void exit() {
      process.exit();
    }
  }
}
