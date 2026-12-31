package org.assemblyengine.engine.store;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.assemblyengine.world.snapshot.TiledSnapshot;

/// Reads a manifest of `.ae/manifests/` and every tile it lists, and refuses it with the first
/// cause that holds, in this order: its name is not its digest, it is not canonical JSON, it does
/// not match its schema, its tiles are out of key order or one repeats the box before it, two tiles
/// share a chunk, and then for each tile in the manifest's order, no file of `.ae/snapshots/` has
/// its digest, the stored snapshot reader refuses that file, or the file's dimension, `min_y`,
/// height or box is not the manifest's; and last, its tick is not the least of its tiles'. Every
/// tile is read in full here, before any compile reads a cell, because the view a compile reads
/// through cannot refuse once a rule has begun.
public final class ManifestFile {
  static final String DIRECTORY = StorePaths.SITE.manifests();

  /// The directory manifests are written directly in, relative to the site directory.

  private static final String EXTENSION = ".json";

  private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
  private static final List<String> MEMBERS =
      List.of("dimension", "height", "min_y", "tick", "tiles");
  private static final List<String> TILE_MEMBERS = List.of("box", "digest");
  private static final int HEIGHT_STEP = 16;

  private ManifestFile() {}

  /// A tile as the manifest lists it: the box that is its key and its stored snapshot's digest.
  private record Listed(Snapshot.Area box, String digest) {}

  /// A manifest whose members its schema accepts.
  private record Manifest(
      String dimension, long tick, long minY, long height, List<Listed> tiles) {}

  /// Validates the manifest before asking the reader for its tiles. Findings name the manifest
  /// using the original selector.
  static <E extends Exception> Outcome<SnapshotLoad> load(
      StorePaths paths,
      String fileName,
      byte[] bytes,
      String name,
      TileReader reader,
      LoadCheckpoint<E> checkpoint)
      throws EngineIoException, E {
    String path = paths.manifests() + "/" + fileName;
    Outcome<Manifest> header = head(path, fileName, bytes, name);
    checkpoint.check();
    return switch (header) {
      case Outcome.Refused<Manifest> refused -> refused.refusedAs();
      case Outcome.Done<Manifest>(var manifest) -> {
        Optional<Cause> listing = listing(manifest.tiles(), checkpoint);
        if (listing.isPresent()) {
          yield refused(listing.orElseThrow(), path, name);
        }

        yield tiles(
            paths,
            manifest,
            new Named(path, StoreReader.digest(bytes), name),
            bytes,
            reader,
            checkpoint);
      }
    };
  }

  /// Reads a manifest and its exact retained tiles without consulting the site.
  static Outcome<SnapshotLoad> restore(
      StorePaths paths, String fileName, Map<String, byte[]> captured) throws EngineIoException {
    String path = paths.manifests() + "/" + fileName;
    byte[] bytes = captured.get(path);
    if (bytes == null) return refused(Cause.MISSING_TILE, path, fileName);
    Outcome<SnapshotLoad> loaded =
        load(
            paths,
            fileName,
            bytes,
            fileName,
            tile -> Optional.ofNullable(captured.get(tile)),
            LoadCheckpoint.NONE);
    // The reader already validated the bytes, so only the set of paths needs comparing.
    if (loaded instanceof Outcome.Done<SnapshotLoad>(var result)
        && !Set.copyOf(result.files()).equals(captured.keySet())) {
      return refused(Cause.TILE_REFUSED, path, fileName);
    }
    return loaded;
  }

  /// Reads the manifest as far as its members and gives the digests of the tiles it lists, in the
  /// order it lists them, or refuses it with the first of the causes `misnamed`, `not_canonical`
  /// and `invalid_members` that holds. It reads no tile, and does not judge the order of the list.
  public static Outcome<List<String>> tileDigests(
      StorePaths paths, String fileName, byte[] bytes, String name) {
    return switch (head(paths.manifests() + "/" + fileName, fileName, bytes, name)) {
      case Outcome.Refused<Manifest> refused -> refused.refusedAs();
      case Outcome.Done<Manifest>(var manifest) ->
          new Outcome.Done<>(manifest.tiles().stream().map(Listed::digest).toList());
    };
  }

