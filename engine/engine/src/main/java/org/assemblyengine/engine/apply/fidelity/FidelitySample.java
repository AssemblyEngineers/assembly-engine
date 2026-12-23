package org.assemblyengine.engine.apply.fidelity;

import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.apply.server.Answers;
import org.assemblyengine.engine.apply.server.ServerRules;
import org.assemblyengine.engine.apply.server.Submission;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.core.ContentEquality;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.receipt.RequestMasks;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.engine.sync.Servers;
import org.assemblyengine.engine.sync.SyncAnswer;
import org.assemblyengine.engine.sync.SyncClient;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Equality;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// One sample of one payload family against the target, the transaction driver of step 7 of the
/// apply pipeline. It writes the family's sample content into the target's scratch cell as a
/// fidelity run, reads the cell back 20 ticks after the run is done, compares it under the family's
/// masks, and restores the cell. [Fidelity] decides which families need a sample and keeps the
/// record of one that passed.
///
/// Every finding of an answer is placed at the family's record path. A finding of the run ends the
/// sample, and a finding of the readback still restores a run that is done. A failure after a state
/// of the run was read and before the restore asks for the restore on its way out, because the run
/// can be done at the mod even when no state read says so, and a done run holds the server until
/// its cleanup.
final class FidelitySample {
  private static final String TRANSACTIONS = "/v1/transactions";
  private static final String SNAPSHOT = "/v1/snapshot";
  // The ticks between the run's end and the readback.
  private static final long READBACK_TICKS = 20;

  /// A part of a sample that sends requests and can end in an I/O failure.
  @FunctionalInterface
  private interface Step<T> {
    /// Sends the step's requests and returns what their answers give.
    T run() throws EngineIoException;
  }

  /// What a sample that passed leaves as evidence.
  ///
  /// @param readback the content the readback gave the scratch cell
  /// @param readbackTick the tick of the readback
  /// @param key the run's key
  /// @param request the fingerprint of the body of the run's request
  /// @param finishedTick the tick the run reached `done` in
  record Evidence(
      Content readback, long readbackTick, String key, String request, long finishedTick) {}

  /// What a snapshot answer gives the scratch cell.
  ///
  /// @param tick the snapshot's tick
  /// @param content the cell's content
  private record CellRead(long tick, Content content) {}

  private final Servers.Server server;
  private final Fidelity.Candidate candidate;
  private final List<Family> declared;
  private final Place place;

  /// A sample of `candidate` on `server`, whose run carries the masks of the `declared` families.
  FidelitySample(Servers.Server server, Fidelity.Candidate candidate, List<Family> declared) {
    this.server = server;
    this.candidate = candidate;
    this.declared = declared;
    this.place = candidate.place();
  }

  /// The run, the readback and the cleanup, in order.
  Outcome<Evidence> run() throws EngineIoException {
    Info info;
    switch (Answers.info(server, place)) {
      case Outcome.Refused<Info> refused -> {
        return refused.refusedAs();
      }
      case Outcome.Done<Info> read -> info = read.value();
    }

    if (!(info.scratchBox() instanceof Box box)) {
      return fail(own(Cause.NO_SCRATCH_BOX));
    }

    Position cell = box.min();
    CellRead before;
    switch (snapshot(box)) {
      case Outcome.Refused<CellRead> refused -> {
        return refused.refusedAs();
      }
      case Outcome.Done<CellRead> got -> before = got.value();
    }

    String key = "fidelity:" + candidate.digest() + ":" + info.tick();
    List<List<Cell>> units = List.of(List.of(new Cell(cell, before.content(), candidate.sample())));
    Map<String, Mask> masks = Fidelity.masks(declared, units, RequestMasks.Form.of(info));
    var request =
        new TransactionRequest(
            key,
            box.dimension(),
            info.tick() + ServerRules.EXPIRY_TICKS,
            masks,
            units,
            Purpose.FIDELITY);
    byte[] body = request.toBytes();
    String print = Fingerprint.of(body).text();

    TransactionState done;
    switch (follow(key, print, body)) {
      case Outcome.Refused<TransactionState> refused -> {
        return refused.refusedAs();
      }
      case Outcome.Done<TransactionState> got -> done = got.value();
    }
    if (!(done.progress() instanceof Progress.Done ended)) {
      return fail(own(Cause.RUN_FAILED));
    }

    Outcome<CellRead> read =
        restoringOnFailure(done.id(), () -> readback(box, ended.finishedTick()));
    var findings = new ArrayList<Finding>();
    Optional<CellRead> readback = Optional.empty();
    switch (read) {
      case Outcome.Refused<CellRead> refused -> findings.addAll(refused.findings());
      case Outcome.Done<CellRead> got -> {
        readback = Optional.of(got.value());
        // The readback equals the sample by the masks of the run.
        if (!ContentEquality.equal(
            new Equality(masks), got.value().content(), candidate.sample())) {
          findings.add(own(Cause.DIFFERS));
        }
      }
    }
    if (done.written() != 1) {
      findings.add(own(Cause.NOT_WRITTEN));
    }

    cleanup(key, print, done.id()).ifPresent(findings::add);

    if (!findings.isEmpty()) {
      return new Outcome.Refused<>(findings);
    }

    CellRead passed = readback.orElseThrow();
    return new Outcome.Done<>(
        new Evidence(passed.content(), passed.tick(), key, print, ended.finishedTick()));
  }

