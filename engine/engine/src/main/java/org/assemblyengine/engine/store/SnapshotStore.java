package org.assemblyengine.engine.store;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SnapshotBox;
import org.assemblyengine.engine.core.TileFetch;
import org.assemblyengine.engine.core.TileListener;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Route;
import org.jspecify.annotations.Nullable;

/// Fetches snapshots and registry dumps from a sync mod and stores each in the site, under its
/// content hash, as the bytes of the answer and nothing else. `ae plan` reads only these stored
/// copies and contacts no server, so this is the one place the world's state enters a compile. A
/// file is stored only after [StoreReader] accepts it, so the store never keeps a file its own
/// reader would refuse. A snapshot selector names a stored snapshot or a manifest of
/// `.ae/manifests/`, which reads as one snapshot with its tiles.
public final class SnapshotStore {
  private static final String SNAPSHOT_PATH = "/v1/snapshot";
  private static final String REGISTRY_PATH = "/v1/registry";
  private static final String EXTENSION = ".json";
  private static final Pattern DIGEST_NAME = Pattern.compile("[0-9a-f]{64}\\.json");

  private final Path site;
  private final @Nullable SnapshotCache cache;

  /// A store for the site directory.
  public SnapshotStore(Path site) {
    this.site = site;
    this.cache = null;
  }

  /// A store for the site directory whose snapshot loads go through the cache of an editor session.
  public SnapshotStore(Path site, SnapshotCache cache) {
    this.site = site;
    this.cache = cache;
  }

  /// What runs just before a fetch writes the file it stores.
  @FunctionalInterface
  private interface BeforeStore {
    /// Runs once the answer is accepted and before its file is written.
    void run() throws EngineIoException;
  }

  /// Fetches a snapshot of a box from a server of `servers.json`, which is given as the command
  /// line names it and read relative to the site, and stores it. It holds the store's fetch lock
  /// from the start when the site has a store, and otherwise from when it makes one, so that no
  /// prune runs while it stores.
  public Outcome<String> fetchSnapshot(String serversFile, String serverName, SnapshotBox box)
      throws EngineIoException {
    try (StoreLocks.Fetch lock = StoreLocks.fetch(site)) {
      return lock.keeping(fetchSnapshot(serversFile, serverName, box, lock::beforeStore));
    }
  }

  /// Asks for the box and stores the answer, running `beforeStore` before the file is written.
  private Outcome<String> fetchSnapshot(
      String serversFile, String serverName, SnapshotBox box, BeforeStore beforeStore)
      throws EngineIoException {
    String query =
        "?dimension="
            + URLEncoder.encode(box.dimension(), StandardCharsets.UTF_8)
            + "&cx="
            + box.cx()
            + "&cz="
            + box.cz()
            + "&count_x="
            + box.countX()
            + "&count_z="
            + box.countZ();

    return fetch(
        StoredKind.SNAPSHOT,
        new Request(serversFile, serverName, SNAPSHOT_PATH, query),
        beforeStore);
  }

  /// Fetches the tiles of some regions from a server of `servers.json` in one stream, stores each
  /// as a snapshot, and once every tile is stored writes the manifest that lists them. It holds the
  /// store's fetch lock as [#fetchSnapshot] does, until the manifest is written or the fetch ends
  /// without one.
  public Outcome<String> fetchTiles(
      String serversFile, String serverName, TileFetch request, TileListener listener)
      throws EngineIoException {
    return fetchTiles(serversFile, serverName, request, listener, SyncStream.IDLE);
  }

  /// Fetches the tiles as [#fetchTiles(String, String, TileFetch, TileListener)] does, waiting at
  /// most `idle` for the answer to the request and for each line of the stream.
  Outcome<String> fetchTiles(
      String serversFile,
      String serverName,
      TileFetch request,
      TileListener listener,
      Duration idle)
      throws EngineIoException {
    try (StoreLocks.Fetch lock = StoreLocks.fetch(site)) {
      var tiled = new TiledFetch(site, idle);
      return lock.keeping(tiled.fetch(serversFile, serverName, request, listener, lock));
    }
  }

  /// Fetches the registry dump of a server of `servers.json` and stores it. A registry dump is no
  /// file a prune removes, so it takes no lock.
  public Outcome<String> fetchRegistry(String serversFile, String serverName)
      throws EngineIoException {
    return fetch(
        StoredKind.REGISTRY, new Request(serversFile, serverName, REGISTRY_PATH, ""), () -> {});
  }

