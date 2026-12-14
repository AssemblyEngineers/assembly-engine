package org.assemblyengine.engine.store;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.schema.Contents;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Reads a stored snapshot straight from its canonical bytes, a token at a time, so that the run
/// numbers of a large snapshot, millions of them, go into primitive arrays and no tree holds a
/// value for each. Every member other than the run numbers is small and is read by the same schema
/// steps [SnapshotFile] uses, and the chunks are checked by its chunk rules, so it accepts only
/// what [SnapshotFile] accepts and gives the same snapshot. Bytes that break a rule give nothing,
/// and [SnapshotFile] then reads them to name the rule broken first.
final class SnapshotStream {
  private static final Set<String> HEADER = Set.of("box", "dimension", "height", "min_y", "tick");
  private static final Set<String> CHUNK = Set.of("chunk", "palette", "status");
  private static final int FIRST_NUMBERS = 64;
  // A run is a palette index and a count, so the least runs member holds one pair.
  private static final int LEAST_NUMBERS = 2;
  private static final int LEAST_ENTRIES = 1;
  private static final int START = 0;

  private SnapshotStream() {}

  /// Bytes that do not take the shape of a snapshot this reader accepts.
  private static final class Unaccepted extends Exception {
    private static final long serialVersionUID = 1L;

    Unaccepted() {
      super("left to the schema reader");
    }
  }

  /// The members of one chunk as read: its small members as values, and its run numbers and biomes,
  /// which are read apart from them.
  private record Members(
      Map<String, JsonValue> values,
      Optional<LongBuffer> runs,
      Optional<SnapshotFile.RawBiomes> biomes) {
    /// A small member, when the chunk holds it.
    Optional<JsonValue> value(String name) {
      return Optional.ofNullable(values.get(name));
    }
  }

  /// The snapshot that is the whole of these bytes, or nothing when they are not canonical JSON or
  /// the snapshot breaks a rule.
  static Optional<StoredSnapshot> read(byte[] bytes) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      if (stream.next() != Token.START_OBJECT) {
        return Optional.empty();
      }

