package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream;
import org.assemblyengine.canonical.json.CanonicalStream.NotCanonical;
import org.assemblyengine.canonical.json.CanonicalStream.Token;

/// Reads the body of a transaction request token by token, giving each cell to a consumer and
/// keeping none, so that a request of millions of cells is checked in memory that follows one cell.
/// Only a part that is small is read as a tree: the masks and one cell at a time, through the same
/// readers [TransactionRequest#read] uses, so the two accept the same bodies.
///
/// The keys of canonical JSON ascend in code point order, so the members of a request come in the
/// order of `MEMBERS` below, the optional `purpose` among them, and a body whose members are others
/// is not a request.
final class RequestScan<T> {
  private static final List<String> MEMBERS =
      List.of("dimension", "key", "masks", "not_after_tick", "purpose", "units");

  private final CanonicalStream stream;
  private final BiFunction<T, Cell, T> fold;
  private T result;

  private RequestScan(CanonicalStream stream, T initial, BiFunction<T, Cell, T> fold) {
    this.stream = stream;
    this.result = initial;
    this.fold = fold;
  }

  /// Reads a body as [TransactionRequest#scan] says.
  static Parsed<TransactionRequest.Outline> of(byte[] body, Consumer<Cell> cells) {
    Parsed<TransactionRequest.Scanned<Boolean>> scanned =
        fold(
            body,
            false,
            (value, cell) -> {
              cells.accept(cell);
              return value;
            });
    if (scanned instanceof Parsed.Accepted<TransactionRequest.Scanned<Boolean>> accepted) {
      return new Parsed.Accepted<>(accepted.value().outline());
    }
    return new Parsed.Invalid<>(
        ((Parsed.Invalid<TransactionRequest.Scanned<Boolean>>) scanned).refusal());
  }

  /// Folds cells while checking the whole body before returning the result.
  static <T> Parsed<TransactionRequest.Scanned<T>> fold(
      byte[] body, T initial, BiFunction<T, Cell, T> fold) {
    try {
      var scan = new RequestScan<>(CanonicalJson.stream(body), initial, fold);
      try {
        TransactionRequest.Outline outline = scan.request();
        scan.finish();
        return new Parsed.Accepted<>(new TransactionRequest.Scanned<>(outline, scan.result));
      } catch (Violation e) {
        // The rest of the body decides first: bytes that are not canonical are refused as such,
        // wherever they are, before a member that breaks a rule of the wire format.
        scan.finish();
        return Node.invalidMembers(e);
      }
    } catch (NotCanonical e) {
      return Node.notCanonical();
    }
  }

  /// Reads tokens to the end of the body, which must hold nothing more.
  private void finish() throws NotCanonical {
    while (stream.next() != Token.END) {
      // Each token is checked as it is read, and none is kept.
    }
  }

  /// The request the body holds, without its cells, which the consumer has been given.
  private TransactionRequest.Outline request() throws NotCanonical {
    if (stream.next() != Token.START_OBJECT) {
      throw Violation.placed("", "must be an object");
    }
    String dimension = stringMember("dimension");
    String key = stringMember("key");

    Map<String, Mask> masks = masks();
    long notAfterTick = integerMember("not_after_tick");

    Token next = stream.next();
    Purpose purpose = Purpose.PLAN;
    if (next == Token.KEY && stream.string().equals("purpose")) {
      if (stream.next() != Token.STRING) {
        throw Violation.placed("/purpose", "must be a string");
      }
      purpose = Purpose.present(stream.string());
      next = stream.next();
    }

    member(next, "units");
    List<Integer> unitSizes = units();
    if (stream.next() != Token.END_OBJECT) {
      throw notAMember();
    }
    try {
      return new TransactionRequest.Outline(
          key, dimension, notAfterTick, masks, unitSizes, purpose);
    } catch (Violation e) {
      throw e.under("");
    }
  }

  /// Moves to the value of the member the request must have next.
  private void member(String name) throws NotCanonical {
    member(stream.next(), name);
  }

  /// Checks that the token just read is the key of the member the request must have next.
  private void member(Token token, String name) {
    if (token == Token.KEY && stream.string().equals(name)) {
      return;
    }
    // A key the request has, out of its place, means a member before it is missing.
    boolean known = token == Token.KEY && MEMBERS.contains(stream.string());
    if (token == Token.END_OBJECT || known) {
      throw Violation.placed("", "lacks a member the schema requires");
    }
    throw notAMember();
  }

  /// The violation for the key just read, which no request has.
  private Violation notAMember() {
    return Violation.placed(
        "/" + Violation.token(stream.string()), "is not a member the schema has");
  }

  /// Reads the named string member and its separator.
  private String stringMember(String name) throws NotCanonical {
    member(name);
    if (stream.next() != Token.STRING) {
      throw Violation.placed("/" + name, "must be a string");
    }
    return stream.string();
  }

  /// Reads the named integer member and its separator.
  private long integerMember(String name) throws NotCanonical {
    member(name);
    if (stream.next() != Token.INTEGER) {
      throw Violation.placed("/" + name, "must be an integer");
    }
    return stream.integer();
  }

  /// The masks, a small object read whole.
  private Map<String, Mask> masks() throws NotCanonical {
    member("masks");
    if (stream.next() != Token.START_OBJECT) {
      throw Violation.placed("/masks", "must be an object");
    }
    var read = new LinkedHashMap<String, Mask>();
    var object = new Node(stream.value(), "/masks");
    for (Map.Entry<String, Node> mask : object.entries().entrySet()) {
      read.put(mask.getKey(), Mask.read(mask.getValue()));
    }
    return read;
  }

  /// The units: each cell is read as a small tree, checked by the reader of a cell, given to the
  /// consumer and let go. Returns the count of cells of each unit.
  private List<Integer> units() throws NotCanonical {
    if (stream.next() != Token.START_ARRAY) {
      throw Violation.placed("/units", "must be an array");
    }
    var sizes = new ArrayList<Integer>();
    for (Token unit = stream.next(); unit != Token.END_ARRAY; unit = stream.next()) {
      String at = "/units/" + sizes.size();
      if (unit != Token.START_ARRAY) {
        throw Violation.placed(at, "must be an array");
      }
      sizes.add(unit(at));
    }
    return sizes;
  }

  /// The cells of one unit, and how many there were.
  private int unit(String at) throws NotCanonical {
    int count = 0;
    for (Token cell = stream.next(); cell != Token.END_ARRAY; cell = stream.next()) {
      String place = at + "/" + count;
      if (cell != Token.START_OBJECT) {
        throw Violation.placed(place, "must be an object");
      }
      result = fold.apply(result, Cell.read(new Node(stream.value(), place)));
      count++;
    }
    return count;
  }
}
