package org.assemblyengine.engine.store;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.plan.element.DataFingerprints;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Reads a stored file by its kind, name and bytes, and refuses it exactly when the bytes are not
/// canonical JSON, the name is not the digest of the bytes, the value does not match the schema of
/// its kind, or a snapshot's chunks break the chunk rules. So a reader checks the name against the
/// bytes and never trusts a file whose bytes changed after it was stored. It is the step that
/// stands between the stored copies and every command that reads them, which contact no server.
public final class StoreReader {
  private StoreReader() {}

  /// A file that is canonical JSON and named by its digest.
  private record Opened(JsonValue value, String digest) {}

  /// A stored snapshot's digest and what it holds.
  private record Decoded(String digest, StoredSnapshot snapshot) {}

  /// The digest of a stored file's bytes: the 64 hexadecimal digits that follow `sha256:` in their
  /// fingerprint.
  public static String digest(byte[] bytes) {
    return DataFingerprints.of(bytes).digits();
  }

  /// Reads a file of a kind, given the name it has in the kind's directory.
  public static Reading<String> read(StoredKind kind, String fileName, byte[] bytes) {
    return switch (kind) {
      case SNAPSHOT -> readSnapshot(fileName, bytes).map(SnapshotLoad::digest);
      case REGISTRY ->
          parse(
              kind,
              fileName,
              bytes,
              (opened, root) -> {
                RegistryFile.read(root);
                return opened.digest();
              });
    };
  }

  /// Checks the stored-file rules before the protocol model checks the registry's state rules. A
  /// refusal names the file as the caller selected it.
  public static Outcome<Registry> readRegistry(StoredFile file, String selector) {
    var kind = StoredKind.REGISTRY;
    if (read(kind, file.fileName(), file.bytes()) instanceof Reading.Refused<String> refused) {
      return new Outcome.Refused<>(
          List.of(StoredFindings.refused(kind, file, selector, refused.refusal())));
    }

    return switch (Registry.read(file.bytes())) {
      case Parsed.Accepted<Registry> accepted -> new Outcome.Done<>(accepted.value());
      case Parsed.Invalid<Registry> _ ->
          new Outcome.Refused<>(List.of(StoredFindings.invalidMembers(kind, file, selector)));
    };
  }

  /// Reads a stored snapshot, given the name it has in its directory, and returns what it holds.
  public static Reading<SnapshotLoad> readSnapshot(String fileName, byte[] bytes) {
    return readSnapshot(fileName, bytes, LoadCheckpoint.NONE);
  }

  /// Retains the checked bytes only if the load is still active after decoding.
  static <E extends Exception> Reading<SnapshotLoad> readSnapshot(
      String fileName, byte[] bytes, LoadCheckpoint<E> checkpoint) throws E {
    return readSnapshot(StorePaths.SITE, fileName, bytes, checkpoint);
  }

  /// Captures the selected file under its actual store namespace.
  static <E extends Exception> Reading<SnapshotLoad> readSnapshot(
      StorePaths paths, String fileName, byte[] bytes, LoadCheckpoint<E> checkpoint) throws E {
    Reading<Decoded> reading = decode(fileName, bytes);
    checkpoint.check();
    return switch (reading) {
      case Reading.Refused<Decoded>(var refusal) -> new Reading.Refused<>(refusal);
      case Reading.Accepted<Decoded>(var decoded) -> {
        String path = paths.snapshot(decoded.digest());
        yield new Reading.Accepted<>(
            SnapshotLoad.capture(
                path, decoded.digest(), decoded.snapshot(), Map.of(path, bytes), checkpoint));
      }
    };
  }

  /// Reads a stored snapshot as a tile of a manifest, by the same rules as [#readSnapshot].
  static Reading<StoredSnapshot> readTile(String fileName, byte[] bytes) {
    return decode(fileName, bytes).map(Decoded::snapshot);
  }

