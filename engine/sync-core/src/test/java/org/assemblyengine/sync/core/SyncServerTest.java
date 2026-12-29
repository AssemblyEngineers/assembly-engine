package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins the transport of the contract over a real socket: the mod listens on 127.0.0.1 only, needs
/// the Bearer key on every request and writes canonical JSON.
class SyncServerTest {
  private static HttpResponse<String> get(
      SyncServer server, String target, String authorization, String... protocols)
      throws IOException, InterruptedException {
    var uri = URI.create("http://127.0.0.1:" + server.address().getPort() + target);
    var builder = HttpRequest.newBuilder(uri).GET();
    for (String protocol : protocols) {
      builder.header("Assembly-Protocol", protocol);
    }
    if (!authorization.isEmpty()) {
      builder.header("Authorization", authorization);
    }
    return HttpClient.newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString());
  }

  /// The IPv4 addresses of this machine that are not loopback ones.
  private static List<InetAddress> otherAddresses() throws IOException {
    var found = new ArrayList<InetAddress>();
    var interfaces = NetworkInterface.getNetworkInterfaces();
    while (interfaces != null && interfaces.hasMoreElements()) {
      NetworkInterface candidate = interfaces.nextElement();
      if (candidate.isUp() && !candidate.isLoopback()) {
        var addresses = candidate.getInetAddresses();
        while (addresses.hasMoreElements()) {
          InetAddress address = addresses.nextElement();
          if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
            found.add(address);
          }
        }
      }
    }
    return found;
  }

  /// How a connection to an address of this machine ends. `UNREACHABLE` is an address that the
  /// machine lists but cannot be connected to from its own loopback address, such as the address of
  /// a tunnel, so it says nothing about the server.
  private enum Reply {
    ACCEPTED,
    REFUSED,
    UNREACHABLE
  }

  /// Connects from a loopback port that the socket binds itself. The operating system therefore
  /// picks no source address or port at connect time, and the source port cannot be the server's.
  private static Reply connectFromLoopback(InetAddress target, int port) throws IOException {
    try (var socket = new Socket()) {
      var loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
      socket.bind(new InetSocketAddress(loopback, 0));
      return connect(socket, target, port);
    }
  }

  private static Reply connect(Socket socket, InetAddress target, int port) throws IOException {
    try {
      socket.connect(new InetSocketAddress(target, port));
      return Reply.ACCEPTED;
    } catch (ConnectException e) {
      return Reply.REFUSED;
    } catch (BindException e) {
      return Reply.UNREACHABLE;
    }
  }

  /// The build starts these tests with the setting that Fabric's server launcher makes, under which
  /// Java's loopback address is ::1 on a machine that has IPv6.
  @Test
  void listensOnTheAddressAClientCalls() throws IOException {
    try (SyncServer server = SyncServer.start(new FakeGame(), Fixtures.config())) {
      assertEquals("system", System.getProperty("java.net.preferIPv6Addresses"));
      assertEquals("127.0.0.1", server.address().getAddress().getHostAddress());
    }
  }

  @Test
  void refusesAConnectionToAnyOtherAddressOfTheMachine() throws IOException {
    List<InetAddress> others = otherAddresses();
    try (SyncServer server = SyncServer.start(new FakeGame(), Fixtures.config())) {
      var replies = new LinkedHashMap<InetAddress, Reply>();
      for (InetAddress other : others) {
        replies.put(other, connectFromLoopback(other, server.address().getPort()));
      }

      assertFalse(
          replies.containsValue(Reply.ACCEPTED), "an address accepted a connection: " + replies);
      assertTrue(
          replies.containsValue(Reply.REFUSED),
          "this test needs an address besides loopback that answers a connection from loopback: "
              + replies);
    }
  }

  @Test
  void answersTheConfiguredKeyWithCanonicalJson() throws Exception {
    try (SyncServer server = SyncServer.start(new FakeGame(), Fixtures.config())) {
      HttpResponse<String> response = get(server, "/v1/registry", "Bearer " + Fixtures.KEY);

      assertEquals(200, response.statusCode());
      assertEquals("application/json", response.headers().firstValue("Content-Type").orElse(""));
      assertEquals(
          new String(Fixtures.registry().toBytes(), StandardCharsets.UTF_8), response.body());
    }
  }

  @Test
  void selectsTheProtocolForEachRequestAfterAuthorization() throws Exception {
    try (SyncServer server = SyncServer.start(new FakeGame(), Fixtures.config())) {
      String key = "Bearer " + Fixtures.KEY;
      String legacy = get(server, "/v1/info", key).body();
      assertTrue(legacy.contains("\"protocol\":\"0.3.0\""), legacy);
      assertTrue(get(server, "/v1/info", key, "0.3.0").body().contains("\"protocol\":\"0.3.0\""));
      assertTrue(get(server, "/v1/info", key, "0.4.0").body().contains("\"protocol\":\"0.4.0\""));
      assertTrue(get(server, "/v1/info", key).body().contains("\"protocol\":\"0.3.0\""));
      for (String bad : List.of("", "0.2.0", "0.5.0", "0.4", "0.4.0, 0.4.0")) {
        var reply = get(server, "/v1/info", key, bad);
        assertEquals(400, reply.statusCode(), bad);
        assertTrue(reply.body().contains("\"code\":\"invalid_members\""), reply.body());
      }
      assertEquals(400, get(server, "/v1/info", key, "0.4.0", "0.4.0").statusCode());
      assertEquals(401, get(server, "/v1/info", "", "0.4.0", "0.3.0").statusCode());
    }
  }

  @Test
  void answersAWrongKeyAndNoKeyWith401() throws Exception {
    try (SyncServer server = SyncServer.start(new FakeGame(), Fixtures.config())) {
      HttpResponse<String> wrong = get(server, "/v1/info", "Bearer not-the-key");
      HttpResponse<String> none = get(server, "/v1/info", "");

      assertEquals(401, wrong.statusCode());
      assertEquals(401, none.statusCode());
      assertTrue(none.body().contains("\"code\":\"unauthorized\""), none.body());
    }
  }

  @Test
  void decodesAPercentEncodedQuery() throws Exception {
    var game = new FakeGame().full(FakeGame.OVERWORLD, -1, -1, 1, 1);
    try (SyncServer server = SyncServer.start(game, Fixtures.config())) {
      String target = "/v1/snapshot?dimension=minecraft%3Aoverworld&cx=0&cz=0&count_x=1&count_z=1";

      HttpResponse<String> response = get(server, target, "Bearer " + Fixtures.KEY);

      assertEquals(200, response.statusCode());
      assertTrue(response.body().contains("\"status\":\"ok\""), response.body());
    }
  }
}
