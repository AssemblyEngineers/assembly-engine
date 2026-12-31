package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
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
import java.nio.file.StandardCopyOption;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.serve.Launcher;
import org.assemblyengine.serve.ServeServer;

/// Serves many `ae serve` sessions from one warm process, for tests. A session is one connection of
/// the `ae-host-client` program, which stands in for `ae serve`: it has its own site, front,
/// children and streams, and shares the program's loaded code and decoded snapshots. Its children
/// are threads, which cannot be killed, so a test that ends a stuck compile or solve needs a real
/// `ae serve`.
///
/// The client sends its directory, then its input in chunks: a length and the bytes, with length 0
/// for the end of the input. The host answers with chunks of a stream number, a length and the
/// bytes, stream 0 being the exit status. A connection that closes ends the session.
public final class EngineHost {
  private static final int EXIT = 0;
  private static final int OUT = 1;
  private static final int ERR = 2;

  // Where code of a session prints, inherited by every thread the session starts.
  private static final InheritableThreadLocal<PrintStream> PRINTS = new InheritableThreadLocal<>();

  // The child a thread works for, which an error in that thread ends.
  private static final InheritableThreadLocal<HostedChild> CHILD = new InheritableThreadLocal<>();

  // The session whose front a thread belongs to, which an error in that thread ends.
  private static final InheritableThreadLocal<Session> SESSION = new InheritableThreadLocal<>();

  private EngineHost() {}

  /// Makes the calling thread, and those it starts, work for a child that prints there.
  static void enter(PrintStream prints, HostedChild child) {
    PRINTS.set(prints);
    CHILD.set(child);
  }

  /// Listens on the socket the one argument names until the process is ended. A client may connect
  /// as soon as the socket's file is there.
  public static void main(String[] arguments) throws IOException {
    var socket = Path.of(arguments[0]);
    // A socket has its file before it listens, and refuses who connects in between.
    var early = Path.of(arguments[0] + "~");
    var own = System.err;
    var routed = new PrintStream(new Routed(own), true, StandardCharsets.UTF_8);
    System.setOut(routed);
    System.setErr(routed);
    Thread.setDefaultUncaughtExceptionHandler((_, thrown) -> uncaught(thrown, own));
    try (var server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
      Files.deleteIfExists(early);
      server.bind(UnixDomainSocketAddress.of(early), 128);
      Files.move(early, socket, StandardCopyOption.ATOMIC_MOVE);
      while (true) {
        var client = server.accept();
        Thread.ofPlatform().daemon().name("ae-host-session").start(() -> session(client));
      }
    }
  }

  /// Ends what the thread worked for: a child, or else the session whose front it belongs to.
  private static void uncaught(Throwable thrown, PrintStream own) {
    var child = CHILD.get();
    var session = SESSION.get();
    if (child != null) {
      child.fault(thrown, PRINTS.get());
    } else if (session != null) {
      session.fault(thrown);
    } else {
      thrown.printStackTrace(own);
    }
  }

  private static void session(SocketChannel client) {
    try (client) {
      var input = new DataInputStream(new BufferedInputStream(Channels.newInputStream(client)));
      var output = new Chunks(new DataOutputStream(Channels.newOutputStream(client)));
      var site = Path.of(text(input));
      var error = new PrintStream(output.stream(ERR), true, StandardCharsets.UTF_8);
      var session = new Session(Thread.currentThread(), output, error);
      PRINTS.set(error);
      SESSION.set(session);
      var stdin = new HostPipe();
      Thread.ofPlatform().daemon().name("ae-host-input").start(() -> feed(input, stdin, client));
      try {
        serve(site, stdin.input(), session);
      } catch (RuntimeException | Error failure) {
        session.fault(failure);
      }
    } catch (IOException gone) {
      // The client ended first. Its session has been told through its closed streams.
    }
  }

  private static void serve(Path site, InputStream input, Session session) throws IOException {
    var error = session.error();
    var world = WorldLayout.discover(site);
    var jobs = JobPaths.world(world);
    Launcher launcher =
        role ->
            switch (role) {
              case COMPILE -> HostedChild.compile(error);
              case WORKER -> HostedChild.worker(jobs, error);
            };
    try {
      var streams = new ServeServer.Streams(input, session.output().stream(OUT), error);
      int status =
          ServeServer.runWorld(streams, new RelayedProtocol(world.root()), launcher, world);
      session.end(status == 0 ? ExitCode.FINISHED : ExitCode.REFUSED);
    } catch (IOException failure) {
      session.end(ExitCode.IO, failure);
    }
  }

  /// What the client of one session is told of its end. Only the first end counts: a thread that
  /// faults ends the session under the others, whose own failures then say nothing new.
  private static final class Session {
    private final Thread main;
    private final Chunks output;
    private final PrintStream error;
    private boolean ended;

    Session(Thread main, Chunks output, PrintStream error) {
      this.main = main;
      this.output = output;
      this.error = error;
    }

    Chunks output() {
      return output;
    }

    PrintStream error() {
      return error;
    }

    synchronized void end(ExitCode status) throws IOException {
      if (ended) return;
      ended = true;
      output.write(EXIT, new byte[] {(byte) status.status()}, 0, 1);
    }

    synchronized void end(ExitCode status, Throwable failure) throws IOException {
      if (!ended) error.print(Lines.fault(Faults.of(failure)) + "\n");
      end(status);
    }

    /// Ends the session as a process that halts for an error does, and has its main thread end the
    /// children.
    void fault(Throwable failure) {
      try {
        end(ExitCode.ENGINE_FAULT, failure);
      } catch (IOException gone) {
        // The client ended first.
      }
      main.interrupt();
    }
  }

  /// Hands the client's input on. A connection that ends without saying so belongs to a client that
  /// was killed, which ends the input of the session too.
  private static void feed(DataInputStream input, HostPipe stdin, SocketChannel client) {
    try {
      var to = stdin.output();
      for (int length = input.readInt(); length > 0; length = input.readInt()) {
        to.write(input.readNBytes(length));
      }
      stdin.closeWriter();
      // The client sends nothing more, so this returns once it has ended.
      input.read();
    } catch (IOException gone) {
      // The client was killed, or the session ended before it read all its input.
    } finally {
      stdin.closeWriter();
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
      for (int index = 0; index < 4; index++)
        chunk[index + 1] = (byte) (length >> (24 - 8 * index));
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
