package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.jdi.VirtualMachine;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DebugListenerTest {
  @Test
  @Timeout(20)
  void closesWhileAnAcceptedSocketIsWaitingForItsHandshake() throws Exception {
    try (var listener = new DebugListener(Duration.ofSeconds(10));
        var peer = new Socket()) {
      var accept = new FutureTask<VirtualMachine>(listener::accept);
      Thread.ofVirtual().start(accept);
      String address = listener.address();
      int port = Integer.parseInt(address.substring(address.lastIndexOf(':') + 1));
      peer.connect(new InetSocketAddress("127.0.0.1", port), 5_000);
      peer.setSoTimeout(5_000);
      var input = peer.getInputStream();
      String handshake = "JDWP-Handshake";
      assertEquals(
          handshake, new String(input.readNBytes(handshake.length()), StandardCharsets.US_ASCII));

      // The listener has accepted our socket. Keep it open and withhold the handshake response.
      var close =
          new FutureTask<Void>(() -> {
            listener.close();
            return null;
          });
      Thread.ofVirtual().start(close);
      close.get(5, TimeUnit.SECONDS);
      assertEquals(-1, input.read());
      var failure = assertThrows(ExecutionException.class, () -> accept.get(5, TimeUnit.SECONDS));
      assertInstanceOf(IOException.class, failure.getCause());
    }
  }
}