      Optional<StoredSnapshot> read = read(stream);
      return read.isPresent() && stream.next() == Token.END ? read : Optional.empty();
    } catch (CanonicalStream.NotCanonical _) {
      // The tree reader refuses the same bytes and gives the reason.
      return Optional.empty();
    }
  }

  /// The snapshot whose opening brace is the stream's current token, read through its closing
  /// brace, or nothing when the snapshot breaks a rule. After nothing, the stream is at no
  /// particular token and the caller reads no further.
  ///
  /// @throws CanonicalStream.NotCanonical when the bytes read are not canonical JSON
  static Optional<StoredSnapshot> read(CanonicalStream stream) throws CanonicalStream.NotCanonical {
    try {
      return Optional.of(snapshot(stream));
    } catch (Unaccepted | Abort | IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  /// Reads the members, then the header by the schema's steps, then checks the chunks.
  private static StoredSnapshot snapshot(CanonicalStream stream)
      throws CanonicalStream.NotCanonical, Unaccepted {
    var header = new LinkedHashMap<String, JsonValue>();
    List<SnapshotFile.Chunk> chunks = List.of();
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String key = stream.string();
      Token value = stream.next();
      if (key.equals("chunks") && value == Token.START_ARRAY) {
        chunks = chunks(stream);
      } else if (HEADER.contains(key)) {
        header.put(key, stream.value());
      } else {
        throw new Unaccepted();
      }
    }

    // Every member is present once and the chunks are at least one, as the schema requires.
    if (header.size() != HEADER.size() || chunks.isEmpty()) throw new Unaccepted();
    var read = SnapshotFile.header(tree(new JsonObject(header)));
    return SnapshotFile.checked(read, chunks);
  }

  /// Reads the chunks in their order, after the opening bracket.
  private static List<SnapshotFile.Chunk> chunks(CanonicalStream stream)
      throws CanonicalStream.NotCanonical, Unaccepted {
    var chunks = new ArrayList<SnapshotFile.Chunk>();
    for (Token token = stream.next(); token != Token.END_ARRAY; token = stream.next()) {
      if (token != Token.START_OBJECT) throw new Unaccepted();
      chunks.add(chunk(stream));
    }
    return chunks;
  }

  /// Reads one chunk after its opening brace and applies the schema of its status.
  private static SnapshotFile.Chunk chunk(CanonicalStream stream)
      throws CanonicalStream.NotCanonical, Unaccepted {
    Members members = members(stream);
    Optional<JsonValue> chunk = members.value("chunk");
    Optional<JsonValue> status = members.value("status");
    if (chunk.isEmpty() || status.isEmpty()) throw new Unaccepted();

    ChunkPos pos = SnapshotFile.chunkPos(tree(chunk.orElseThrow()));
    return switch (SnapshotFile.status(tree(status.orElseThrow()))) {
      case OK -> present(pos, members);
      case UNGENERATED -> missing(pos, members, ChunkStatus.UNGENERATED);
      case UNREADABLE -> missing(pos, members, ChunkStatus.UNREADABLE);
      case UNSAFE -> missing(pos, members, ChunkStatus.UNSAFE);
    };
  }

  /// Reads the members of a chunk: the run numbers into arrays and the rest as values.
  private static Members members(CanonicalStream stream)
      throws CanonicalStream.NotCanonical, Unaccepted {
    var values = new LinkedHashMap<String, JsonValue>();
    Optional<LongBuffer> runs = Optional.empty();
    Optional<SnapshotFile.RawBiomes> biomes = Optional.empty();
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String key = stream.string();
      Token value = stream.next();
      switch (key) {
        case "runs" -> runs = Optional.of(numbers(stream, value));
        case "biomes" -> biomes = Optional.of(biomes(stream, value));
        default -> {
          if (!CHUNK.contains(key)) throw new Unaccepted();
          values.put(key, stream.value());
        }
      }
    }
    return new Members(values, runs, biomes);
  }

  /// An `ok` chunk, which holds its palette and runs.
  private static SnapshotFile.Chunk present(ChunkPos pos, Members members) throws Unaccepted {
    Optional<JsonValue> listed = members.value("palette");
    if (listed.isEmpty() || members.runs().isEmpty()) throw new Unaccepted();

    List<Content> palette =
        tree(listed.orElseThrow()).array(LEAST_ENTRIES).stream().map(Contents::read).toList();
    return new SnapshotFile.Present(pos, palette, members.runs().orElseThrow(), members.biomes());
  }

  /// A chunk whose cells are unknown, which holds no palette, runs or biomes.
  private static SnapshotFile.Chunk missing(ChunkPos pos, Members members, ChunkStatus status)
      throws Unaccepted {
    if (members.value("palette").isPresent()
        || members.runs().isPresent()
        || members.biomes().isPresent()) throw new Unaccepted();
    return new SnapshotFile.Missing(pos, status);
  }

  /// Reads the biomes of a chunk, whose opening brace is the value token: a palette of ids and the
  /// run numbers.
  private static SnapshotFile.RawBiomes biomes(CanonicalStream stream, Token value)
      throws CanonicalStream.NotCanonical, Unaccepted {
    if (value != Token.START_OBJECT) throw new Unaccepted();
    Optional<JsonValue> palette = Optional.empty();
    Optional<LongBuffer> runs = Optional.empty();
    for (Token token = stream.next(); token != Token.END_OBJECT; token = stream.next()) {
      String key = stream.string();
      Token member = stream.next();
      switch (key) {
        case "palette" -> palette = Optional.of(stream.value());
        case "runs" -> runs = Optional.of(numbers(stream, member));
        default -> throw new Unaccepted();
      }
    }

    if (palette.isEmpty() || runs.isEmpty()) throw new Unaccepted();
    List<String> ids =
        tree(palette.orElseThrow()).array(LEAST_ENTRIES).stream().map(Tree::resourceId).toList();
    return new SnapshotFile.RawBiomes(ids, runs.orElseThrow());
  }

  /// Reads an array of run numbers, whose opening bracket is the value token, into a primitive
  /// array: at least one pair, and no number below zero.
  private static LongBuffer numbers(CanonicalStream stream, Token value)
      throws CanonicalStream.NotCanonical, Unaccepted {
    if (value != Token.START_ARRAY) throw new Unaccepted();
    long[] numbers = new long[FIRST_NUMBERS];
    int count = 0;
    for (Token token = stream.next(); token != Token.END_ARRAY; token = stream.next()) {
      if (token != Token.INTEGER || stream.integer() < 0) throw new Unaccepted();
      if (count == numbers.length) {
        numbers = Arrays.copyOf(numbers, 2 * count);
      }
      numbers[count++] = stream.integer();
    }

    if (count < LEAST_NUMBERS) throw new Unaccepted();
    return LongBuffer.wrap(numbers, START, count);
  }

  /// A small member as the schema steps read it. Only acceptance is decided here, so the place a
  /// refusal would name does not matter.
  private static Tree tree(JsonValue value) {
    return Tree.of(value, Cause.INVALID_MEMBERS, "");
  }
}