  /// Reads the one chunk that holds the scratch cell, and gives the cell's content.
  private Outcome<CellRead> snapshot(Box box) throws EngineIoException {
    Position cell = box.min();
    long cx = Math.floorDiv(cell.x(), Coordinates.CHUNK_SIZE);
    long cz = Math.floorDiv(cell.z(), Coordinates.CHUNK_SIZE);
    String query =
        "?dimension="
            + URLEncoder.encode(box.dimension(), StandardCharsets.UTF_8)
            + "&cx="
            + cx
            + "&cz="
            + cz
            + "&count_x=1&count_z=1";

    SyncAnswer answer = SyncClient.get(server, SNAPSHOT, query);
    if (answer.statusCode() != HttpURLConnection.HTTP_OK) {
      return fail(Answers.readRefusal(Route.SNAPSHOT, answer, place));
    }
    if (!(Snapshot.read(answer.body()) instanceof Parsed.Accepted<Snapshot> accepted)) {
      return invalid();
    }

    Snapshot snapshot = accepted.value();
    Snapshot.Area area = snapshot.box();
    boolean holds =
        snapshot.dimension().equals(box.dimension())
            && area.cx() == cx
            && area.cz() == cz
            && area.countX() == 1
            && area.countZ() == 1
            && cell.y() >= snapshot.minY()
            && cell.y() < snapshot.minY() + snapshot.height();
    if (!holds) {
      return invalid();
    }
    if (!(snapshot.chunks().getFirst() instanceof SnapshotChunk.Ok)) {
      return fail(own(Cause.SCRATCH_UNAVAILABLE));
    }

    var view = WorldFaults.view(StoredSnapshot.of(snapshot));
    Content content = view.contentAt(Coordinates.fromSync(cell)).orElseThrow();
    return new Outcome.Done<>(new CellRead(snapshot.tick(), content));
  }

  /// Sends the run and looks it up until it is `done` or `failed`, asking for its restore when a
  /// lookup or the wait before one fails.
  private Outcome<TransactionState> follow(String key, String print, byte[] body)
      throws EngineIoException {
    SyncAnswer answer = SyncClient.post(server, TRANSACTIONS, body);
    if (answer.statusCode() != HttpURLConnection.HTTP_ACCEPTED) {
      return fail(runRefusal(answer));
    }

    Optional<TransactionState> state = stateOf(answer.body(), key, print);
    while (state.isPresent() && !ended(state.get())) {
      String id = state.get().id();
      SyncAnswer lookup =
          restoringOnFailure(
              id,
              () -> {
                Submission.pause(place);
                return SyncClient.get(server, TRANSACTIONS + "/" + id, "");
              });
      if (lookup.statusCode() != HttpURLConnection.HTTP_OK) {
        return fail(Answers.readRefusal(Route.GET_TRANSACTION, lookup, place));
      }
      state = stateOf(lookup.body(), key, print);
    }

    return state.<Outcome<TransactionState>>map(Outcome.Done::new).orElseGet(this::invalid);
  }

  /// A refusal of the run: `AE6006` for a code its causes list, and otherwise an answer the route
  /// does not give.
  private Finding runRefusal(SyncAnswer answer) {
    if (!(Refusal.read(answer.body(), Route.CREATE_TRANSACTION)
            instanceof Parsed.Accepted<Refusal> accepted)
        || accepted.value().code().status() != answer.statusCode()) {
      return new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, place);
    }

