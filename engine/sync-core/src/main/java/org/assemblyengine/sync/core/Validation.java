package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Checks a request that matches the wire format against the server, before anything is written.
///
/// The checks of the world run in a fixed order, so a request that breaks several is refused for
/// the first: an expired request, an unknown dimension, an invalid cell, a cell in a protection, a
/// cell on the wrong side of the scratch box, and a chunk that is not safe. The checks of size, too
/// many cells and a unit that reaches too many chunks, come before them. Nothing here changes the
/// world, and a refusal reserves no key.
final class Validation {
  /// The most cells a transaction holds.
  static final long MAX_CELLS = 2_000_000;

  private static final String OUTSIDE = "A cell is outside the dimension.";
  private static final String REPEATED = "A cell position appears more than once.";
  private static final String CONTENT = "A content does not hold for the block registry.";

  private final GameAccess game;
  private final Protections protections;
  private final ScratchBox scratchBox;
  private final ChunkSurvey survey;

  /// Checks requests against a game, the protection list it holds when a request is checked, and
  /// its scratch box.
  Validation(GameAccess game, Protections protections, ScratchBox scratchBox) {
    this.game = game;
    this.protections = protections;
    this.scratchBox = scratchBox;
    this.survey = new ChunkSurvey(game);
  }

  /// The refusal of a request with more cells than a transaction holds.
  static Optional<Reply> tooManyCells(TransactionRequest request) {
    if (request.cellCount() <= MAX_CELLS) {
      return Optional.empty();
    }
    return refused(
        RefusalCode.TOO_MANY_CELLS,
        "The request holds more cells than a transaction may.",
        List.of(new Place.Member("/units")));
  }

  /// The refusal of a request with a unit whose reach holds more chunks than a transaction retains
  /// at once. Each such unit is a place, in the order of the request. A cell's reach holds at most
  /// 4 chunks, so a unit of no more than a quarter of that limit in cells cannot reach more, and it
  /// is not counted.
  static Optional<Reply> tooManyChunks(TransactionRequest request) {
    var places = new ArrayList<Place>();
    List<List<Cell>> units = request.units();
    for (int i = 0; i < units.size(); i++) {
      List<Cell> unit = units.get(i);
      if (unit.size() > Execution.MAX_RETAINED_CHUNKS / 4
          && Chunks.countReachOfUnit(unit) > Execution.MAX_RETAINED_CHUNKS) {
        places.add(new Place.Member("/units/" + i));
      }
    }
    if (places.isEmpty()) {
      return Optional.empty();
    }
    return refused(
        RefusalCode.TOO_MANY_CHUNKS,
        "A unit's reach holds more chunks than a transaction may retain at once.",
        places);
  }

  /// The refusal of a request when the game time is past its last tick.
  static Optional<Reply> expired(TransactionRequest request, long gameTime) {
    if (gameTime <= request.notAfterTick()) {
      return Optional.empty();
    }
    return refused(
        RefusalCode.REQUEST_EXPIRED,
        "The game time is past the request's last tick.",
        List.of(new Place.Member("/not_after_tick")));
  }

  /// The first refusal the request earns from the server's world, in the order of the class
  /// comment: expiry, dimension, cells, protections, scratch box, and chunks.
  Optional<Reply> refusal(TransactionRequest request) {
    Optional<Reply> expired = expired(request, game.onServerThread(game::gameTime));
    if (expired.isPresent()) {
      return expired;
    }
    Optional<Info.Dimension> found = DimensionLookup.find(game, request.dimension());
    if (found.isEmpty()) {
      return refused(
          RefusalCode.UNKNOWN_DIMENSION,
          "The server has no such dimension.",
          List.of(new Place.Member("/dimension")));
    }
    Registry registry = game.onServerThread(game::registry);
    Optional<Reply> invalid = invalidCells(request, found.get(), registry);
    if (invalid.isPresent()) {
      return invalid;
    }
    Optional<Reply> boxed = boxedCells(request);
    if (boxed.isPresent()) {
      return boxed;
    }
    return unavailableChunks(request);
  }

