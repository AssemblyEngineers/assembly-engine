package org.assemblyengine.engine.store;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.command.TileListener;
import org.assemblyengine.engine.command.TileProgress;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.sync.ModProtocol;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.ServersFile;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncRefusals;
import org.assemblyengine.engine.sync.SyncStream;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// A fetch of the tiles of some regions: it cuts the regions into tiles, asks the mod for the tiles
/// it does not hold already in one stream request, stores each frame as a tile the moment it is
/// accepted, and once every tile is stored writes the manifest that lists them. A journal of the
/// tiles stored so far, replaced as each is stored, lets a fetch that ended early ask for the rest.
///
/// The fetch stops at the first line of the stream that breaks a rule and keeps every tile it
/// stored before, so a fetch that fails has lost nothing it was given.
final class TiledFetch {
  private static final String STREAM_PATH = "/v1/snapshot/stream";
  private static final Comparator<Snapshot.Area> KEY_ORDER =
      Comparator.comparingInt(Snapshot.Area::cz).thenComparingInt(Snapshot.Area::cx);

  private final Path site;
  private final StorePaths paths;
  private final Duration idle;

  /// A tiled fetch into the site that waits at most `idle` for the answer to a request and for each
  /// line of the stream.
  TiledFetch(Path site, StorePaths paths, Duration idle) {
    this.site = site;
    this.paths = paths;
    this.idle = idle;
  }

  /// A tile that is in the store and listed for the fetch: its box, its digest and what it holds.
  private record Held(Snapshot.Area box, String digest, StoredSnapshot tile) {}

  /// What one fetch has: the tiles of its request and the ones it holds so far.
  private static final class Run {
    private final String dimension;
    private final List<Snapshot.Area> tiles;
    private final String requestDigest;
    private final TileListener listener;
    private final StoreLocks.Fetch lock;
    private final TreeMap<Snapshot.Area, Held> held = new TreeMap<>(KEY_ORDER);
    private List<Snapshot.Area> asked = List.of();

    /// A fetch of the tiles, which holds none yet.
    private Run(
        String dimension,
        List<Snapshot.Area> tiles,
        String requestDigest,
        TileListener listener,
        StoreLocks.Fetch lock) {
      this.dimension = dimension;
      this.tiles = tiles;
      this.requestDigest = requestDigest;
      this.listener = listener;
      this.lock = lock;
    }
  }

  /// Fetches the tiles of the regions from a server of `servers.json`, which is given as the
  /// command line names it, and returns the path of the manifest it writes. The checks come in this
  /// order, each before the next: the server is listed for the site, the journal of a resumed fetch
  /// can be read, and the mod speaks this engine's protocol, which is read though no tile is asked
  /// for.
  Outcome<FetchedSnapshot> fetch(
      String serversFile,
      String serverName,
      TileFetch request,
      TileListener listener,
      StoreLocks.Fetch lock)
      throws EngineIoException {
    return switch (ServersFile.find(site, serversFile, serverName)) {
      case Outcome.Refused<ServersFile.Selected> refused -> refused.refusedAs();
      case Outcome.Done<ServersFile.Selected> selected ->
          fetch(selected.value().server(), request, listener, lock);
    };
  }

  /// Runs the fetch against the server once it is known to list the site.
  private Outcome<FetchedSnapshot> fetch(
      Servers.Server server, TileFetch request, TileListener listener, StoreLocks.Fetch lock)
      throws EngineIoException {
    List<Snapshot.Area> tiles = RegionTiles.cut(request.regions());
    String digest = StoreReader.digest(RegionTiles.request(request.dimension(), tiles));
    var run = new Run(request.dimension(), tiles, digest, listener, lock);

    Optional<byte[]> file = request.resume() ? journalFile(digest) : Optional.empty();
    Optional<FetchJournal.Journal> journal = file.flatMap(FetchJournal::read);
    if (file.isPresent() && journal.isEmpty()) {
      String path = paths.journal(digest);
      return refusal(StoredFindings.unreadable(Cause.JOURNAL_UNREADABLE, digest, path));
    }

    Optional<Finding> protocol = ModProtocol.check(server);
    if (protocol.isPresent()) {
      return refusal(protocol.get());
    }

    journal.ifPresent(listed -> reuse(run, listed));
    reportReused(run);
    run.asked = tiles.stream().filter(box -> !run.held.containsKey(box)).toList();

    return run.asked.isEmpty() ? finish(run) : stream(server, run);
  }

