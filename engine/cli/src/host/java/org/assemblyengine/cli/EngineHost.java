package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.Channels;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;

/// Serves many `ae serve` sessions from one warm process, for tests. A session is one connection of
/// the `ae-host-client` program, which stands in for `ae serve`: it has its own site, front, compile
/// child and streams, and shares only the program's loaded and compiled code. Its worker, which runs
/// solvers that must be killable, is a process of its own as in `ae serve`.
///
/// The client sends its directory and environment, then its input in chunks: a length and the bytes,
/// with length 0 for the end of the input. The host answers with chunks of a stream number, a length
/// and the bytes, stream 0 being the exit status. A connection that closes ends the session.
public final class EngineHost {
  private static final int EXIT = 0;
  private static final int OUT = 1;
  private static final int ERR = 2;
  private static final boolean REAL_WORKERS = Boolean.getBoolean("ae.host.real-workers");

  // Where code of a session prints, inherited by every thread the session starts.
  private static final InheritableThreadLocal<PrintStream> PRINTS = new InheritableThreadLocal<>();

  // The child a thread works for, which an error in that thread ends.
  private static final InheritableThreadLocal<HostedChild> CHILD = new InheritableThreadLocal<>();

  private EngineHost() {}

  /// Makes the calling thread, and those it starts, work for a child that prints there.
  static void enter(PrintStream prints, HostedChild child) {
    PRINTS.set(prints);
    CHILD.set(child);
  }

  /// Listens on the socket the one argument names until the process is ended.
  public static void main(String[] arguments) throws IOException {
    var socket = Path.of(arguments[0]);
    var own = System.err;
    var routed = new PrintStream(new Routed(own), true, StandardCharsets.UTF_8);
    System.setOut(routed);
    System.setErr(routed);
    Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> uncaught(thrown, own));
    var sessions = new AtomicInteger();
    try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      Files.deleteIfExists(socket);
      server.bind(UnixDomainSocketAddress.of(socket), 128);
      while (true) {
        var client = server.accept();
        Thread.ofPlatform()
            .daemon()
            .name("ae-host-session-" + sessions.incrementAndGet())
            .start(() -> session(client, own));
      }
    }
  }

  private static void uncaught(Throwable thrown, PrintStream own) {
    var child = CHILD.get();
    if (child == null) {
      thrown.printStackTrace(own);
    } else {
      child.fault(thrown, PRINTS.get());
    }
  }

  private static void session(SocketChannel client, PrintStream own) {
    try (client) {
      var input = new DataInputStream(new BufferedInputStream(Channels.newInputStream(client)));
      var output = new Chunks(new DataOutputStream(Channels.newOutputStream(client)));
      var site = Path.of(text(input));
      var environment = new TreeMap<String, String>();
      for (int left = input.readInt(); left > 0; left--) environment.put(text(input), text(input));
      var error = new PrintStream(output.stream(ERR), true, StandardCharsets.UTF_8);
      PRINTS.set(error);
      var stdin = new HostPipe();
      Thread.ofPlatform().daemon().name("ae-host-input").start(() -> feed(input, stdin, client));
      int status = serve(site, environment, stdin.input(), output.stream(OUT), error);
      output.write(EXIT, new byte[] {(byte) status}, 0, 1);
    } catch (IOException gone) {
      // The client ended first. Its session has been told through its closed streams.
    } catch (RuntimeException | Error failure) {
      failure.printStackTrace(own);
    }
  }

  private static int serve(
      Path site,
      Map<String, String> environment,
      InputStream input,
      OutputStream output,
      PrintStream error) {
    var processes = new ChildLauncher(site, EditorInputs.NONE);
    Launcher launcher =
        role ->
            switch (role) {
              case COMPILE -> HostedChild.compile(error);
              case WORKER ->
                  REAL_WORKERS
                      ? processes.start(role, environment, error)
                      : HostedChild.worker(site, error);
            };
    try {
      var streams = new ServeServer.Streams(input, output, error);
      int status = ServeServer.run(streams, new RelayedProtocol(), launcher, site);
      return (status == 0 ? ExitCode.FINISHED : ExitCode.REFUSED).status();
    } catch (IOException failure) {
      error.print(Lines.fault(Faults.of(failure)) + "\n");
      return ExitCode.IO.status();
    }
  }

  /// Hands the client's input on. A connection that ends without saying so belongs to a client that
  /// was killed, which ends the input of the session too.
  private static void feed(DataInputStream input, HostPipe stdin, SocketChannel client) {
    try (var to = stdin.output()) {
      for (int length = input.readInt(); length > 0; length = input.readInt()) {
        to.write(input.readNBytes(length));
      }
      to.close();
      input.read();
    } catch (EOFException killed) {
      // Falls through to the close.
    } catch (IOException gone) {
      // As above.
    }
    try {
      client.close();
    } catch (IOException closed) {
      // Nothing is left to close.
    }
  }

  private static String text(DataInputStream input) throws IOException {
    int length = input.readInt();
    return new String(input.readNBytes(length), StandardCharsets.UTF_8);
  }

  /// Writes whole chunks to the client, one at a time.
  private record Chunks(DataOutputStream to) {
    synchronized void write(int stream, byte[] bytes, int offset, int length) throws IOException {
      var chunk = new byte[length + 5];
      chunk[0] = (byte) stream;
      for (int index = 0; index < 4; index++) chunk[index + 1] = (byte) (length >> 24 - 8 * index);
      System.arraycopy(bytes, offset, chunk, 5, length);
      to.write(chunk);
    }

    OutputStream stream(int number) {
      return new OutputStream() {
        @Override
        public void write(int value) throws IOException {
          write(new byte[] {(byte) value}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
          if (length > 0) Chunks.this.write(number, bytes, offset, length);
        }
      };
    }
  }

  /// Sends what a thread prints to its session, or to the host's own error stream outside one.
  private static final class Routed extends OutputStream {
    private final PrintStream own;

    private Routed(PrintStream own) {
      this.own = own;
    }

    private PrintStream destination() {
      var session = PRINTS.get();
      return session == null ? own : session;
    }

    @Override
    public void write(int value) {
      destination().write(value);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) {
      destination().write(bytes, offset, length);
    }

    @Override
    public void flush() {
      destination().flush();
    }
  }
}