  /// The refusal of a position outside the dimension or twice in the request, or a content that
  /// does not hold for the registry. Every such cell is a place, in the order the request names
  /// them, and the message gives the reason of the first.
  private static Optional<Reply> invalidCells(
      TransactionRequest request, Info.Dimension dimension, Registry registry) {
    var places = new ArrayList<Place>();
    var seen = new LinkedHashSet<Position>();
    String reason = "";

    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        Optional<String> problem = problemWith(cell, dimension, registry, seen);
        if (problem.isPresent()) {
          places.add(new Place.AtCell(cell.at()));
          reason = reason.isEmpty() ? problem.orElseThrow() : reason;
        }
      }
    }

    return places.isEmpty() ? Optional.empty() : refused(RefusalCode.INVALID_CELLS, reason, places);
  }

  /// What is wrong with a cell, or nothing when it is valid.
  private static Optional<String> problemWith(
      Cell cell, Info.Dimension dimension, Registry registry, Set<Position> seen) {
    if (!isInside(cell.at(), dimension)) {
      return Optional.of(OUTSIDE);
    }
    if (!seen.add(cell.at())) {
      return Optional.of(REPEATED);
    }
    return holds(cell.expect(), registry) && holds(cell.write(), registry)
        ? Optional.empty()
        : Optional.of(CONTENT);
  }

  /// Whether a cell lies within the dimension's height and within the chunk coordinates a chunk can
  /// have.
  private static boolean isInside(Position at, Info.Dimension dimension) {
    boolean inHeight = at.y() >= dimension.minY() && at.y() < dimension.minY() + dimension.height();
    return inHeight && Chunks.isInRange(at.x()) && Chunks.isInRange(at.z());
  }

  /// Whether a content holds for the registry: a block it lists, each of its properties with one of
  /// the values it lists and no property it does not, and a payload exactly when the block has a
  /// block entity, that is one NBT compound in the payload form [Nbt] reads.
  private static boolean holds(Content content, Registry registry) {
    Registry.Family family = registry.blocks().get(content.block());
    if (family == null) {
      return false;
    }

    Map<String, List<String>> declared = family.states().properties();
    if (!content.properties().keySet().equals(declared.keySet())) {
      return false;
    }
    for (Map.Entry<String, String> property : content.properties().entrySet()) {
      List<String> values = declared.get(property.getKey());
      if (values == null || !values.contains(property.getValue())) {
        return false;
      }
    }

    Optional<String> payload = content.optionalPayload();
    if (family.traits().blockEntity() != payload.isPresent()) {
      return false;
    }
    return payload.map(value -> Nbt.parse(value).isPresent()).orElse(true);
  }

  /// The refusal of cells in a protection, and then of a plan transaction's cells in the scratch
  /// box, or of a fidelity run on a server with no scratch box or with cells outside it. The
  /// acceptance checks the protections again in its tick, since a list can replace this one first.
  private Optional<Reply> boxedCells(TransactionRequest request) {
    Optional<Reply> protectedCells = protectedCells(request, protections.held().boxes());
    if (protectedCells.isPresent()) {
      return protectedCells;
    }
    if (request.purpose() == Purpose.PLAN) {
      return scratchBox instanceof Box box ? cellsInside(request, box) : Optional.empty();
    }
    if (scratchBox instanceof Box box) {
      return cellsOutside(request, box);
    }
    return refused(
        RefusalCode.NO_SCRATCH_BOX,
        "The server has no scratch box.",
        List.of(new Place.Member("/purpose")));
  }

  /// Each cell of a plan transaction that lies in the scratch box, in the order of the request.
  private static Optional<Reply> cellsInside(TransactionRequest request, Box box) {
    var places = new ArrayList<Place>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (box.contains(request.dimension(), cell.at())) {
          places.add(new Place.AtCell(cell.at()));
        }
      }
    }
    return places.isEmpty()
        ? Optional.empty()
        : refused(RefusalCode.SCRATCH_REGION, "A cell lies in the scratch box.", places);
  }

  /// Each cell of a fidelity run that does not lie in the scratch box, in the order of the request.
  /// A box of another dimension contains none of them.
  private static Optional<Reply> cellsOutside(TransactionRequest request, Box box) {
    var places = new ArrayList<Place>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (!box.contains(request.dimension(), cell.at())) {
          places.add(new Place.AtCell(cell.at()));
        }
      }
    }
    return places.isEmpty()
        ? Optional.empty()
        : refused(
            RefusalCode.OUTSIDE_SCRATCH_BOX,
            "A cell of the fidelity run lies outside the scratch box.",
            places);
  }

  /// The refusal of a request with cells in a box of a protection list, each such cell a place in
  /// the order of the request.
  static Optional<Reply> protectedCells(TransactionRequest request, List<Box> boxes) {
    var places = new ArrayList<Place>();
    for (List<Cell> unit : request.units()) {
      for (Cell cell : unit) {
        if (boxes.stream().anyMatch(box -> box.contains(request.dimension(), cell.at()))) {
          places.add(new Place.AtCell(cell.at()));
        }
      }
    }
    if (places.isEmpty()) {
      return Optional.empty();
    }
    return refused(RefusalCode.PROTECTED, "Cells lie in a protection the server holds.", places);
  }

  /// Every chunk a cell lies in that would not be `ok`, in the order the request first names them.
  /// Each chunk is its own server-thread task, as in a snapshot.
  private Optional<Reply> unavailableChunks(TransactionRequest request) {
    var records = new LinkedHashMap<ChunkPos, ChunkRecord>();
    var places = new ArrayList<Place>();
    for (ChunkPos chunk : Chunks.ofRequest(request)) {
      boolean ok = game.onServerThread(() -> survey.isOk(request.dimension(), chunk, records));
      if (!ok) {
        places.add(new Place.InChunk(chunk));
      }
    }
    return places.isEmpty()
        ? Optional.empty()
        : refused(
            RefusalCode.CHUNK_UNAVAILABLE,
            "A chunk the transaction writes is not safe to read.",
            places);
  }

  private static Optional<Reply> refused(RefusalCode code, String message, List<Place> places) {
    return Optional.of(Refusals.of(code, message, places));
  }
}