  /// The bytes of the journal at a request digest, or nothing when there is no such file.
  private Optional<byte[]> journalFile(String digest) throws EngineIoException {
    String path = paths.journal(digest);
    try {
      return Optional.of(Files.readAllBytes(site.resolve(path)));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }
  }

  /// Takes the tiles of the journal that the fetch need not ask for: those the journal lists as
  /// stored for a tile of this request, whose file the store holds, the reader accepts and is the
  /// tile of that dimension and box. A resumed fetch reuses none of them when one has an `ok` chunk
  /// without biomes: a mod of the current protocol sends biomes on every `ok` chunk and a manifest
  /// holds them on every tile or on none, so the fetch starts from the first tile instead and the
  /// result never depends on when the mod was updated. The files it leaves unused stay in the store
  /// for a prune to remove.
  private void reuse(Run run, FetchJournal.Journal journal) {
    for (FetchJournal.Stored entry : journal.stored()) {
      if (!run.tiles.contains(entry.box()) || run.held.containsKey(entry.box())) {
        continue;
      }

      readTile(entry)
          .filter(tile -> tile.dimension().equals(run.dimension) && tile.box().equals(entry.box()))
          .ifPresent(
              tile -> run.held.put(entry.box(), new Held(entry.box(), entry.digest(), tile)));
    }

    if (run.held.values().stream().anyMatch(held -> lacksBiomes(held.tile()))) {
      run.held.clear();
    }
  }

  /// The tile a journal entry names, when its file is in the store and the reader accepts it.
  private Optional<StoredSnapshot> readTile(FetchJournal.Stored entry) {
    String name = StoredKind.SNAPSHOT.fileName(entry.digest());
    try {
      byte[] bytes = Files.readAllBytes(site.resolve(paths.snapshots()).resolve(name));
      return StoreReader.readTile(name, bytes) instanceof Reading.Accepted<StoredSnapshot> read
          ? Optional.of(read.value())
          : Optional.empty();
    } catch (IOException _) {
      // A file that cannot be read is a tile the fetch asks for again.
      return Optional.empty();
    }
  }

  /// Whether a tile has an `ok` chunk without biomes. A tile with no `ok` chunk has none to lack.
  private static boolean lacksBiomes(StoredSnapshot tile) {
    return tile.chunks().stream()
        .anyMatch(chunk -> chunk instanceof SnapshotChunk.Ok ok && ok.biomes().isEmpty());
  }

  /// Tells the listener of each tile found in the store, in key order, before the stream is asked
  /// for any other.
  private void reportReused(Run run) {
    int done = 0;
    for (Held held : run.held.values()) {
      done += 1;
      run.listener.reached(
          new TileProgress(region(held), path(held), done, run.tiles.size(), true));
    }
  }

  private static Region region(Held held) {
    Snapshot.Area box = held.box();
    return new Region(box.cx(), box.cz(), box.countX(), box.countZ());
  }

  private String path(Held held) {
    return paths.snapshot(held.digest());
  }

