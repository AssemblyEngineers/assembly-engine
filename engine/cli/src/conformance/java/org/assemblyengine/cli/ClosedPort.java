package org.assemblyengine.cli;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/// A port of 127.0.0.1 that refuses every connection. A port that was only opened and closed could
/// be bound by another process before the case connects, and that process would answer in place of
/// the refusal. Here the listener is closed but a connection that it accepted stays open, so the
/// port stays in use until `close`, and nothing listens on it. Address reuse is off on the
/// listener. What that guards depends on the system:
///
/// - On Linux, no later bind of the port succeeds, explicit or ephemeral, whatever its socket
///   options, and the system never hands the port out as an ephemeral port.
/// - On macOS, an explicit bind with SO_REUSEADDR or SO_REUSEPORT can still take the port. So can a
///   port-0 bind on the wildcard address, which any `new ServerSocket(0)` makes, at the rate of any
///   free port. A port-0 bind on 127.0.0.1, which is how this suite's own servers bind, never gets
///   it.
final class ClosedPort implements AutoCloseable {
  private final Socket client;
  private final Socket accepted;
  private final int port;

  ClosedPort() throws IOException {
    InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    Socket client = null;
    Socket accepted = null;
    try (var listener = new ServerSocket()) {
      listener.setReuseAddress(false);
      listener.bind(new InetSocketAddress(loopback, 0), 1);
      port = listener.getLocalPort();
      client = new Socket(loopback, port);
      accepted = listener.accept();
    } catch (IOException | RuntimeException e) {
      closeQuietly(client, e);
      closeQuietly(accepted, e);
      throw e;
    }
    this.client = client;
    this.accepted = accepted;
  }

  int port() {
    return port;
  }

  @Override
  public void close() throws IOException {
    try (client;
        accepted) {
      // Both ends are closed together.
    }
  }

  private static void closeQuietly(Socket socket, Exception failure) {
    if (socket == null) {
      return;
    }
    try {
      socket.close();
    } catch (IOException e) {
      failure.addSuppressed(e);
    }
  }
}
