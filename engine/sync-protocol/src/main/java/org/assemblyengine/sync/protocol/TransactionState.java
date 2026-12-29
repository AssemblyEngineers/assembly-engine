package org.assemblyengine.sync.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonValue;

/// A transaction's progress: the body of the 202 answer to `POST /v1/transactions` and of the 200
/// answer to `GET /v1/transactions/{id}`.
///
/// The id is `tx-` and the SHA-256 digest of the key, so the model derives it and a body whose id
/// is not that of its key is refused.
///
/// @param key the client's key
/// @param request what the state holds of the accepted request's body: its fingerprint, or nothing
///   for a state read without one
/// @param cells the count of cells in the request, from 1 to 2,000,000
/// @param written the count of cells changed so far, which leaves out a cell whose content already
///   equaled its `write`: in the run that accepted the transaction, those whose journal flush is
///   confirmed, and when a restart fails it with `stopped`, those of every complete batch line in
///   its journal; never more than `cells`
/// @param progress the state, with the members only that state holds
/// @param purpose whether the transaction is a plan transaction or a fidelity run
/// @param cleanup the cleanup of a fidelity run in state `done`, and [Cleanup.None] for any other
///   transaction
public record TransactionState(
    String key,
    Request request,
    long cells,
    long written,
    Progress progress,
    Purpose purpose,
    Cleanup cleanup) {
  private static final long MAX_CELLS = 2_000_000;
  private static final Pattern ID = Pattern.compile("tx-[0-9a-f]{64}");

  /// Whether the text has the form of a transaction id.
  public static boolean isId(String text) {
    return ID.matcher(text).matches();
  }

  private static final List<String> MEMBERS = List.of("cells", "id", "key", "state", "written");
  private static final List<String> STAGE_MEMBERS = List.of("failure", "finished_tick", "skipped");
  private static final List<String> OPTIONAL_MEMBERS =
      List.of("cleanup", "failure", "finished_tick", "purpose", "request", "skipped");

  /// What a state holds of the body the mod accepted. A mod answers with its fingerprint. A state
  /// without one names no body, so it is the answer to none.
  public sealed interface Request permits Request.Recorded, Request.Unrecorded {
    /// Whether this names the body whose fingerprint is given.
    boolean records(String fingerprint);

    /// The fingerprint of the accepted body.
    ///
    /// @param fingerprint `sha256:` and the 64 lowercase hexadecimal digits of the body's digest
    record Recorded(String fingerprint) implements Request {
      /// Refuses text that is not a fingerprint.
      public Recorded {
        if (Fingerprint.parse(fingerprint).isEmpty()) {
          throw Violation.at("/request", "must be sha256: and 64 lowercase hexadecimal digits");
        }
      }

      @Override
      public boolean records(String fingerprint) {
        return this.fingerprint.equals(fingerprint);
      }
    }

    /// No fingerprint, as a result stored before the mod answered with one holds.
    record Unrecorded() implements Request {
      @Override
      public boolean records(String fingerprint) {
        return false;
      }
    }
  }

  /// Refuses a key that is not well formed and counts out of range, a count written above the count
  /// of cells, and a cleanup on a transaction that is not a fidelity run in state `done`, or none
  /// on one that is.
  public TransactionState {
    Rules.transactionKey(key, "/key");
    Rules.between(cells, 1, MAX_CELLS, "/cells");
    Rules.between(written, 0, MAX_CELLS, "/written");
    if (written > cells) {
      throw Violation.at("/written", "must not exceed the count of cells");
    }
    boolean cleaned = purpose == Purpose.FIDELITY && progress instanceof Progress.Done;
    if (cleaned && cleanup instanceof Cleanup.None) {
      throw Violation.at("", "lacks a member that a fidelity run in this state has");
    }
    if (!cleaned && !(cleanup instanceof Cleanup.None)) {
      throw Violation.at("/cleanup", "is not a member that this transaction has");
    }
  }

  /// The state of a plan transaction, which has no cleanup.
  public TransactionState(
      String key, Request request, long cells, long written, Progress progress) {
    this(key, request, cells, written, progress, Purpose.PLAN, new Cleanup.None());
  }

  /// The transaction moved on to a count written and a state. A fidelity run that reaches `done`
  /// awaits its cleanup from that tick.
  public TransactionState advanced(long written, Progress progress) {
    Cleanup next =
        purpose == Purpose.FIDELITY && progress instanceof Progress.Done
            ? new Cleanup.Awaiting()
            : new Cleanup.None();
    return new TransactionState(key, request, cells, written, progress, purpose, next);
  }

  /// The fidelity run with its cleanup moved on.
  public TransactionState withCleanup(Cleanup next) {
    return new TransactionState(key, request, cells, written, progress, purpose, next);
  }

  /// The transaction's id, `tx-` and the SHA-256 digest of its key.
  public String id() {
    return idOf(key);
  }

  /// The id of the transaction of a key, `tx-` and the SHA-256 digest of the key, which a client
  /// looks the transaction up by.
  public static String idOf(String key) {
    return Rules.transactionIdOf(key);
  }

  /// The state as canonical JSON.
  public byte[] toBytes() {
    return Out.bytes(toJson());
  }

  /// The state as the object the wire holds.
  JsonValue toJson() {
    var members =
        Out.members()
            .put("id", Out.string(id()))
            .put("key", Out.string(key))
            .put("state", Out.string(progress.state()))
            .put("cells", Out.integer(cells))
            .put("written", Out.integer(written));
    if (request instanceof Request.Recorded recorded) {
      members.put("request", Out.string(recorded.fingerprint()));
    }
    if (progress instanceof Progress.Restoring restoring) {
      members.put("failure", restoring.failure().toJson());
    } else if (progress instanceof Progress.Done done) {
      members.put("finished_tick", Out.integer(done.finishedTick()));
    } else if (progress instanceof Progress.Failed failed) {
      members.put("failure", failed.failure().toJson());
      members.put("finished_tick", Out.integer(failed.finishedTick()));
      members.put("skipped", Out.array(failed.skipped(), Position::toJson));
    }
    purpose.putInto(members);
    if (!(cleanup instanceof Cleanup.None)) {
      members.put("cleanup", cleanupJson(cleanup));
    }
    return members.build();
  }

  /// A cleanup other than [Cleanup.None] as the object the wire holds.
  private static JsonValue cleanupJson(Cleanup cleanup) {
    if (cleanup instanceof Cleanup.Restored restored) {
      return Out.members()
          .put("state", Out.string("restored"))
          .put("differing", Out.array(restored.differing(), Position::toJson))
          .build();
    }
    String name = cleanup instanceof Cleanup.Awaiting ? "awaiting" : "restoring";
    return Out.members().put("state", Out.string(name)).build();
  }

  /// Reads the bytes of a transaction state answer, which are canonical JSON.
  public static Parsed<TransactionState> read(byte[] body) {
    return Node.parse(body, TransactionState::read);
  }

  /// Reads the value of a transaction state answer.
  static Parsed<TransactionState> fromJson(JsonValue body) {
    return Node.parse(body, TransactionState::read);
  }

  /// Reads a state from its object, and its id against the key's.
  private static TransactionState read(Node node) {
    node.object(MEMBERS, OPTIONAL_MEMBERS);

    String key = node.member("key").string();
    String id = node.member("id").string();
    Request request = readRequest(node);
    Node state = node.member("state");
    long cells = node.member("cells").integer();
    long written = node.member("written").integer();
    Progress progress = readProgress(node, state);
    Purpose purpose = Purpose.read(node);
    Cleanup cleanup = readCleanup(node);

    TransactionState transaction =
        node.build(
            () -> new TransactionState(key, request, cells, written, progress, purpose, cleanup));
    if (!transaction.id().equals(id)) {
      throw node.member("id").violation("must be tx- and the SHA-256 digest of the key");
    }
    return transaction;
  }

  /// Reads the fingerprint of the accepted body, which is optional.
  private static Request readRequest(Node node) {
    if (!node.has("request")) {
      return new Request.Unrecorded();
    }
    String fingerprint = node.member("request").string();
    return node.build(() -> new Request.Recorded(fingerprint));
  }

  /// Reads the state and the members its stage holds, refusing one it does not and one it lacks.
  private static Progress readProgress(Node node, Node state) {
    String name = state.string();
    Progress progress =
        switch (name) {
          case "queued" -> new Progress.Queued();
          case "running" -> new Progress.Running();
          case "restoring" -> new Progress.Restoring(requiredFailure(node));
          case "done" -> done(node);
          case "failed" -> failed(node);
          default -> throw state.violation("must be one of the values the schema lists");
        };
    List<String> held = held(progress);
    for (String member : STAGE_MEMBERS) {
      if (node.has(member) && !held.contains(member)) {
        throw node.member(member).violation("is not a member that a transaction in this state has");
      }
    }
    return progress;
  }

  private static Failure requiredFailure(Node node) {
    return Failure.read(required(node, "failure"));
  }

  private static Progress done(Node node) {
    long finishedTick = requiredTick(node);
    return node.build(() -> new Progress.Done(finishedTick));
  }

  /// The `failed` stage, which requires a failure, a finished tick and the skipped cells.
  private static Progress failed(Node node) {
    Failure failure = requiredFailure(node);
    long finishedTick = requiredTick(node);
    var skipped = new ArrayList<Position>();
    for (Node cell : required(node, "skipped").array()) {
      skipped.add(Position.read(cell));
    }
    return node.build(() -> new Progress.Failed(failure, finishedTick, skipped));
  }

  private static long requiredTick(Node node) {
    return required(node, "finished_tick").integer();
  }

  /// A member that the state's stage requires, though the object leaves it optional.
  private static Node required(Node node, String name) {
    if (!node.has(name)) {
      throw node.violation("lacks a member that a transaction in this state has");
    }
    return node.member(name);
  }

  /// The optional members a stage holds, by name.
  private static List<String> held(Progress progress) {
    if (progress instanceof Progress.Restoring) {
      return List.of("failure");
    }
    if (progress instanceof Progress.Done) {
      return List.of("finished_tick");
    }
    if (progress instanceof Progress.Failed) {
      return STAGE_MEMBERS;
    }
    return List.of();
  }

  /// Reads the cleanup, which is optional: [Cleanup.None] when it is absent. A `restored` cleanup
  /// requires `differing` and no other holds it.
  private static Cleanup readCleanup(Node state) {
    if (!state.has("cleanup")) {
      return new Cleanup.None();
    }
    Node node = state.member("cleanup").object(List.of("state"), List.of("differing"));
    Node name = node.member("state");
    Cleanup cleanup =
        switch (name.string()) {
          case "awaiting" -> new Cleanup.Awaiting();
          case "restoring" -> new Cleanup.Restoring();
          case "restored" -> restored(node);
          default -> throw name.violation("must be one of the values the schema lists");
        };
    if (!(cleanup instanceof Cleanup.Restored) && node.has("differing")) {
      throw node.member("differing").violation("is not a member that a cleanup in this state has");
    }
    return cleanup;
  }

  /// The `restored` cleanup, which requires the cells that differ.
  private static Cleanup restored(Node cleanup) {
    if (!cleanup.has("differing")) {
      throw cleanup.violation("lacks a member that a cleanup in this state has");
    }
    var differing = new ArrayList<Position>();
    for (Node cell : cleanup.member("differing").array()) {
      differing.add(Position.read(cell));
    }
    return cleanup.build(() -> new Cleanup.Restored(differing));
  }
}