  /// The first three rows of the causes: the name, the canonical form and the members.
  private static Outcome<Manifest> head(String path, String fileName, byte[] bytes, String name) {
    if (!fileName.equals(StoreReader.digest(bytes) + EXTENSION)) {
      return refused(Cause.MISNAMED, path, name);
    }

    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)) {
      return refused(Cause.NOT_CANONICAL, path, name);
    }

    Optional<Manifest> read = members(accepted.value());
    if (read.isEmpty()) {
      return refused(Cause.INVALID_MEMBERS, path, name);
    }
    return new Outcome.Done<>(read.orElseThrow());
  }

  /// The manifest's path, digest and the name its findings give it.
  private record Named(String path, String digest, String name) {}

  /// Reads the members the schema gives a manifest, or nothing when it does not match.
  private static Optional<Manifest> members(JsonValue value) {
    try {
      Tree root = Tree.of(value, Cause.INVALID_MEMBERS, "");
      root.object(MEMBERS, List.of());
      String dimension = root.member("dimension").resourceId();
      long tick = root.member("tick").integerBetween(0, Long.MAX_VALUE);
      long minY = root.member("min_y").integer();
      long height = height(root.member("height"));

      List<Listed> tiles = root.member("tiles").array(1).stream().map(ManifestFile::tile).toList();
      return Optional.of(new Manifest(dimension, tick, minY, height, tiles));
    } catch (Abort refused) {
      return Optional.empty();
    }
  }

  /// A height of at least 16 layers that is a multiple of 16.
  private static long height(Tree node) {
    long height = node.integer();
    if (!(height >= HEIGHT_STEP && height % HEIGHT_STEP == 0)) {
      throw node.mismatch("must be a multiple of 16, at least 16");
    }
    return height;
  }

  /// One tile of the list: its box and its digest.
  private static Listed tile(Tree tile) {
    tile.object(TILE_MEMBERS, List.of());
    Snapshot.Area box = SnapshotFile.area(tile.member("box"));
    String digest = tile.member("digest").string(DIGEST, "must be 64 lowercase hexadecimal digits");

    return new Listed(box, digest);
  }

  /// The first rule of the list the tiles break: a tile with a lower key than the tile before it or
  /// the same box, and then two tiles that share a chunk. Every pair is compared, the earlier tile
  /// first, so an overlap is found whichever tiles stand between the two, and two different boxes
  /// with one key are an overlap and not out of order.
  private static <E extends Exception> Optional<Cause> listing(
      List<Listed> tiles, LoadCheckpoint<E> checkpoint) throws E {
    for (int i = 1; i < tiles.size(); i++) {
      checkpoint.check();
      Snapshot.Area before = tiles.get(i - 1).box();
      Snapshot.Area box = tiles.get(i).box();
      if (keyOrder(box, before) < 0 || box.equals(before)) {
        return Optional.of(Cause.UNORDERED);
      }
    }

    for (int i = 0; i < tiles.size(); i++) {
      checkpoint.check();
      for (int j = i + 1; j < tiles.size(); j++) {
        if (shareAChunk(tiles.get(i).box(), tiles.get(j).box())) {
          return Optional.of(Cause.OVERLAP);
        }
      }
    }
    return Optional.empty();
  }

  /// Compares two boxes by their keys: ascending cz, then ascending cx.
  private static int keyOrder(Snapshot.Area a, Snapshot.Area b) {
    int byZ = Integer.compare(a.cz(), b.cz());
    return byZ != 0 ? byZ : Integer.compare(a.cx(), b.cx());
  }

  private static boolean shareAChunk(Snapshot.Area a, Snapshot.Area b) {
    return overlaps(a.cx(), a.countX(), b.cx(), b.countX())
        && overlaps(a.cz(), a.countZ(), b.cz(), b.countZ());
  }

  private static boolean overlaps(long first, long count, long otherFirst, long otherCount) {
    return first < otherFirst + otherCount && otherFirst < first + count;
  }

  /// Reads each tile in the manifest's order, all three of its checks before the next tile, and
  /// then the manifest's tick against the least of theirs.
  private static <E extends Exception> Outcome<SnapshotLoad> tiles(
      StorePaths paths,
      Manifest manifest,
      Named named,
      byte[] bytes,
      TileReader reader,
      LoadCheckpoint<E> checkpoint)
      throws EngineIoException, E {
    var read = new ArrayList<StoredSnapshot>();
    var files = new LinkedHashMap<String, byte[]>();
    files.put(named.path(), bytes);
    for (Listed tile : manifest.tiles()) {
      checkpoint.check();
      String path = paths.snapshot(tile.digest());
      Optional<byte[]> retained = reader.read(path);
      checkpoint.check();
      if (retained.isEmpty()) {
        return refused(Cause.MISSING_TILE, path, named.name());
      }

      byte[] tileBytes = retained.orElseThrow();
      Reading<StoredSnapshot> reading =
          StoreReader.readTile(StoredKind.SNAPSHOT.fileName(tile.digest()), tileBytes);
      checkpoint.check();
      if (!(reading instanceof Reading.Accepted<StoredSnapshot>(var snapshot))) {
        return refused(Cause.TILE_REFUSED, path, named.name());
      }
      if (!fits(manifest, tile, snapshot)) {
        return refused(Cause.TILE_DIFFERS, path, named.name());
      }
      read.add(snapshot);
      files.put(path, tileBytes);
    }

    long least = read.stream().mapToLong(StoredSnapshot::tick).min().orElseThrow();
    if (least != manifest.tick()) {
      return refused(Cause.WRONG_TICK, named.path(), named.name());
    }

    var tiled =
        new TiledSnapshot(
            manifest.dimension(), manifest.tick(), manifest.minY(), manifest.height(), read);
    return new Outcome.Done<>(
        SnapshotLoad.capture(named.path(), named.digest(), tiled, files, checkpoint));
  }

  /// Reads one named tile, or reports that it is absent.
  @FunctionalInterface
  interface TileReader {
    /// Reads the named tile when it is present.
    Optional<byte[]> read(String path) throws EngineIoException;
  }

  /// Whether a tile's file has the manifest's header and the box the manifest lists it under.
  private static boolean fits(Manifest manifest, Listed tile, StoredSnapshot snapshot) {
    return snapshot.dimension().equals(manifest.dimension())
        && snapshot.minY() == manifest.minY()
        && snapshot.height() == manifest.height()
        && snapshot.box().equals(tile.box());
  }

  private static <T> Outcome<T> refused(Cause cause, String path, String name) {
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.MANIFEST, cause, new Place.WholeFile(path), name)));
  }
}
