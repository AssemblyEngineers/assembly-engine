package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.time.Duration;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;

/// The host that serves the index: one `GET` for a name under the address of the distribution file,
/// whose answer is counted only when its status is 200. A redirect is not followed, since the
/// signature and the fingerprints, not the address, make an answer trusted, and an answer is read
/// only as far as the caller bounds it, so a host that never stops sending is cut off.
final class IndexHost {
  private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
  private static final int OK = 200;

  private final String address;
  private final Duration readTimeout;

  /// A host at an address that ends in a slash, whose reads wait at most `readTimeout` for a byte.
  IndexHost(String address, Duration readTimeout) {
    this.address = address;
    this.readTimeout = readTimeout;
  }

  /// The address every request of this host is made under.
  String address() {
    return address;
  }

  /// What the host answered: the status, and for a status of 200 the first bytes of the body. A
  /// class rather than a record, since the body is an array that a record should not hold.
  static final class Answer {
    private final int status;
    private final byte[] body;

    Answer(int status, byte[] body) {
      this.status = status;
      this.body = body;
    }

    /// Whether the status is 200, the only status that counts as an answer.
    boolean ok() {
      return status == OK;
    }

    /// At most the number of bytes the request bounded, and none for another status.
    byte[] body() {
      return body;
    }
  }

  /// Asks for a name and reads no more than `limit` bytes of the body, which is how a caller that
  /// refuses a longer answer learns that it is longer, with `limit` one byte more than it accepts.
  ///
  /// @throws EngineIoException when the request cannot be made or answered, including when the host
  ///   sends no byte for longer than the read timeout
  Answer get(String name, int limit) throws EngineIoException {
    String shown = address + name;
    HttpURLConnection connection = connect(shown);
    try {
      connection.setConnectTimeout(Math.toIntExact(CONNECT_TIMEOUT.toMillis()));
      connection.setReadTimeout(Math.toIntExact(readTimeout.toMillis()));
      connection.setInstanceFollowRedirects(false);
      connection.setUseCaches(false);
      // A closed connection ends an answer that is cut short, and leaves nothing to drain.
      connection.setRequestProperty("Connection", "close");
      return answered(connection, limit);
    } catch (SocketTimeoutException e) {
      throw new EngineIoException(shown, "requesting the server", new TimeoutException(e));
    } catch (IOException e) {
      throw new EngineIoException(shown, "requesting the server", e);
    } finally {
      connection.disconnect();
    }
  }

  /// The status, and for a status of 200 the first bytes of the body, up to the limit.
  private static Answer answered(HttpURLConnection connection, int limit) throws IOException {
    int status = connection.getResponseCode();
    if (status != OK) {
      return new Answer(status, new byte[0]);
    }

    try (InputStream body = connection.getInputStream()) {
      return new Answer(status, body.readNBytes(limit));
    }
  }

  /// A connection to an address that is not opened yet.
  private static HttpURLConnection connect(String shown) throws EngineIoException {
    try {
      if (URI.create(shown).toURL().openConnection() instanceof HttpURLConnection connection) {
        return connection;
      }
      throw new EngineFault("address-is-http", shown);
    } catch (IllegalArgumentException e) {
      // The pattern of the address keeps out white space, `?` and `#` but not every character
      // that is no part of a URI, and a request that cannot be made is an I/O failure.
      throw new EngineIoException(
          shown, "requesting the server", new MalformedURLException(e.getMessage()));
    } catch (IOException e) {
      throw new EngineIoException(shown, "requesting the server", e);
    }
  }

  /// A host that sent no byte for longer than the read timeout. The failure names its class, as
  /// every failure to reach a server does.
  private static final class TimeoutException extends IOException {
    private static final long serialVersionUID = 1L;

    TimeoutException(IOException cause) {
      super(cause);
    }
  }
}
