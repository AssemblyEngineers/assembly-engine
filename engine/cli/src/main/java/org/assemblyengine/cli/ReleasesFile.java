package org.assemblyengine.cli;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;

/// The file on the web that names the newest version of `ae`.
///
/// The request tells the host nothing about the version, the system, the person or the world. The
/// answer is not trusted: only a checked number leaves this class, and whatever goes wrong is the
/// same missing answer.
record ReleasesFile(URI address) {
  /// The variable that names another file.
  static final String VARIABLE = "AE_RELEASES";

  private static final String PUBLIC = "https://assemblyengine.org/releases.json";

  // Hosts on this machine, where a file can be read without https.
  private static final List<String> THIS_MACHINE = List.of("localhost", "127.0.0.1", "[::1]");

  private static final int MOST_BYTES = 4_096;

  /// The public file, or the one the environment names instead. Empty when `ae` may not ask that
  /// one: a mistake in the variable never leads back to the public file.
  static Optional<ReleasesFile> in(Map<String, String> environment) {
    String written = environment.getOrDefault(VARIABLE, PUBLIC);
    try {
      var address = new URI(written);
      String host = address.getHost();
      if (host == null) return Optional.empty();
      boolean allowed =
          "https".equalsIgnoreCase(address.getScheme())
              || ("http".equalsIgnoreCase(address.getScheme()) && THIS_MACHINE.contains(host));
      return allowed ? Optional.of(new ReleasesFile(address)) : Optional.empty();
    } catch (URISyntaxException _) {
      return Optional.empty();
    }
  }

  /// The newest version of `ae` the file names, or empty when no valid answer arrives in full
  /// within `limit`.
  Optional<ReleaseNumber> newest(Duration limit) {
    HttpRequest request = HttpRequest.newBuilder(address).header("User-Agent", "ae").GET().build();
    // Closing a client waits for its exchange, and a look-up of a host cannot be interrupted. The
    // client is shut down and left instead, so that the limit holds then too.
    HttpClient client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    try {
      // The limit is on the whole answer. `HttpRequest.timeout` ends when the headers arrive.
      HttpResponse<byte[]> response =
          client
              .sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), MOST_BYTES))
              .get(limit.toNanos(), TimeUnit.NANOSECONDS);
      return response.statusCode() == 200 ? read(response.body()) : Optional.empty();
    } catch (ExecutionException | TimeoutException _) {
      return Optional.empty();
    } catch (InterruptedException _) {
      // The interrupt is the caller's to see.
      Thread.currentThread().interrupt();
      return Optional.empty();
    } finally {
      client.shutdownNow();
    }
  }

  /// The version in the bytes of a releases file. Entries and fields this version of `ae` does not
  /// know are left alone, so the file can grow.
  static Optional<ReleaseNumber> read(byte[] bytes) {
    if (CanonicalJson.readValue(bytes) instanceof ReadResult.Accepted(JsonObject file)
        && file.members().get("format") instanceof JsonString format
        && format.value().equals("releases-1")
        && file.members().get("releases") instanceof JsonObject releases
        && releases.members().get("ae") instanceof JsonString version) {
      return ReleaseNumber.parse(version.value());
    }
    return Optional.empty();
  }
}
