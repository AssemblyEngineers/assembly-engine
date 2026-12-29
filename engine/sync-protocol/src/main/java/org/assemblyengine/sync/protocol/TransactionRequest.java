package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;

/// The body of `POST /v1/transactions`: cells to write in one dimension.
///
/// The cells come as units: cells that change together in one tick, in write order. A body that is
/// valid here can still be refused with a 413 or a 422 for what a model cannot know or does not
/// bound: its size, its count of cells, a cell outside the dimension, a position twice, and a
/// content that does not hold for the registry.
///
/// @param key the client's key, never used twice
/// @param dimension the dimension's resource location
/// @param notAfterTick the last game time at which the mod may accept the transaction
/// @param masks the mask of each block that has one, by block id, symmetric in their transitions
/// @param units at least one unit of 1 to 4,096 cells each
/// @param purpose whether the request is a plan transaction or a fidelity run
public record TransactionRequest(
    String key,
    String dimension,
    long notAfterTick,
    Map<String, Mask> masks,
    List<List<Cell>> units,
    Purpose purpose)
    implements CellSource {
  /// The most cells in a unit, which a batch holds whole.
  private static final int MAX_UNIT_CELLS = 4096;

  /// The largest transaction body the mod accepts, 64 MiB.
  public static final int MAX_BODY_BYTES = 67_108_864;

  private static final List<String> MEMBERS =
      List.of("dimension", "key", "masks", "not_after_tick", "units");
  private static final List<String> OPTIONAL_MEMBERS = List.of("purpose");

  /// Refuses a key or dimension that is not well formed, a negative tick, no units or a unit of the
  /// wrong size, and masks whose transitions are not symmetric.
  public TransactionRequest {
    masks =
        Collections.unmodifiableMap(
            new LinkedHashMap<>(checkedHead(key, dimension, notAfterTick, masks)));
    var copied = new ArrayList<List<Cell>>();
    for (int i = 0; i < units.size(); i++) {
      checkUnitSize(units.get(i).size(), i);
      copied.add(List.copyOf(units.get(i)));
    }
    units = List.copyOf(copied);
    Rules.sizeBetween(units, 1, Integer.MAX_VALUE, "/units");
    requireSymmetricTransitions(masks);
  }

  /// A plan transaction, which is what every request but a fidelity run is.
  public TransactionRequest(
      String key,
      String dimension,
      long notAfterTick,
      Map<String, Mask> masks,
      List<List<Cell>> units) {
    this(key, dimension, notAfterTick, masks, units, Purpose.PLAN);
  }

  /// A request without its cells: everything a request holds but the cells themselves, and how many
  /// each unit has. It is what a use that streams the cells of a request keeps of it, and it is
  /// checked by the rules of a request.
  ///
  /// @param key the client's key, never used twice
  /// @param dimension the dimension's resource location
  /// @param notAfterTick the last game time at which the mod may accept the transaction
  /// @param masks the mask of each block that has one, by block id
  /// @param unitSizes the count of cells in each unit, in the units' order; at least one unit of 1
  ///   to 4,096 cells each
  /// @param purpose whether the request is a plan transaction or a fidelity run
  public record Outline(
      String key,
      String dimension,
      long notAfterTick,
      Map<String, Mask> masks,
      List<Integer> unitSizes,
      Purpose purpose) {
    /// Refuses what [TransactionRequest] refuses of a request with these units.
    public Outline {
      masks =
          Collections.unmodifiableMap(
              new LinkedHashMap<>(checkedHead(key, dimension, notAfterTick, masks)));
      for (int i = 0; i < unitSizes.size(); i++) {
        checkUnitSize(unitSizes.get(i), i);
      }
      unitSizes = List.copyOf(unitSizes);
      Rules.sizeBetween(unitSizes, 1, Integer.MAX_VALUE, "/units");
      requireSymmetricTransitions(masks);
    }

    /// The count of cells in the units.
    public long cellCount() {
      long cells = 0;
      for (int size : unitSizes) {
        cells += size;
      }
      return cells;
    }
  }

  /// Checks the members of a request other than its units, and returns its masks in key order.
  private static Map<String, Mask> checkedHead(
      String key, String dimension, long notAfterTick, Map<String, Mask> masks) {
    Rules.transactionKey(key, "/key");
    Rules.resourceId(dimension, "/dimension");
    Rules.tick(notAfterTick, "/not_after_tick");
    for (String block : masks.keySet()) {
      Rules.resourceId(block, "/masks/" + Violation.token(block));
    }
    return Rules.sortedCopy(masks);
  }

  /// Checks the count of cells of the unit at an index.
  private static void checkUnitSize(int size, int index) {
    Rules.sizeBetween(size, 1, MAX_UNIT_CELLS, "/units/" + index);
  }

  /// A mask that lists a transition to a block whose mask does not list one back is refused with
  /// the transition as its place. A block with no mask has an empty one.
  private static void requireSymmetricTransitions(Map<String, Mask> masks) {
    for (Map.Entry<String, Mask> mask : masks.entrySet()) {
      List<String> transition = mask.getValue().transition();
      for (int i = 0; i < transition.size(); i++) {
        Mask target = masks.get(transition.get(i));
        if (target == null || !target.transition().contains(mask.getKey())) {
          String at = "/masks/" + Violation.token(mask.getKey()) + "/transition/" + i;
          throw Violation.at(at, "must name a block whose mask lists a transition back");
        }
      }
    }
  }

  /// The count of cells in the units.
  public long cellCount() {
    long cells = 0;
    for (List<Cell> unit : units) {
      cells += unit.size();
    }
    return cells;
  }

  @Override
  public Outline walk(Consumer<Cell> consumer) {
    var sizes = new ArrayList<Integer>();
    for (List<Cell> unit : units) {
      unit.forEach(consumer);
      sizes.add(unit.size());
    }
    return new Outline(key, dimension, notAfterTick, masks, sizes, purpose);
  }

  /// The request as the object the wire holds.
  JsonValue toJson() {
    var members =
        Out.members()
            .put("key", Out.string(key))
            .put("dimension", Out.string(dimension))
            .put("not_after_tick", Out.integer(notAfterTick))
            .put("masks", Out.object(masks, Mask::toJson))
            .put("units", Out.array(units, unit -> Out.array(unit, Cell::toJson)));
    purpose.putInto(members);
    return members.build();
  }

  /// The request as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// Exact canonical bytes within the limit, or empty before any receipt is published.
  public Optional<byte[]> bytesWithin(int limit) {
    return CanonicalJson.writeWithin(toJson(), limit);
  }

  /// Reads the bytes of a request body, answering what the mod answers a body that is not canonical
  /// JSON: 400 `invalid_json`.
  public static Parsed<TransactionRequest> read(byte[] body) {
    return readSubmission(body, Info.Profile.CURRENT);
  }

  /// Reads a wire submission under the selected protocol. Stored receipts and journal lines always
  /// use the full reader, independent of the version of any later request.
  public static Parsed<TransactionRequest> readSubmission(byte[] body, Info.Profile profile) {
    return Node.parse(body, node -> read(node, profile));
  }

  /// Reads the bytes of a request body without holding its cells: each cell is given to the
  /// consumer as it is read and let go, and what is returned is the request without them. It
  /// accepts exactly what [#read] accepts and refuses what [#read] refuses with the same code, so
  /// memory follows the size of one cell and not of the body's cells. When more than one member of
  /// the body breaks a rule, the member a refusal names may differ from the one [#read] names.
  ///
  /// The consumer is given the cells before the rest of the body is known to be a request, so a use
  /// keeps what it takes only for a request that is returned.
  public static Parsed<Outline> scan(byte[] body, Consumer<Cell> cells) {
    return RequestScan.of(body, cells);
  }

  /// The request outline and the value folded from its cells.
  public record Scanned<T>(Outline outline, T result) {}

  /// Folds the cells in order and returns the value only after the entire request is validated.
  /// Like [#scan(byte[], Consumer)], the scanner keeps no cells beyond the current one; the fold
  /// owns its accumulator and is called before the rest of the body is known to be a request.
  public static <T> Parsed<Scanned<T>> scan(byte[] body, T initial, BiFunction<T, Cell, T> fold) {
    return RequestScan.fold(body, initial, fold);
  }

  /// Reads the value of a request body, answering what the mod answers a value that is not one: 400
  /// `invalid_members` for a value that breaks a rule.
  static Parsed<TransactionRequest> fromJson(JsonValue body) {
    return Node.parse(body, node -> read(node, Info.Profile.CURRENT));
  }

  /// Reads a request from its object.
  private static TransactionRequest read(Node node, Info.Profile profile) {
    node.object(MEMBERS, OPTIONAL_MEMBERS);

    String key = node.member("key").string();
    String dimension = node.member("dimension").string();
    long notAfterTick = node.member("not_after_tick").integer();
    Purpose purpose = Purpose.read(node);

    var masks = new LinkedHashMap<String, Mask>();
    for (Map.Entry<String, Node> mask : node.member("masks").entries().entrySet()) {
      masks.put(mask.getKey(), Mask.read(mask.getValue()));
    }

    var units = new ArrayList<List<Cell>>();
    for (Node unit : node.member("units").array()) {
      var cells = new ArrayList<Cell>();
      for (Node cell : unit.array()) {
        cells.add(Cell.read(cell, profile));
      }
      units.add(cells);
    }

    return node.build(
        () -> new TransactionRequest(key, dimension, notAfterTick, masks, units, purpose));
  }
}