    return Answers.refusalCause(accepted.value().code())
        .filter(Code.APPLY_REFUSED.causes()::contains)
        .map(cause -> new Finding.Plain(Code.APPLY_REFUSED, cause, place))
        .orElseGet(() -> new Finding.Plain(Code.APPLY_ANSWER, Cause.UNEXPECTED_STATUS, place));
  }

  /// The state in a body, when it is a state of the run.
  private static Optional<TransactionState> stateOf(byte[] body, String key, String print) {
    return switch (TransactionState.read(body)) {
      case Parsed.Accepted<TransactionState> accepted
          when accepted.value().key().equals(key)
              && accepted.value().cells() == 1
              && accepted.value().request().records(print)
              && accepted.value().purpose() == Purpose.FIDELITY ->
          Optional.of(accepted.value());
      case Parsed.Accepted<TransactionState> _, Parsed.Invalid<TransactionState> _ ->
          Optional.empty();
    };
  }

  private static boolean ended(TransactionState state) {
    return state.progress() instanceof Progress.Done || state.progress() instanceof Progress.Failed;
  }

  /// Runs a step of the sample that comes after a state of the run was read and before its restore
  /// was sent, and asks for the restore of run `id` when an I/O failure or an engine fault ends it.
  private <T> T restoringOnFailure(String id, Step<T> step) throws EngineIoException {
    try {
      return step.run();
    } catch (EngineIoException | EngineFault e) {
      restoreAfterFailure(id, e);
      throw e;
    }
  }

  /// Asks once for the restore of run `id` and does not read the answer: the mod cleans a done run
  /// up on its own once it has the request, and refuses the restore of a run that is not done. The
  /// interrupt a pause left set would fail the request, so it is cleared for the request and set
  /// again after. A failure of the request is kept with `failure`, which is the one reported.
  private void restoreAfterFailure(String id, Exception failure) {
    boolean interrupted = Thread.interrupted();
    try {
      SyncClient.post(server, TRANSACTIONS + "/" + id + "/restore", new byte[0]);
    } catch (EngineIoException e) {
      failure.addSuppressed(e);
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /// Reads the scratch cell's chunk until a snapshot's tick is 20 past the run's end.
  private Outcome<CellRead> readback(Box box, long finishedTick) throws EngineIoException {
    Outcome<CellRead> read = snapshot(box);
    while (read instanceof Outcome.Done<CellRead> got
        && got.value().tick() < finishedTick + READBACK_TICKS) {
      Submission.pause(place);
      read = snapshot(box);
    }

    return read;
  }

  /// Restores the run and looks it up until its cleanup is `restored`, then judges the cleanup.
  private Optional<Finding> cleanup(String key, String print, String id) throws EngineIoException {
    String path = TRANSACTIONS + "/" + id;
    SyncAnswer answer = SyncClient.post(server, path + "/restore", new byte[0]);
    if (answer.statusCode() != HttpURLConnection.HTTP_ACCEPTED) {
      return Optional.of(Answers.readRefusal(Route.RESTORE_TRANSACTION, answer, place));
    }

    Optional<TransactionState> state = doneStateOf(answer.body(), key, print);
    while (state.isPresent() && !(state.get().cleanup() instanceof Cleanup.Restored)) {
      Submission.pause(place);
      SyncAnswer lookup = SyncClient.get(server, path, "");
      if (lookup.statusCode() != HttpURLConnection.HTTP_OK) {
        return Optional.of(Answers.readRefusal(Route.GET_TRANSACTION, lookup, place));
      }
      state = doneStateOf(lookup.body(), key, print);
    }

    if (state.isEmpty()) {
      return Optional.of(invalidMembers());
    }

    var restored = (Cleanup.Restored) state.get().cleanup();
    return restored.differing().isEmpty() ? Optional.empty() : Optional.of(own(Cause.NOT_RESTORED));
  }

  /// The state in a body, when it is a state of the run that is `done`, as every answer from the
  /// restore on is.
  private static Optional<TransactionState> doneStateOf(byte[] body, String key, String print) {
    return stateOf(body, key, print).filter(state -> state.progress() instanceof Progress.Done);
  }

  private Finding own(Cause cause) {
    return new Finding.Named(Code.APPLY_FIDELITY, cause, place, candidate.block());
  }

  private Finding invalidMembers() {
    return new Finding.Plain(Code.APPLY_ANSWER, Cause.INVALID_MEMBERS, place);
  }

  private <T> Outcome<T> invalid() {
    return fail(invalidMembers());
  }

  private static <T> Outcome<T> fail(Finding finding) {
    return new Outcome.Refused<>(List.of(finding));
  }
}
