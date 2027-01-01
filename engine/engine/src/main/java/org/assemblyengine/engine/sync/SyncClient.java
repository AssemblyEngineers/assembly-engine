package org.assemblyengine.engine.sync;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.sync.protocol.Info;

/// Sends requests to a sync mod: the snapshot store's reads and the apply client's reads,
/// protection lists and transaction submissions. It talks to 127.0.0.1 only, sends the server's key
/// on every request, follows no redirect so the key goes nowhere else, and sends no request again,
/// except that the JDK client sends a `GET` once more when its connection closes before any status
/// line came.
public final class SyncClient {
  static final String LOOPBACK = "http://127.0.0.1:";
  // A snapshot of 2,112 chunks is read in one answer, which takes the mod some time.
  private static final Duration RESPONSE_TIMEOUT = Duration.ofMinutes(10);
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);

  private SyncClient() {}

  /// Requests the current profile. The answer's protocol governs the caller's next request.
  public static SyncAnswer info(Servers.Server server) throws EngineIoException {
    return info(server, RESPONSE_TIMEOUT);
  }

  /// The same exchange with a caller's deadline.
  public static SyncAnswer info(Servers.Server server, Duration timeout) throws EngineIoException {
    return get(server, "/v1/info", "", timeout, Info.Profile.CURRENT);
  }

  /// Checks a completed transaction after the server reported support for running water.
  public static SyncAnswer inverse(Servers.Server server, String id) throws EngineIoException {
    return get(
        server, "/v1/transactions/" + id, "?inverse=true", RESPONSE_TIMEOUT, Info.Profile.CURRENT);
  }

  /// Sends `GET` for a route's path and its query, which is empty or starts with `?`, to a server
  /// and returns its answer, whose body is exactly as sent. A failure names the address without the
  /// query.
  public static SyncAnswer get(Servers.Server server, String path, String query)
      throws EngineIoException {
    return get(server, path, query, RESPONSE_TIMEOUT);
  }

  /// Sends `GET` as [#get(Servers.Server, String, String)] does, and fails when the server has not
  /// answered in full within `timeout`.
  public static SyncAnswer get(Servers.Server server, String path, String query, Duration timeout)
      throws EngineIoException {
    return get(server, path, query, timeout, Info.Profile.LEGACY);
  }

  /// Only info and inverse lookups request the current profile.
  private static SyncAnswer get(
      Servers.Server server, String path, String query, Duration timeout, Info.Profile profile)
      throws EngineIoException {
    String shown = LOOPBACK + server.port() + path;
    var request = HttpRequest.newBuilder(URI.create(shown + query)).GET();
    if (profile == Info.Profile.CURRENT) {
      request.header(Info.PROTOCOL_HEADER, Info.PROTOCOL);
    }
    return send(server, shown, request, timeout);
  }

  /// Sends `POST` of a canonical JSON body to a route's path and returns the server's answer, whose
  /// body is exactly as sent.
  public static SyncAnswer post(Servers.Server server, String path, byte[] body)
      throws EngineIoException {
    return sendBody(server, "POST", path, body, Info.Profile.LEGACY);
  }

  /// Submits the verified inverse with the same profile as its lookup.
  public static SyncAnswer postInverse(Servers.Server server, byte[] body)
      throws EngineIoException {
    return sendBody(server, "POST", "/v1/transactions", body, Info.Profile.CURRENT);
  }

  /// Sends `PUT` of a canonical JSON body to a route's path and returns the server's answer, whose
  /// body is exactly as sent.
  public static SyncAnswer put(Servers.Server server, String path, byte[] body)
      throws EngineIoException {
    return sendBody(server, "PUT", path, body, Info.Profile.LEGACY);
  }

  /// Sends a request of a method that carries a canonical JSON body.
  private static SyncAnswer sendBody(
      Servers.Server server, String method, String path, byte[] body, Info.Profile profile)
      throws EngineIoException {
    String shown = LOOPBACK + server.port() + path;

    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create(shown))
            .header("Content-Type", "application/json")
            .method(method, HttpRequest.BodyPublishers.ofByteArray(body));

    if (profile == Info.Profile.CURRENT) {
      request.header(Info.PROTOCOL_HEADER, Info.PROTOCOL);
    }
    return send(server, shown, request, RESPONSE_TIMEOUT);
  }

  /// Sends one request with the server's key and returns the answer. A failure names the address.
  private static SyncAnswer send(
      Servers.Server server, String shown, HttpRequest.Builder builder, Duration timeout)
      throws EngineIoException {
    HttpRequest request = builder.header("Authorization", "Bearer " + server.key()).build();

    try (HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(CONNECT_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .build()) {
      return awaited(client, timeout, request);
    } catch (IOException e) {
      throw unanswered(shown, e);
    } catch (InterruptedException e) {
      // The interrupt is the caller's to see, so it is restored before the failure is reported.
      Thread.currentThread().interrupt();
      throw new EngineIoException(shown, "requesting the server", new InterruptedIOException());
    }
  }

  /// Sends the request and waits for the whole answer, body included, for at most `timeout` from
  /// the send. `HttpRequest.timeout` ends when the headers arrive, so a server that stops partway
  /// through its body would hold the caller forever; the deadline is on the answer instead. An
  /// exchange that is given up is cancelled, since closing the client waits for one in flight.
  private static SyncAnswer awaited(HttpClient client, Duration timeout, HttpRequest request)
      throws IOException, InterruptedException {
    CompletableFuture<HttpResponse<byte[]>> pending =
        client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());

    try {
      HttpResponse<byte[]> response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
      return new SyncAnswer(response.statusCode(), response.body());
    } catch (TimeoutException e) {
      client.shutdownNow();
      throw new HttpTimeoutException("no answer in full within " + timeout);
    } catch (ExecutionException e) {
      throw failed(e);
    } catch (InterruptedException e) {
      client.shutdownNow();
      throw e;
    }
  }

  /// The failure of a request to an address. Only a refused connection shows that no server is
  /// listening there: any other failure comes after one has answered the connection.
  static EngineIoException unanswered(String shown, IOException failure) {
    String action = "requesting the server";
    return failure instanceof ConnectException
        ? new EngineIoException(shown, action, failure, EngineIoException.Setup.SYNC_SERVER)
        : new EngineIoException(shown, action, failure);
  }

  /// The I/O failure an exchange ended with. A runtime exception or an error is rethrown as
  /// `HttpClient.send` does, not as an I/O failure.
  static IOException failed(ExecutionException e) {
    Throwable cause = e.getCause();
    if (cause instanceof RuntimeException unchecked) {
      throw unchecked;
    }
    if (cause instanceof Error error) {
      throw error;
    }

    return cause instanceof IOException io ? io : new IOException(cause);
  }
}
