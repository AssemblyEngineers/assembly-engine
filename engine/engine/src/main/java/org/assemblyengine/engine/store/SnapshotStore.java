package org.assemblyengine.engine.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ChunkGaps;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.command.TileListener;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.sync.ModProtocol;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.engine.sync.SyncRefusals;
import org.assemblyengine.engine.sync.SyncStream;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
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

  private final Path site;
  private final StorePaths paths;
  private final @Nullable String dimension;
  private final @Nullable SnapshotCache cache;
  private final FileBytes fileBytes;

  /// A store for the site directory.
  public SnapshotStore(Path site) {
    this(site, null, Files::readAllBytes);
  }

  /// A store for the site directory whose snapshot loads go through the cache of an editor session.
  public SnapshotStore(Path site, SnapshotCache cache) {
    this(site, cache, Files::readAllBytes);
  }

  SnapshotStore(Path site, @Nullable SnapshotCache cache, FileBytes fileBytes) {
    this(site, StorePaths.SITE, null, cache, fileBytes);
  }

  /// Opens the world's shared store, checking selectors against the assembly's dimension.
  public SnapshotStore(WorldView layout) {
    this(layout, null);
  }

  /// Uses the editor's cache only after resolving the selector in the world store.
  public SnapshotStore(WorldView layout, @Nullable SnapshotCache cache) {
    this(layout.root(), StorePaths.world(layout), layout.dimension(), cache, Files::readAllBytes);
  }

  /// Check even a cached snapshot against the editor's effective assembly header.
  public SnapshotStore(
      WorldView layout, @Nullable SnapshotCache cache, SiteDirectory.Capture designs) {
    this(
        layout.root(),
        StorePaths.world(layout),
        designs.dimension(layout).orElse(null),
        cache,
        Files::readAllBytes);
  }

  /// Keeps the dimension check with the store even when the editor reuses a cached load.
  private SnapshotStore(
      Path site,
      StorePaths paths,
      @Nullable String dimension,
      @Nullable SnapshotCache cache,
      FileBytes fileBytes) {
    this.site = site;
    this.paths = paths;
    this.dimension = dimension;
    this.cache = cache;
    this.fileBytes = fileBytes;
  }

  /// The file open used after selection, where a concurrent prune can first become visible.
  @FunctionalInterface
  interface FileBytes {
    /// Reads the bytes of the selected path.
    byte[] read(Path path) throws IOException;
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
  public Outcome<FetchedSnapshot> fetchSnapshot(
      String serversFile, String serverName, SnapshotBox box) throws EngineIoException {
    if (otherDimension(box.dimension())) return wrongDimension(box.dimension());
    try (StoreLocks.Fetch lock = StoreLocks.fetch(site, paths)) {
      return lock.keeping(fetchSnapshot(serversFile, serverName, box, lock::beforeStore));
    }
  }

  /// Asks for the box and stores the answer, running `beforeStore` before the file is written.
  private Outcome<FetchedSnapshot> fetchSnapshot(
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
            StoreReader::readTile,
            beforeStore)
        .map(written -> fetched(written.path(), List.of(written.read())));
  }

  /// The stored path with the chunks of its tiles that hold no blocks, counted over every tile in
  /// the order of the statuses, so that no order of chunks shows.
  static FetchedSnapshot fetched(String path, List<StoredSnapshot> tiles) {
    var missing = new EnumMap<ChunkStatus, Long>(ChunkStatus.class);
    long chunks = 0;
    for (StoredSnapshot tile : tiles) {
      chunks += tile.chunks().size();
      for (SnapshotChunk chunk : tile.chunks()) {
        if (chunk instanceof SnapshotChunk.Missing none) {
          missing.merge(none.status(), 1L, Long::sum);
        }
      }
    }

    var gaps =
        new ChunkGaps(
            chunks,
            missing.getOrDefault(ChunkStatus.UNGENERATED, 0L),
            missing.getOrDefault(ChunkStatus.UNREADABLE, 0L),
            missing.getOrDefault(ChunkStatus.UNSAFE, 0L));
    return new FetchedSnapshot(path, gaps);
  }

  /// Fetches the tiles of some regions from a server of `servers.json` in one stream, stores each
  /// as a snapshot, and once every tile is stored writes the manifest that lists them. It holds the
  /// store's fetch lock as [#fetchSnapshot] does, until the manifest is written or the fetch ends
  /// without one.
  public Outcome<FetchedSnapshot> fetchTiles(
      String serversFile, String serverName, TileFetch request, TileListener listener)
      throws EngineIoException {
    return fetchTiles(serversFile, serverName, request, listener, SyncStream.IDLE);
  }

  /// Fetches the tiles as [#fetchTiles(String, String, TileFetch, TileListener)] does, waiting at
  /// most `idle` for the answer to the request and for each line of the stream.
  Outcome<FetchedSnapshot> fetchTiles(
      String serversFile,
      String serverName,
      TileFetch request,
      TileListener listener,
      Duration idle)
      throws EngineIoException {
    if (otherDimension(request.dimension())) return wrongDimension(request.dimension());
    try (StoreLocks.Fetch lock = StoreLocks.fetch(site, paths)) {
      var tiled = new TiledFetch(site, paths, idle);
      return lock.keeping(tiled.fetch(serversFile, serverName, request, listener, lock));
    }
  }

  /// Fetches the registry dump of a server of `servers.json` and stores it. A registry dump is no
  /// file a prune removes, so it takes no lock.
  public Outcome<String> fetchRegistry(String serversFile, String serverName)
      throws EngineIoException {
    return fetch(
            StoredKind.REGISTRY,
            new Request(serversFile, serverName, REGISTRY_PATH, ""),
            (name, body) -> StoreReader.read(StoredKind.REGISTRY, name, body),
            () -> {})
        .map(Written::path);
  }

  /// Finds the stored file of a kind whose name starts with the prefix in that kind's directory
  /// alone and reads its bytes, or gives the finding for a prefix that names no file or names more
  /// than one. The finding names the file by the prefix's digits, as the command line gave them. It
  /// contacts no server. The file is not yet checked: [StoreReader] does that. A snapshot selector,
  /// which may name a manifest too, is read by [#loadSnapshot].
  public Outcome<StoredFile> open(StoredKind kind, DigestPrefix prefix) throws EngineIoException {
    String relative = paths.directory(kind);
    Path directory = site.resolve(relative);
    NameMatch match;
    try {
      match = NameMatch.find(directory, prefix, "", ".json", _ -> true);
    } catch (IOException e) {
      throw new EngineIoException(relative, "listing the directory", e);
    }

    return switch (match) {
      case NameMatch.None _ -> absent(prefix, Cause.UNKNOWN);
      case NameMatch.Several _ -> absent(prefix, Cause.AMBIGUOUS);
      case NameMatch.One(var name) ->
          new Outcome.Done<>(new StoredFile(relative, name, readBytes(relative + "/" + name)));
    };
  }

  /// Opens the registry at its exact content-addressed name. The bytes still need [StoreReader]'s
  /// validation, since a file at that name may hold different content. A file absent at open gives
  /// the same finding as a selector that names none.
  public Outcome<StoredFile> openRegistry(Fingerprint fingerprint) throws EngineIoException {
    String digest = fingerprint.digits();
    String directory = paths.directory(StoredKind.REGISTRY);
    String name = StoredKind.REGISTRY.fileName(digest);
    Optional<byte[]> bytes = readIfPresent(directory + "/" + name);
    if (bytes.isEmpty()) return refusal(StoredFindings.absent(digest, Cause.UNKNOWN));
    return new Outcome.Done<>(new StoredFile(directory, name, bytes.orElseThrow()));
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
    return loadSnapshot(prefix, LoadCheckpoint.NONE);
  }

  /// An index comparison takes its dimension from the checked snapshot. Its coverage check counts
  /// live records in other dimensions as unread.
  public Outcome<SnapshotLoad> loadForIndex(DigestPrefix prefix) throws EngineIoException {
    return resolve(prefix, LoadCheckpoint.NONE);
  }

  /// Loads a stored snapshot by the same rules as [#loadSnapshot].
  ///
  /// @throws InterruptedException when cancellation is observed while loading the selected file or
  ///   its tiles
  public Outcome<SnapshotLoad> loadSnapshotInterruptibly(DigestPrefix prefix)
      throws EngineIoException, InterruptedException {
    return loadSnapshot(prefix, LoadCheckpoint.INTERRUPTIBLE);
  }

  /// A cached load is only relevant once the selector names a unique file in the store.
  private <E extends Exception> Outcome<SnapshotLoad> loadSnapshot(
      DigestPrefix prefix, LoadCheckpoint<E> checkpoint) throws EngineIoException, E {
    return selected(resolve(prefix, checkpoint), prefix);
  }

  /// Resolve a unique snapshot before deciding which dimension rules apply to the caller.
  private <E extends Exception> Outcome<SnapshotLoad> resolve(
      DigestPrefix prefix, LoadCheckpoint<E> checkpoint) throws EngineIoException, E {
    checkpoint.check();
    List<Selectable> named = selectable(prefix);
    checkpoint.check();
    if (named.isEmpty()) {
      return absent(prefix, Cause.UNKNOWN);
    }
    if (named.size() > 1) {
      return absent(prefix, Cause.AMBIGUOUS);
    }

    Selectable one = named.getFirst();
    SnapshotCache kept = cache;
    if (kept == null) {
      return load(one, prefix, checkpoint);
    }

    Optional<SnapshotLoad> reused = kept.reuse(site, one.path());
    checkpoint.check();
    if (reused.isPresent()) {
      return new Outcome.Done<>(reused.orElseThrow());
    }

    Outcome<SnapshotLoad> loaded = load(one, prefix, checkpoint);
    checkpoint.check();
    if (selected(loaded, prefix) instanceof Outcome.Done<SnapshotLoad> done) {
      kept.keep(site, done.value());
    }
    return loaded;
  }

  /// The manifest and its tiles have one dimension, checked on every selection.
  private Outcome<SnapshotLoad> selected(Outcome<SnapshotLoad> result, DigestPrefix prefix) {
    if (result instanceof Outcome.Done<SnapshotLoad>(var load)
        && otherDimension(load.snapshot().dimension())) {
      return refusal(StoredFindings.otherDimension(load, prefix.digits()));
    }
    return result;
  }

  private boolean otherDimension(String requested) {
    // Only an original site can select a snapshot without a checked assembly dimension.
    return dimension == null ? !paths.equals(StorePaths.SITE) : !dimension.equals(requested);
  }

  /// Refuse before contacting the server, naming the option that selects the assembly's dimension.
  private <T> Outcome<T> wrongDimension(String requested) {
    String message =
        dimension == null
            ? "Check the assembly header before fetching --dimension " + requested + "."
            : "You asked for --dimension "
                + requested
                + ". Use --dimension "
                + dimension
                + " for this assembly.";
    return refusal(new Finding.Plain(Code.SYNC_ANSWER, Cause.OTHER_DIMENSION, Place.NONE, message));
  }

  /// Reads the one file a snapshot selector named, a manifest with every tile it lists, and gives
  /// the finding for a file the reader refuses.
  private <E extends Exception> Outcome<SnapshotLoad> load(
      Selectable one, DigestPrefix prefix, LoadCheckpoint<E> checkpoint)
      throws EngineIoException, E {
    Optional<byte[]> present = readIfPresent(one.path());
    checkpoint.check();
    if (present.isEmpty()) return absent(prefix, Cause.UNKNOWN);
    byte[] bytes = present.orElseThrow();
    if (one.directory().equals(paths.manifests())) {
      return ManifestFile.load(
          paths, one.fileName(), bytes, prefix.digits(), this::readIfPresent, checkpoint);
    }

    return switch (StoreReader.readSnapshot(paths, one.fileName(), bytes, checkpoint)) {
      case Reading.Accepted<SnapshotLoad> accepted -> new Outcome.Done<>(accepted.value());
      case Reading.Refused<SnapshotLoad> refused ->
          refusal(
              StoredFindings.refused(
                  StoredKind.SNAPSHOT,
                  new StoredFile(one.directory(), one.fileName(), bytes),
                  prefix.digits(),
                  refused.refusal()));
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
  public record Selectable(String directory, String fileName) {
    String path() {
      return directory + "/" + fileName;
    }
  }

  /// The files of both directories named by a digest and `.json` whose digest starts with the
  /// prefix. Any other entry, such as a lock file of the store, is no file a selector names.
  public List<Selectable> selectable(DigestPrefix prefix) throws EngineIoException {
    var named = new ArrayList<Selectable>();
    for (String directory : List.of(paths.snapshots(), paths.manifests())) {
      Path listed = site.resolve(directory);
      if (!Files.isDirectory(listed)) {
        continue;
      }

      try (Stream<Path> entries = Files.list(listed)) {
        entries
            .map(entry -> entry.getFileName().toString())
            .filter(StoredKind::isFileName)
            .filter(name -> name.startsWith(prefix.digits()))
            .sorted(CodePointOrder.INSTANCE)
            .forEach(name -> named.add(new Selectable(directory, name)));
      } catch (UncheckedIOException e) {
        throw new EngineIoException(
            directory, "listing the directory", Objects.requireNonNull(e.getCause()));
      } catch (IOException e) {
        throw new EngineIoException(directory, "listing the directory", e);
      }
    }
    return named;
  }

  private static <T> Outcome<T> absent(DigestPrefix prefix, Cause cause) {
    return refusal(StoredFindings.absent(prefix.digits(), cause));
  }

  /// Treats a file that disappears before it can be opened like one that was absent all along.
  private Optional<byte[]> readIfPresent(String path) throws EngineIoException {
    try {
      return Optional.of(readBytes(path));
    } catch (EngineIoException failure) {
      if (failure.getCause() instanceof NoSuchFileException) return Optional.empty();
      throw failure;
    }
  }

  /// Reads a file, and names it by its directory and name when the read fails.
  private byte[] readBytes(String path) throws EngineIoException {
    try {
      return fileBytes.read(site.resolve(path));
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }
  }

  /// What a fetch asks a server for.
  ///
  /// @param serversFile the `servers.json` as the command line names it
  /// @param serverName the server of that file to ask
  /// @param path the route of the request
  /// @param query the request's query, or empty
  private record Request(String serversFile, String serverName, String path, String query) {}

  /// A file a fetch stored.
  ///
  /// @param path where it is, relative to the site
  /// @param read what the reader that accepted it read from it
  private record Written<T>(String path, T read) {}

  /// Reads `servers.json`, finds the server, reads the mod's protocol before asking it for anything
  /// else, and stores what it answers if `reader` accepts it, or refuses.
  private <T> Outcome<Written<T>> fetch(
      StoredKind kind,
      Request request,
      BiFunction<String, byte[], Reading<T>> reader,
      BeforeStore beforeStore)
      throws EngineIoException {
    return switch (ServersFile.find(site, request.serversFile(), request.serverName())) {
      case Outcome.Refused<ServersFile.Selected> refused -> refused.refusedAs();
      case Outcome.Done<ServersFile.Selected> selected -> {
        Servers.Server server = selected.value().server();
        Optional<Finding> protocol = ModProtocol.check(server);
        yield protocol.isPresent()
            ? refusal(protocol.get())
            : answered(
                kind, SyncClient.get(server, request.path(), request.query()), reader, beforeStore);
      }
    };
  }

  /// Stores a 200 answer, and refuses any other answer by the refusal it carries.
  private <T> Outcome<Written<T>> answered(
      StoredKind kind,
      SyncAnswer answer,
      BiFunction<String, byte[], Reading<T>> reader,
      BeforeStore beforeStore)
      throws EngineIoException {
    if (answer.statusCode() == HttpURLConnection.HTTP_OK) {
      return store(kind, answer.body(), reader, beforeStore);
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
  private <T> Outcome<Written<T>> store(
      StoredKind kind,
      byte[] body,
      BiFunction<String, byte[], Reading<T>> reader,
      BeforeStore beforeStore)
      throws EngineIoException {
    String digest = StoreReader.digest(body);
    return switch (reader.apply(kind.fileName(digest), body)) {
      case Reading.Refused<T>(var refused) -> {
        if (refused.cause() == Cause.MISNAMED) {
          throw new EngineFault(
              "stored-name-is-the-digest", "the name of the file comes from its own bytes");
        }

        yield refusal(new Finding.Plain(Code.SYNC_ANSWER, refused.cause(), Place.NONE));
      }
      case Reading.Accepted<T>(var read) -> {
        if (read instanceof StoredSnapshot snapshot && otherDimension(snapshot.dimension())) {
          String message =
              "The server returned a snapshot of "
                  + snapshot.dimension()
                  + " for --dimension "
                  + dimension
                  + ", the assembly's dimension.";
          yield refusal(
              new Finding.Plain(Code.SYNC_ANSWER, Cause.OTHER_DIMENSION, Place.NONE, message));
        }
        yield new Outcome.Done<>(new Written<>(install(kind, digest, body, beforeStore), read));
      }
    };
  }

  /// Writes an accepted answer as it came, since the mod's answer is canonical JSON, and gives the
  /// path it is stored at.
  private String install(StoredKind kind, String digest, byte[] body, BeforeStore beforeStore)
      throws EngineIoException {
    String directoryName = paths.directory(kind);
    String path = directoryName + "/" + kind.fileName(digest);
    beforeStore.run();
    try {
      WorldView.checkManagedParent(site, site.resolve(directoryName));
      Path directory = Files.createDirectories(site.resolve(directoryName));
      writeWhole(directory, kind.fileName(digest), body);
    } catch (IOException e) {
      throw new EngineIoException(path, "writing the file", e);
    }

    return path;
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
