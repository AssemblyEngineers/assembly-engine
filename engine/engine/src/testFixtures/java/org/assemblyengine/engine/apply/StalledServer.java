package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/// A server that starts an answer and never finishes it: once a request has been read it sends the
/// text it was given, which a test makes the status line and headers of an answer and the start of
/// its body, and then keeps the connection open and says nothing more. A client that bounds only
/// the wait for the headers waits on it forever.
public final class StalledServer implements AutoCloseable {
  private final ServerSocket listener;
  private final List<Socket> held = new ArrayList<>();
  private final Thread acceptor;

  /// A server listening on a free loopback port that answers each request with `started` and then
  /// stalls.
  public StalledServer(String started) throws IOException {
    listener = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}));
    acceptor = Thread.ofVirtual().start(() -> accept(started));
  }

  /// The port the server listens on.
  public int port() {
    return listener.getLocalPort();
  }

  private void accept(String started) {
    try {
      while (true) {
        Socket socket = listener.accept();
        synchronized (held) {
          held.add(socket);
        }
        Thread.ofVirtual().start(() -> answer(socket, started));
      }
    } catch (IOException _) {
      // The server was closed.
    }
  }

  // Reads the request up to the blank line that ends its headers, sends the start of the answer and
  // returns, leaving the connection open.
  private static void answer(Socket socket, String started) {
    try {
      InputStream in = socket.getInputStream();
      int last4 = 0;
      while (last4 != 0x0D0A0D0A) {
        int next = in.read();
        if (next < 0) {
          return;
        }
        last4 = (last4 << 8) | next;
      }

      OutputStream out = socket.getOutputStream();
      out.write(started.getBytes(StandardCharsets.UTF_8));
      out.flush();
    } catch (IOException _) {
      // The client gave up.
    }
  }

  @Override
  public void close() throws IOException {
    listener.close();
    synchronized (held) {
      for (Socket socket : held) {
        socket.close();
      }
    }
    acceptor.interrupt();
  }
}
