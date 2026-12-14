package org.assemblyengine.build.fixtures;

import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.IllegalConnectorArgumentsException;
import com.sun.jdi.connect.ListeningConnector;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.ServiceLoader;

/// Owns one loopback listener and hands its connection to the VM's caller.
final class DebugListener implements AutoCloseable {
  private final ListeningConnector connector;
  private final Map<String, Connector.Argument> arguments;
  private final String address;
  private volatile Thread accepting;
  private volatile boolean closing;
  private boolean listening = true;

  DebugListener(Duration timeout) throws IOException {
    connector = socketConnector();
    arguments = connector.defaultArguments();
    arguments.get("localAddress").setValue("127.0.0.1");
    arguments.get("timeout").setValue(Long.toString(timeout.toMillis()));
    try {
      address = connector.startListening(arguments);
    } catch (IllegalConnectorArgumentsException failure) {
      throw new IOException("cannot start debugger listener", failure);
    }
  }

  /// JDI's connector registry is unsynchronized, so each listener owns its connector.
  private static ListeningConnector socketConnector() throws IOException {
    for (Connector connector : ServiceLoader.load(Connector.class)) {
      if (connector instanceof ListeningConnector listening
          && connector.name().equals("com.sun.jdi.SocketListen")) {
        return listening;
      }
    }
    throw new IOException("JDI socket listener is unavailable");
  }

  String address() {
    return address;
  }

  String agentOption() {
    return "-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,"
        + "includevirtualthreads=y,address="
        + address;
  }

  /// A caller that permits concurrent close accepts on a virtual thread. Interrupting that thread
  /// cancels both the socket accept and a handshake on an already accepted socket.
  synchronized VirtualMachine accept() throws IOException {
    accepting = Thread.currentThread();
    try {
      if (closing) {
        throw new IOException("debugger listener is closed");
      }
      return connector.accept(arguments);
    } catch (IllegalConnectorArgumentsException failure) {
      throw new IOException("cannot accept debugger connection", failure);
    } finally {
      accepting = null;
    }
  }

  @Override
  public void close() throws IOException {
    // Cancel the socket I/O before taking the connector monitor held by accept.
    closing = true;
    Thread thread = accepting;
    if (thread != null) {
      thread.interrupt();
    }
    stopListening();
  }

  private synchronized void stopListening() throws IOException {
    if (listening) {
      try {
        connector.stopListening(arguments);
        listening = false;
      } catch (IllegalConnectorArgumentsException failure) {
        throw new IOException("cannot close debugger listener", failure);
      }
    }
  }
}
