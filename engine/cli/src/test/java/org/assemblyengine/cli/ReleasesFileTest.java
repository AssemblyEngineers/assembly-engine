package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/// Pins what the request for the newest version tells the host, and which answers count.
class ReleasesFileTest {
  private static final Duration LONG = Duration.ofSeconds(30);
  private static final String VALID =
      "{\"format\": \"releases-1\", \"releases\": {\"ae\": \"0.7.0\"}}";
  private static final ReleaseNumber NEWEST = new ReleaseNumber(0, 7, 0);

  @Test
  void theRequestHasNothingButTheAddressTheHostAndTheFixedName() throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      var request = answering(server, answer("200 OK", "", VALID));

      assertEquals(Optional.of(NEWEST), file(server).newest(LONG));

      assertEquals(
          List.of(
              "GET /releases.json HTTP/1.1",
              "Host: 127.0.0.1:" + server.getLocalPort(),
              "User-Agent: ae"),
          request.get(30, TimeUnit.SECONDS).stream()
              .sorted(
                  (left, right) -> Boolean.compare(right.startsWith("GET"), left.startsWith("GET")))
              .toList());
    }
  }

  @Test
  void onlyACompleteAnswerOfTheRightStatusAndSizeCounts() throws Exception {
    assertEquals(Optional.empty(), newest(answer("404 Not Found", "", VALID)));
    assertEquals(Optional.empty(), newest(answer("302 Found", "Location: /other.json\r\n", VALID)));
    String padded = VALID + " ".repeat(4_096 - VALID.length());
    assertEquals(Optional.of(NEWEST), newest(answer("200 OK", "", padded)));
    assertEquals(Optional.empty(), newest(answer("200 OK", "", padded + " ")));
    assertEquals(
        Optional.empty(), newest("HTTP/1.1 200 OK\r\nContent-Length: 4000\r\n\r\n" + VALID));
  }

  @Test
  void theLimitCoversTheBodyToo() throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      var release = new CompletableFuture<Void>();
      var headers =
          CompletableFuture.runAsync(() -> {
            try (var socket = server.accept()) {
              var out = socket.getOutputStream();
              out.write(
                  "HTTP/1.1 200 OK\r\nContent-Length: 50\r\n\r\n{"
                      .getBytes(StandardCharsets.US_ASCII));
              out.flush();
              release.join();
            } catch (IOException failure) {
              throw new IllegalStateException(failure);
            }
          });

      assertEquals(Optional.empty(), file(server).newest(Duration.ofSeconds(2)));

      assertFalse(headers.isDone());
      release.complete(null);
      headers.get(30, TimeUnit.SECONDS);
    }
  }

  @Test
  void aHostThatDoesNotListenGivesNoAnswer() throws Exception {
    int port;
    try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      port = server.getLocalPort();
    }
    assertEquals(Optional.empty(), at("http://127.0.0.1:" + port + "/").orElseThrow().newest(LONG));
  }

  @Test
  void onlyHttpsOrThisMachineIsAsked() {
    for (String allowed :
        List.of(
            "https://example.org/releases.json",
            "http://localhost:8000/a.json",
            "http://127.0.0.1/a.json",
            "http://[::1]:8000/a.json")) {
      assertTrue(at(allowed).isPresent(), allowed);
    }
    for (String refused :
        List.of(
            "",
            "releases.json",
            "http://example.org/releases.json",
            "http://localhost.example.org/a.json",
            "http://127.0.0.1@example.org/a.json",
            "file:///releases.json",
            "ftp://localhost/a.json",
            "https:///a.json",
            "https://example.org/a b")) {
      assertEquals(Optional.empty(), at(refused), refused);
    }
  }

  @Test
  void thePublicFileIsAskedUnlessTheVariableIsSet() {
    assertEquals(
        Optional.of(new ReleasesFile(URI.create("https://assemblyengine.org/releases.json"))),
        ReleasesFile.in(Map.of()));
  }

  @Test
  void anAddressThatCannotBeAskedGivesNoAnswer() {
    for (String address : List.of("http://127.0.0.1:99999/a.json", "http://127.0.0.1:0/a.json")) {
      assertEquals(Optional.empty(), at(address).flatMap(file -> file.newest(LONG)), address);
    }
  }

  @Test
  void theFileIsReadForItsOwnEntryOnly() {
    assertEquals(Optional.of(NEWEST), read(VALID));
    assertEquals(
        Optional.of(NEWEST),
        read(
            "{\"format\":\"releases-1\",\"more\":1,"
                + "\"releases\":{\"ae\":\"0.7.0\",\"other\":\"9.9.9\"}}"));
    for (String refused :
        List.of(
            "",
            "[]",
            "<html></html>",
            "{\"releases\":{\"ae\":\"0.7.0\"}}",
            "{\"format\":\"releases-2\",\"releases\":{\"ae\":\"0.7.0\"}}",
            "{\"format\":\"releases-1\",\"releases\":{\"other\":\"0.7.0\"}}",
            "{\"format\":\"releases-1\",\"releases\":{\"ae\":7}}",
            "{\"format\":\"releases-1\",\"releases\":{\"ae\":\"0.7.0; rm\"}}")) {
      assertEquals(Optional.empty(), read(refused), refused);
    }
  }

  private static Optional<ReleaseNumber> read(String text) {
    return ReleasesFile.read(text.getBytes(StandardCharsets.UTF_8));
  }

  private static Optional<ReleasesFile> at(String address) {
    return ReleasesFile.in(Map.of(ReleasesFile.VARIABLE, address));
  }

  private static ReleasesFile file(ServerSocket server) {
    return at("http://127.0.0.1:" + server.getLocalPort() + "/releases.json").orElseThrow();
  }

  private static Optional<ReleaseNumber> newest(String answer) throws Exception {
    try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      var request = answering(server, answer);
      Optional<ReleaseNumber> newest = file(server).newest(LONG);
      request.get(30, TimeUnit.SECONDS);
      return newest;
    }
  }

  private static String answer(String status, String headers, String body) {
    return "HTTP/1.1 "
        + status
        + "\r\n"
        + headers
        + "Content-Length: "
        + body.length()
        + "\r\n\r\n"
        + body;
  }

  /// Answers one request with the text and returns the lines of its head. A plain socket shows the
  /// request as it was sent, which a server library would already have sorted into fields.
  private static CompletableFuture<List<String>> answering(ServerSocket server, String answer) {
    return CompletableFuture.supplyAsync(() -> {
      try (var socket = server.accept()) {
        var reader =
            new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
        var lines = new ArrayList<String>();
        for (String line = reader.readLine();
            line != null && !line.isEmpty();
            line = reader.readLine()) {
          lines.add(line);
        }
        socket.getOutputStream().write(answer.getBytes(StandardCharsets.US_ASCII));
        return lines;
      } catch (IOException failure) {
        throw new IllegalStateException(failure);
      }
    });
  }
}