  /// Finds the stored file of a kind whose name starts with the prefix in that kind's directory
  /// alone and reads its bytes, or gives the finding for a prefix that names no file or names more
  /// than one. The finding names the file by the prefix's digits, as the command line gave them. It
  /// contacts no server. The file is not yet checked: [StoreReader] does that. A snapshot selector,
  /// which may name a manifest too, is read by [#loadSnapshot].
  public Outcome<StoredFile> open(StoredKind kind, DigestPrefix prefix) throws EngineIoException {
    Path directory = site.resolve(kind.directory());
    NameMatch match;
    try {
      match = NameMatch.find(directory, prefix, "", ".json", _ -> true);
    } catch (IOException e) {
      throw new EngineIoException(kind.directory(), "listing the directory", e);
    }

    return switch (match) {
      case NameMatch.None _ -> absent(prefix, Cause.UNKNOWN);
      case NameMatch.Several _ -> absent(prefix, Cause.AMBIGUOUS);
      case NameMatch.One one -> new Outcome.Done<>(read(kind, directory, one.name()));
    };
  }

  /// Finds the one stored snapshot or manifest whose digest starts with the prefix and reads it, a
  /// manifest with every tile it lists, or gives the finding for a prefix that names no file, names
  /// more than one in either directory or across both, or names one the reader refuses. No kind is
  /// preferred, since a tile is an ordinary stored snapshot. The finding names the file by the
  /// prefix's digits, as the command line gave them.
  ///
  /// A store made with a cache looks the prefix up first, so a prefix that names no file or several
  /// is refused whatever the cache holds. It then reuses the cache's load when that was made from
  /// the file the prefix named and none of the files it read has changed. Only a load the reader
  /// accepts is kept, so a refusal leaves the cache as it was.
  public Outcome<SnapshotLoad> loadSnapshot(DigestPrefix prefix) throws EngineIoException {
    List<Selectable> named = selectable(prefix);
    if (named.isEmpty()) {
      return absent(prefix, Cause.UNKNOWN);
    }
    if (named.size() > 1) {
      return absent(prefix, Cause.AMBIGUOUS);
    }

    Selectable one = named.getFirst();
    SnapshotCache kept = cache;
    if (kept == null) {
      return load(one, prefix);
    }

    Optional<SnapshotLoad> reused = kept.reuse(site, one.directory() + "/" + one.fileName());
    if (reused.isPresent()) {
      return new Outcome.Done<>(reused.orElseThrow());
    }

    Outcome<SnapshotLoad> loaded = load(one, prefix);
    if (loaded instanceof Outcome.Done<SnapshotLoad> done) {
      kept.keep(site, done.value());
    }
    return loaded;
  }

  /// Reads the one file a snapshot selector named, a manifest with every tile it lists, and gives
  /// the finding for a file the reader refuses.
  private Outcome<SnapshotLoad> load(Selectable one, DigestPrefix prefix) throws EngineIoException {
    StoredFile found = read(one.directory(), one.fileName());
    if (one.directory().equals(ManifestFile.DIRECTORY)) {
      return ManifestFile.load(site, found.fileName(), found.bytes(), prefix.digits());
    }

    return switch (StoreReader.readSnapshot(found.fileName(), found.bytes())) {
      case Reading.Accepted<SnapshotLoad> accepted -> new Outcome.Done<>(accepted.value());
      case Reading.Refused<SnapshotLoad> refused ->
          refusal(
              StoredFindings.refused(
                  StoredKind.SNAPSHOT, found, prefix.digits(), refused.refusal()));
    };
  }

  /// The digests of the stored snapshots and manifests a snapshot selector names, in code point
  /// order, which a client shows as the choice for a selector that names none or several.
  public List<String> snapshotCandidates(DigestPrefix prefix) throws EngineIoException {
    return selectable(prefix).stream()
        .map(file -> file.fileName().substring(0, file.fileName().length() - EXTENSION.length()))
        .sorted(CodePointOrder.INSTANCE)
        .toList();
  }

  /// A file of `.ae/snapshots/` or `.ae/manifests/` that a snapshot selector can name.
  ///
  /// @param directory the file's directory, relative to the site
  /// @param fileName its name, a digest and `.json`
  record Selectable(String directory, String fileName) {}

  /// The files of both directories named by a digest and `.json` whose digest starts with the
  /// prefix. Any other entry, such as a lock file of the store, is no file a selector names.
  List<Selectable> selectable(DigestPrefix prefix) throws EngineIoException {
    var named = new ArrayList<Selectable>();
    for (String directory : List.of(StoredKind.SNAPSHOT.directory(), ManifestFile.DIRECTORY)) {
      Path listed = site.resolve(directory);
      if (!Files.isDirectory(listed)) {
        continue;
      }

      try (Stream<Path> entries = Files.list(listed)) {
        entries
            .map(entry -> entry.getFileName().toString())
            .filter(name -> DIGEST_NAME.matcher(name).matches())
            .filter(name -> name.startsWith(prefix.digits()))
            .sorted(CodePointOrder.INSTANCE)
            .forEach(name -> named.add(new Selectable(directory, name)));
      } catch (IOException e) {
        throw new EngineIoException(directory, "listing the directory", e);
      }
    }
    return named;
  }

