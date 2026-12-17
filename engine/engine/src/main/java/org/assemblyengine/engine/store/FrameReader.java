package org.assemblyengine.engine.store;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.sync.SyncStream;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.StreamEnd;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Reads the lines of a snapshot stream in turn, and stops at the first that breaks a rule, keeping
/// the frames before it. A data frame is judged by its canonical form, its schema, its chunks and
/// biomes, the rule of the fetch that asked for it, and its place among the boxes asked, in that
/// order; an end frame by its schema, its count of frames, a complete outcome before every box has
/// a frame, its failure, and the bytes after it. A line that breaks several rules gets the finding
/// of the first.
final class FrameReader {
  /// What the fetch that reads the stream adds to the rules of the stream.
  interface Frames {
    /// The cause of the finding for a frame that passed the rules of the stream but breaks a rule
    /// of the fetch, or nothing.
    Optional<Cause> refuses(StoredSnapshot frame);

    /// Takes a frame that passed every rule, as the bytes of its line without the line feed.
    void accept(StoredSnapshot frame, byte[] bytes) throws EngineIoException;
  }

  private final String dimension;
  private final List<Snapshot.Area> asked;
  private final Frames frames;
  // How many data frames the reader has accepted.
  private int taken;

  /// A reader of the stream that answers the boxes asked, in the dimension, handing each accepted
  /// frame to `frames`.
  FrameReader(String dimension, List<Snapshot.Area> asked, Frames frames) {
    this.dimension = dimension;
    this.asked = List.copyOf(asked);
    this.frames = frames;
  }

  /// Reads the lines of the stream until the end frame or the first line that breaks a rule, and
  /// gives the finding of that line, or nothing when the stream ended as it should.
  Optional<Finding> read(SyncStream stream) throws EngineIoException, InterruptedException {
    while (true) {
      if (!(stream.next() instanceof SyncStream.Line line)) {
        return Optional.of(streamed(Cause.UNFINISHED));
      }

      if (!(CanonicalJson.read(line.bytes()) instanceof ReadResult.Accepted json)) {
        return Optional.of(answered(Cause.NOT_CANONICAL));
      }

      if (json.value() instanceof JsonObject object && object.members().containsKey("end")) {
        return ending(line.bytes(), stream);
      }

      Optional<Finding> refused = frame(line.bytes());
      if (refused.isPresent()) {
        return refused;
      }
    }
  }

  /// Judges an end frame, which is the last line. The stream ended as it should when every frame is
  /// counted and the body closes after the end frame.
  private Optional<Finding> ending(byte[] bytes, SyncStream stream) throws InterruptedException {
    if (!(StreamEnd.read(bytes) instanceof Parsed.Accepted<StreamEnd> parsed)) {
      return Optional.of(answered(Cause.INVALID_MEMBERS));
    }

    StreamEnd end = parsed.value();
    boolean early = end instanceof StreamEnd.Complete && taken < asked.size();
    if (end.frames() != taken || early) {
      return Optional.of(streamed(Cause.MISCOUNTED));
    }

    if (end instanceof StreamEnd.Failed failed) {
      boolean stopped = failed.failure().code() == StreamEnd.Code.STOPPED;
      return Optional.of(streamed(stopped ? Cause.STOPPED : Cause.FAULT));
    }

    // A connection that resets after the end frame has delivered no byte after it, but bytes with
    // no line feed after it are trailing, whether the body then ends, breaks or stays open.
    SyncStream.Next after = stream.next();
    boolean closed = after == SyncStream.End.CLOSED || after == SyncStream.End.BROKEN;
    return closed ? Optional.empty() : Optional.of(streamed(Cause.TRAILING));
  }

  /// Judges a data frame, and hands it over when it passes every rule.
  private Optional<Finding> frame(byte[] bytes) throws EngineIoException {
    return switch (StoreReader.readFrame(bytes)) {
      case Reading.Refused<StoredSnapshot> refused ->
          Optional.of(answered(refused.refusal().cause()));
      case Reading.Accepted<StoredSnapshot> read -> place(read.value(), bytes);
    };
  }

  /// Judges a frame whose schema and chunks passed: by the rule of the fetch, then by its place
  /// among the boxes asked.
  private Optional<Finding> place(StoredSnapshot frame, byte[] bytes) throws EngineIoException {
    Optional<Cause> refused = frames.refuses(frame);
    if (refused.isPresent()) {
      return Optional.of(answered(refused.get()));
    }

    boolean next =
        taken < asked.size()
            && frame.dimension().equals(dimension)
            && frame.box().equals(asked.get(taken));
    if (!next) {
      return Optional.of(streamed(Cause.MISORDERED));
    }

    frames.accept(frame, bytes);
    taken += 1;
    return Optional.empty();
  }

  private static Finding streamed(Cause cause) {
    return new Finding.Plain(Code.SYNC_STREAM, cause, Place.NONE);
  }

  private static Finding answered(Cause cause) {
    return new Finding.Plain(Code.SYNC_ANSWER, cause, Place.NONE);
  }
}
