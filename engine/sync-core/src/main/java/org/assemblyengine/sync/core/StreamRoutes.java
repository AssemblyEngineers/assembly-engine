package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotStreamRequest;

/// The snapshot stream route, `POST /v1/snapshot/stream`: a list of boxes of one dimension,
/// answered by one snapshot for each as a stream of lines.
///
/// The whole request is checked before the answer begins, because an answer that has begun is a 200
/// and cannot become a refusal. The checks are made in this order, and the first that applies is
/// the answer: the size of the body, the body as canonical JSON, the request against its schema,
/// the boxes over the limit of a snapshot, the boxes that reach past the largest chunk coordinate,
/// and the dimension.
final class StreamRoutes {
  private static final int MAX_CHUNKS = 2112;

  private final GameAccess game;
  private final BooleanSupplier stopping;
  private final StreamTrace trace;

  /// Serves the boxes of a game, ending a stream with a `stopped` frame once `stopping` is true.
  StreamRoutes(GameAccess game, BooleanSupplier stopping, StreamTrace trace) {
    this.game = game;
    this.stopping = stopping;
    this.trace = trace;
  }

  /// Answers a request for a stream.
  Reply stream(Request request, Query query) {
    if (request.body().remaining() > TransactionRoutes.MAX_BODY_BYTES) {
      return Refusals.of(RefusalCode.BODY_TOO_LARGE, "The body is larger than 64 MiB.");
    }

    Parsed<SnapshotStreamRequest> parsed = SnapshotStreamRequest.read(request.bodyBytes());
    if (parsed instanceof Parsed.Invalid<SnapshotStreamRequest> invalid) {
      Refusal refusal = invalid.refusal();
      return Refusals.of(refusal.code(), refusal.message(), refusal.places());
    }

    Optional<Reply> mismatch = query.mismatch(Map.of());
    if (mismatch.isPresent()) {
      return mismatch.get();
    }

    SnapshotStreamRequest valid = ((Parsed.Accepted<SnapshotStreamRequest>) parsed).value();
    return refusal(valid).orElseGet(() -> streamOf(valid));
  }

  /// The refusal of a request that cannot be answered with a stream, if there is one.
  private Optional<Reply> refusal(SnapshotStreamRequest request) {
    List<Place> tooMany = new ArrayList<>();
    List<Place> beyond = new ArrayList<>();
    for (int i = 0; i < request.boxes().size(); i++) {
      Snapshot.Area box = request.boxes().get(i);
      if ((long) box.countX() * box.countZ() > MAX_CHUNKS) {
        tooMany.add(new Place.Member("/boxes/" + i));
      }
      if ((long) box.cx() + box.countX() - 1 > SnapshotReader.MAX_COORDINATE) {
        beyond.add(new Place.Member("/boxes/" + i + "/count_x"));
      }
      if ((long) box.cz() + box.countZ() - 1 > SnapshotReader.MAX_COORDINATE) {
        beyond.add(new Place.Member("/boxes/" + i + "/count_z"));
      }
    }

    if (!tooMany.isEmpty()) {
      return Optional.of(
          Refusals.of(
              RefusalCode.TOO_MANY_CHUNKS,
              "A box holds more than " + MAX_CHUNKS + " chunks.",
              tooMany));
    }
    if (!beyond.isEmpty()) {
      // A snapshot lists its chunks by their coordinates, so a box past the largest cannot be
      // named, as in the snapshot route.
      return Optional.of(
          Refusals.of(
              RefusalCode.INVALID_MEMBERS,
              "A box reaches past the largest chunk coordinate.",
              beyond));
    }
    return Optional.empty();
  }

  /// The stream of a request whose boxes fit, or the refusal for a dimension the server lacks.
  private Reply streamOf(SnapshotStreamRequest request) {
    Optional<Info.Dimension> dimension = DimensionLookup.find(game, request.dimension());
    if (dimension.isEmpty()) {
      return Refusals.of(
          RefusalCode.UNKNOWN_DIMENSION,
          "The server has no such dimension.",
          List.of(new Place.Member("/dimension")));
    }

    return Reply.streamed(
        new SnapshotStream(game, dimension.get(), request.boxes(), stopping, trace));
  }
}