  /// Reads a stored snapshot whose opening brace is the stream's current token, within the bytes
  /// the stream reads, by the rules of [#readSnapshot]: a recipe that holds its snapshot's tiles
  /// reads them this way. It gives nothing when the value breaks one of those rules, and the stream
  /// is then at no particular token. A snapshot already decoded from the same bytes while snapshots
  /// are shared is the one given.
  ///
  /// @throws CanonicalStream.NotCanonical when the bytes read are not canonical JSON
  public static Optional<StoredSnapshot> readSnapshot(byte[] bytes, CanonicalStream stream)
      throws CanonicalStream.NotCanonical {
    int start = stream.offset() - 1;
    Optional<StoredSnapshot> read = SnapshotStream.read(stream);
    if (read.isEmpty()) {
      return read;
    }

    // A canonical value's own bytes are its canonical form, and so the file it would be stored as.
    String digest = digest(Arrays.copyOfRange(bytes, start, stream.offset()));
    return Optional.of(DecodedSnapshots.share(digest, read.orElseThrow()));
  }

  /// Decodes a stored snapshot without a tree of its run numbers, or gives the one decoded earlier
  /// from the same bytes while snapshots are shared. Bytes that break a rule, or that the stream
  /// reader does not take, are read as a tree, which names the first rule broken.
  private static Reading<Decoded> decode(String fileName, byte[] bytes) {
    String digest = digest(bytes);
    if (fileName.equals(StoredKind.SNAPSHOT.fileName(digest))) {
      Optional<StoredSnapshot> read =
          DecodedSnapshots.kept(digest).or(() -> SnapshotStream.read(bytes));
      if (read.isPresent()) {
        return new Reading.Accepted<>(
            new Decoded(digest, DecodedSnapshots.share(digest, read.orElseThrow())));
      }
    }

    return parse(
            StoredKind.SNAPSHOT,
            fileName,
            bytes,
            (opened, root) -> new Decoded(opened.digest(), SnapshotFile.read(root)))
        .map(read ->
            new Decoded(read.digest(), DecodedSnapshots.share(read.digest(), read.snapshot())));
  }

  /// Reads a frame of a stream, the bytes of one line without its line feed, by the rules of a
  /// stored snapshot and the rules a frame adds: `biomes` on each `ok` chunk. A frame is stored
  /// under the digest of these bytes, so there is no name to check.
  static Reading<StoredSnapshot> readFrame(byte[] bytes) {
    try {
      JsonValue value =
          switch (CanonicalJson.read(bytes)) {
            case ReadResult.Refused refused ->
                throw new Abort(refusal(Cause.NOT_CANONICAL, refused.reason()));
            case ReadResult.Accepted accepted -> accepted.value();
          };
      Tree root = Tree.of(value, Cause.INVALID_MEMBERS, "");
      return new Reading.Accepted<>(SnapshotFile.readFrame(root));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Opens the bytes, checks the value against the schema of the kind by what `accept` reads from
  /// it, and gives what `accept` returns, or the refusal of the first rule broken.
  private static <T> Reading<T> parse(
      StoredKind kind, String fileName, byte[] bytes, BiFunction<Opened, Tree, T> accept) {
    try {
      Opened opened = open(kind, fileName, bytes);
      Tree root = Tree.of(opened.value(), Cause.INVALID_MEMBERS, "");
      return new Reading.Accepted<>(accept.apply(opened, root));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Reads the bytes as canonical JSON, then checks the name against them.
  private static Opened open(StoredKind kind, String fileName, byte[] bytes) {
    return switch (CanonicalJson.read(bytes)) {
      case ReadResult.Refused refused ->
          throw new Abort(refusal(Cause.NOT_CANONICAL, refused.reason()));
      case ReadResult.Accepted accepted -> {
        String digest = digest(bytes);
        if (fileName.equals(kind.fileName(digest))) {
          yield new Opened(accepted.value(), digest);
        }

        String reason = "the name must be " + kind.fileName(digest) + ", the digest of its bytes";
        throw new Abort(refusal(Cause.MISNAMED, reason));
      }
    };
  }

  private static Refusal refusal(Cause cause, String reason) {
    return new Refusal(cause, reason);
  }
}