  private static <T> Outcome<T> absent(DigestPrefix prefix, Cause cause) {
    return refusal(StoredFindings.absent(prefix.digits(), cause));
  }

  /// Reads the bytes of the one stored file the prefix named.
  private static StoredFile read(StoredKind kind, Path directory, String name)
      throws EngineIoException {
    return readFile(kind.directory(), directory.resolve(name), name);
  }

  /// Reads the bytes of a file of a directory of the site, given relative to it.
  private StoredFile read(String directory, String name) throws EngineIoException {
    return readFile(directory, site.resolve(directory).resolve(name), name);
  }

  /// Reads a file, and names it by its directory and name when the read fails.
  private static StoredFile readFile(String directory, Path file, String name)
      throws EngineIoException {
    try {
      return new StoredFile(name, Files.readAllBytes(file));
    } catch (IOException e) {
      throw new EngineIoException(directory + "/" + name, "reading the file", e);
    }
  }

  /// What a fetch asks a server for.
  ///
  /// @param serversFile the `servers.json` as the command line names it
  /// @param serverName the server of that file to ask
  /// @param path the route of the request
  /// @param query the request's query, or empty
  private record Request(String serversFile, String serverName, String path, String query) {}

  /// Reads `servers.json`, finds the server, reads the mod's protocol before asking it for anything
  /// else, and stores what it answers, or refuses.
  private Outcome<String> fetch(StoredKind kind, Request request, BeforeStore beforeStore)
      throws EngineIoException {
    return switch (ServersFile.find(site, request.serversFile(), request.serverName())) {
      case Outcome.Refused<ServersFile.Selected> refused -> refused.refusedAs();
      case Outcome.Done<ServersFile.Selected> selected -> {
        Servers.Server server = selected.value().server();
        Optional<Finding> protocol = ModProtocol.check(server);
        yield protocol.isPresent()
            ? refusal(protocol.get())
            : answered(kind, SyncClient.get(server, request.path(), request.query()), beforeStore);
      }
    };
  }

  /// Stores a 200 answer, and refuses any other answer by the refusal it carries.
  private Outcome<String> answered(StoredKind kind, SyncAnswer answer, BeforeStore beforeStore)
      throws EngineIoException {
    if (answer.statusCode() == HttpURLConnection.HTTP_OK) {
      return store(kind, answer.body(), beforeStore);
    }

    Route route =
        switch (kind) {
          case SNAPSHOT -> Route.SNAPSHOT;
          case REGISTRY -> Route.REGISTRY;
        };

    return refusal(SyncRefusals.of(answer, route));
  }

  /// Writes the answer directly in the kind's directory, named by its digest, after the reader
  /// accepts it, so the store never keeps a file its own reader would refuse.
  private Outcome<String> store(StoredKind kind, byte[] body, BeforeStore beforeStore)
      throws EngineIoException {
    String digest = StoreReader.digest(body);
    if (StoreReader.read(kind, kind.fileName(digest), body)
        instanceof Reading.Refused<String> refused) {
      Cause cause = refused.refusal().cause();
      if (cause == Cause.MISNAMED) {
        throw new EngineFault(
            "stored-name-is-the-digest", "the name of the file comes from its own bytes");
      }

      return refusal(new Finding.Plain(Code.SYNC_ANSWER, cause, Place.NONE));
    }

    String path = kind.path(digest);
    beforeStore.run();
    try {
      Path directory = Files.createDirectories(site.resolve(kind.directory()));
      // The body is written as it came, since the mod's answer is canonical JSON.
      writeWhole(directory, kind.fileName(digest), body);
    } catch (IOException e) {
      throw new EngineIoException(path, "writing the file", e);
    }

    return new Outcome.Done<>(path);
  }

  /// Writes a file to a temporary name in its directory and moves it into place, so a write that
  /// fails partway leaves no file under the name of the whole answer, and removes the temporary
  /// file when it fails.
  static void writeWhole(Path directory, String name, byte[] body) throws IOException {
    Path temporary = SiteDirectory.createScratchFile(directory, "fetch");
    try {
      Files.write(temporary, body);
      Files.move(temporary, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      try {
        Files.deleteIfExists(temporary);
      } catch (IOException cleanup) {
        e.addSuppressed(cleanup);
      }
      throw e;
    }
  }

  private static <T> Outcome<T> refusal(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }
}
