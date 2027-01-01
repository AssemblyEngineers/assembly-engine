package org.assemblyengine.sync.core;

import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.StreamEnd;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The lines of the answer to a snapshot stream: one snapshot for each box, in the order the
/// request lists them, and then the end frame that says how it went.
///
/// A box is read only when the line before it has been taken, so the stream holds one snapshot at a
/// time however many boxes there are. A failure after the answer began cannot change its status, so
/// it ends the stream with an end frame that names it.
final class SnapshotStream implements FrameSource {
  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final String STOPPED = "The server began to stop before the last box was read.";

  private final GameAccess game;
  private final Info.Dimension dimension;
  private final List<Snapshot.Area> boxes;
  private final BooleanSupplier stopping;
  private final StreamTrace trace;
  private int frames;
  private boolean ended;

  /// A stream over the boxes of a dimension the server has, which ends in a `stopped` frame once
  /// the server begins to stop.
  SnapshotStream(
      GameAccess game,
      Info.Dimension dimension,
      List<Snapshot.Area> boxes,
      BooleanSupplier stopping,
      StreamTrace trace) {
    this.game = game;
    this.dimension = dimension;
    this.boxes = boxes;
    this.stopping = stopping;
    this.trace = trace;
  }

  @Override
  public Optional<Line> next() {
    if (ended) {
      return Optional.empty();
    }
    if (frames == boxes.size()) {
      return Optional.of(end(new StreamEnd.Complete(frames), "end complete"));
    }
    if (stopping.getAsBoolean()) {
      return Optional.of(end(stopped(), "end failed"));
    }

    trace.step("read " + (frames + 1));
    try {
      Snapshot snapshot = new SnapshotReader(game).read(dimension, boxes.get(frames));
      frames++;
      return Optional.of(new Line(text(snapshot.toBytes()), "write " + frames));
    } catch (IllegalArgumentException | IllegalStateException | UncheckedIOException e) {
      LOG.error("A box of a stream could not be read", e);
      // A server that is stopping fails the tasks it can no longer run, which is the stop and
      // not a broken invariant.
      StreamEnd failed = stopping.getAsBoolean() ? stopped() : fault(e);
      return Optional.of(end(failed, "end failed"));
    }
  }

  /// The end frame, after which there is nothing more to give.
  private Line end(StreamEnd frame, String written) {
    ended = true;
    return new Line(text(frame.toBytes()), written);
  }

  private StreamEnd stopped() {
    return StreamEnd.stopped(frames, STOPPED);
  }

  /// A fault names the box whose read broke it, which is the one after the frames given.
  private StreamEnd fault(RuntimeException cause) {
    return StreamEnd.fault(frames, Refusals.faultMessage(String.valueOf(cause.getMessage())));
  }

  /// A line: the canonical bytes and the line feed after them.
  private static String text(byte[] canonicalJson) {
    return new String(canonicalJson, StandardCharsets.UTF_8) + "\n";
  }
}