  /// Sends the request for the tiles not held and reads the stream, then finishes the fetch if
  /// every tile is stored.
  private Outcome<FetchedSnapshot> stream(Servers.Server server, Run run) throws EngineIoException {
    byte[] body = RegionTiles.request(run.dimension, run.asked);
    Optional<SyncStream> opened = SyncStream.open(server, STREAM_PATH, body, idle);
    if (opened.isEmpty()) {
      // No status line came in the time allowed for the first line: the stream has no end frame.
      return refusal(new Finding.Plain(Code.SYNC_STREAM, Cause.UNFINISHED, Place.NONE));
    }

    try (SyncStream answer = opened.get()) {
      if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
        var refused = new SyncAnswer(answer.statusCode(), answer.body());
        return refusal(SyncRefusals.of(refused, Route.SNAPSHOT_STREAM));
      }

      var reader = new FrameReader(run.dimension, run.asked, new TileFrames(run));
      Optional<Finding> ended = reader.read(answer);
      return ended.isPresent() ? refusal(ended.get()) : finish(run);
    } catch (InterruptedException e) {
      // The interrupt is the caller's to see, so it is restored before the failure is reported.
      Thread.currentThread().interrupt();
      throw new EngineIoException(STREAM_PATH, "reading the stream", new InterruptedIOException());
    }
  }

  /// What the fetch adds to the rules of the stream: the tiles of one manifest share their lowest y
  /// and their height, those it reused included, and a frame that passes is stored as a tile.
  private final class TileFrames implements FrameReader.Frames {
    private final Run run;

    private TileFrames(Run run) {
      this.run = run;
    }

    @Override
    public Optional<Cause> refuses(StoredSnapshot frame) {
      boolean sameHeader =
          run.held.values().stream()
              .allMatch(held ->
                  held.tile().minY() == frame.minY() && held.tile().height() == frame.height());
      return sameHeader ? Optional.empty() : Optional.of(Cause.INVALID_MEMBERS);
    }

    @Override
    public void accept(StoredSnapshot frame, byte[] bytes) throws EngineIoException {
      store(run, frame, bytes);
    }
  }

  /// Stores the frame as the tile of its box, under the digest of its bytes, and replaces the
  /// journal with one that lists it.
  private void store(Run run, StoredSnapshot tile, byte[] bytes) throws EngineIoException {
    String digest = StoreReader.digest(bytes);
    run.lock.beforeStore();
    write(paths.snapshots(), StoredKind.SNAPSHOT.fileName(digest), bytes);

    var held = new Held(tile.box(), digest, tile);
    run.held.put(tile.box(), held);
    var listed = run.held.values().stream().map(h -> new FetchJournal.Stored(h.box(), h.digest()));
    var journal = new FetchJournal.Journal(run.dimension, run.tiles, listed.toList());
    write(paths.fetches(), run.requestDigest + ".json", FetchJournal.write(journal));

    int done = run.held.size();
    run.listener.reached(new TileProgress(region(held), path(held), done, run.tiles.size(), false));
  }

  /// Writes the manifest of the tiles, now that every one is stored, and removes the journal.
  private Outcome<FetchedSnapshot> finish(Run run) throws EngineIoException {
    List<Held> all = List.copyOf(run.held.values());
    if (all.size() != run.tiles.size()) {
      throw new EngineFault(
          "ended-stream-has-every-tile", "a complete stream gave a frame for each box asked");
    }

    byte[] manifest = manifest(run.dimension, all);
    String name = StoreReader.digest(manifest) + ".json";
    write(paths.manifests(), name, manifest);

    String journal = paths.journal(run.requestDigest);
    try {
      Files.deleteIfExists(site.resolve(journal));
    } catch (IOException e) {
      throw new EngineIoException(journal, "removing the file", e);
    }

    return new Outcome.Done<>(
        SnapshotStore.fetched(
            paths.manifests() + "/" + name, all.stream().map(Held::tile).toList()));
  }

  /// The manifest of tiles in key order: their shared header, and the least tick of them all.
  private static byte[] manifest(String dimension, List<Held> tiles) {
    StoredSnapshot first = tiles.getFirst().tile();
    long tick = tiles.stream().mapToLong(held -> held.tile().tick()).min().orElseThrow();
    List<JsonValue> listed =
        tiles.stream()
            .<JsonValue>map(held ->
                new JsonObject(
                    Map.of(
                        "box",
                        RegionTiles.box(held.box()),
                        "digest",
                        new JsonString(held.digest()))))
            .toList();

    return CanonicalJson.write(
        new JsonObject(
            Map.of(
                "dimension", new JsonString(dimension),
                "height", new JsonInteger(first.height()),
                "min_y", new JsonInteger(first.minY()),
                "tick", new JsonInteger(tick),
                "tiles", new JsonArray(listed))));
  }

  /// Writes a file of the store whole, to a temporary name and then moved into place.
  private void write(String directory, String name, byte[] bytes) throws EngineIoException {
    try {
      org.assemblyengine.engine.layout.WorldView.checkManagedParent(site, site.resolve(directory));
      Path made = Files.createDirectories(site.resolve(directory));
      SnapshotStore.writeWhole(made, name, bytes);
    } catch (IOException e) {
      throw new EngineIoException(directory + "/" + name, "writing the file", e);
    }
  }

  private static Outcome<FetchedSnapshot> refusal(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }
}
