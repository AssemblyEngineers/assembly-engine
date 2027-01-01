package org.assemblyengine.engine.sync;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.ServerName;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;

/// Reads a machine's `servers.json`: each server the machine reaches, by name. The file is laid out
/// by hand, so it is read as a value in any layout and then checked against
/// `schemas/servers.schema.json`.
public final class Servers {
  /// A server name of the file, which a receipt also records.
  public static final Pattern NAME = ServerName.FORM;

  private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._~+/-]+=*");
  private static final Pattern ABSOLUTE = Pattern.compile("/|[A-Za-z]:[\\\\/]");
  private static final List<String> MEMBERS = List.of("key", "port", "sandbox", "sites");
  private static final int MAX_PORT = 65_535;

  private Servers() {}

  /// A server the machine reaches: the port its sync mod listens on at 127.0.0.1 and the key it
  /// expects as `Authorization: Bearer <key>`, whether it is a sandbox, and the sites it serves. A
  /// server that a command line or a receipt names is refused for a site it does not list, and a
  /// sandbox apply finds its live servers by the sites they share with it.
  ///
  /// @param port the port, from 1 to 65535
  /// @param key the server's configured key
  /// @param sandbox whether the server is marked as a sandbox
  /// @param sites the absolute paths of the sites it serves, in the file's order, none twice
  public record Server(int port, String key, boolean sandbox, List<String> sites) {
    /// Copies the sites.
    public Server {
      sites = List.copyOf(sites);
    }

    /// Whether the two servers serve a site in common. The listed sites are compared as `serves`
    /// compares them, so two spellings of one path are one site.
    public boolean sharesSiteWith(Server other) {
      List<Path> theirs = other.listedPaths().toList();
      return listedPaths().anyMatch(theirs::contains);
    }

    /// Whether the server lists the site directory. The directory and each listed site are compared
    /// as absolute normalized paths, with no symbolic link resolved, so a site written through a
    /// link is a different path from the directory the link names.
    boolean serves(Path site) {
      Path wanted = site.toAbsolutePath().normalize();
      return listedPaths().anyMatch(wanted::equals);
    }

    /// The listed sites that name a path, with their `.` and `..` segments removed.
    private Stream<Path> listedPaths() {
      return sites.stream().flatMap(listed -> asPath(listed).stream()).map(Path::normalize);
    }

    /// The server without its key, so a log never holds it.
    @Override
    public String toString() {
      return "Server[port=" + port + "]";
    }
  }

  /// The file is accepted.
  ///
  /// @param servers each server by name, in code point order of the names
  public record Accepted(Map<String, Server> servers) {
    /// Copies the servers, keeping their code point order of names so that nothing iterates them in
    /// hash order.
    public Accepted {
      servers = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(servers));
    }
  }

  /// Reads the bytes of a `servers.json`.
  public static Reading<Accepted> read(byte[] bytes) {
    return read("servers.json", bytes);
  }

  /// Reads a named `servers.json`, keeping its path in the refusal reason.
  ///
  /// The file holds keys, and a person can write one in any place. So a reason quotes nothing from
  /// the file but a name that is allowed for a server, which tells the entries apart and is not a
  /// secret. The JSON reader's own reason can quote a key that lacks its quotes, so it is left out.
  public static Reading<Accepted> read(String file, byte[] bytes) {
    return switch (CanonicalJson.readValue(bytes)) {
      case ReadResult.Refused _ ->
          new Reading.Refused<>(new Refusal(Cause.NOT_A_VALUE, file + " cannot be read as JSON"));
      case ReadResult.Accepted accepted -> readValue(accepted.value(), file);
    };
  }

  /// Checks a value against the schema and keeps each server's members.
  private static Reading<Accepted> readValue(JsonValue value, String file) {
    try {
      return new Reading.Accepted<>(matched(value, file));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Keeps each server's members after checking the schema.
  private static Accepted matched(JsonValue value, String file) {
    var servers = new LinkedHashMap<String, Server>();
    Tree root = Tree.of(value, Cause.INVALID_MEMBERS, file);
    for (Map.Entry<String, Tree> entry : root.entries().entrySet()) {
      if (!NAME.matcher(entry.getKey()).matches()) {
        throw root.mismatch(
            "must name each server with a lowercase letter and up to 63 more lowercase letters,"
                + " digits, _ or -");
      }

      servers.put(entry.getKey(), server(entry.getValue()));
    }

    return new Accepted(servers);
  }

  /// Reads one server's members.
  private static Server server(Tree node) {
    List<String> names = List.copyOf(node.entries().keySet());
    node.object(MEMBERS, names);
    if (!MEMBERS.containsAll(names)) {
      throw node.mismatch("must have no members but key, port, sandbox and sites");
    }

    String key = node.member("key").string(KEY, "must be a key of letters, digits and . _ ~ + / -");
    int port = (int) node.member("port").integerBetween(1, MAX_PORT);
    boolean sandbox = node.member("sandbox").bool();
    List<Tree> sites = node.member("sites").array(1);

    var seen = new LinkedHashSet<String>();
    for (Tree site : sites) {
      String path = site.string();
      if (!ABSOLUTE.matcher(path).lookingAt()) {
        throw site.mismatch("must be an absolute path");
      }

      if (!seen.add(path)) {
        throw site.mismatch("must not repeat a world root");
      }
    }

    return new Server(port, key, sandbox, List.copyOf(seen));
  }

  /// The path a listed site names on this system, or none for a string that no path can be made of,
  /// such as one holding a NUL character, which names no site directory.
  private static Optional<Path> asPath(String listed) {
    try {
      return Optional.of(Path.of(listed));
    } catch (InvalidPathException _) {
      return Optional.empty();
    }
  }
}
