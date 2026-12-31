package org.assemblyengine.serve;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiConsumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.workspace.KeptErrors;
import org.jspecify.annotations.Nullable;

/// Owns jobs across worker generations. A job can be running, completed or awaiting discard
/// cleanup. The Router holds its monitor for every transition. The ledger append and detached
/// cleanup run outside that monitor.
final class WorkerJobState {
  /// A registration belongs to one request occurrence, even if the client reuses its id.
  record Registration(Child child, RoutedRequests.Request request, String job) {}

  /// Jobs detached with a worker. Only running jobs get terminal records after cleanup.
  record Retired(List<String> running, List<String> discarding) {}

  private @Nullable JobLedger ledger;
  private final Router.JobStorage storage;
  private final SortedSet<String> running = new TreeSet<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, JsonValue> completed = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedSet<String> discarding = new TreeSet<>(CodePointOrder.INSTANCE);
  private @Nullable CompletableFuture<Void> registration;
  private long completedVersion;

  WorkerJobState(@Nullable JobLedger ledger, Router.JobStorage storage) {
    this.ledger = ledger;
    this.storage = storage;
  }

  /// Attach storage once, after the front accepts the client's selected world.
  void attach(JobLedger owner) {
    if (ledger != null) throw new IllegalStateException("The session already owns a job ledger.");
    ledger = owner;
  }

  long sessionNumber() {
    return ledger == null ? 0 : ledger.number();
  }

  boolean running() {
    return !running.isEmpty();
  }

  String firstRunning() {
    return running.first();
  }

  boolean discarding() {
    return !discarding.isEmpty();
  }

  long completedVersion() {
    return completedVersion;
  }

  JsonObject completed() {
    return new JsonObject(completed);
  }

  @Nullable CompletableFuture<Void> registration() {
    return registration;
  }

  /// Appends before granting any access to the directory. A worker exit must also fence the append.
  boolean register(Registration pending, BiConsumer<Registration, @Nullable Throwable> settled) {
    JobLedger owner = ledger;
    String job = pending.job();
    if (owner == null
        || registration != null
        || running.contains(job)
        || discarding.contains(job)
        || !job.matches("[0-9a-f]{64}")) return false;
    registration =
        CompletableFuture.runAsync(() -> append(owner, job), task -> Thread.ofVirtual().start(task))
            .whenCompleteAsync((_, failure) -> settle(pending, failure, settled));
    return true;
  }

  /// Settles a registration. Nothing may wait on this stage's future, so an error is raised here
  /// rather than left in it.
  private static void settle(
      Registration pending,
      @Nullable Throwable failure,
      BiConsumer<Registration, @Nullable Throwable> settled) {
    if (failure != null) KeptErrors.raiseMachineError(failure);
    try {
      settled.accept(pending, failure);
    } catch (Error error) {
      KeptErrors.raise(error);
      throw error;
    }
  }

  /// Carries a storage failure back through the same fence as the append.
  private void append(JobLedger owner, String job) {
    try {
      storage.append(owner, job);
    } catch (IOException failure) {
      throw new CompletionException(failure);
    }
  }

  void registrationSettled() {
    registration = null;
  }

  /// Supersedes the previous result when a registered directory may be reused.
  void started(String job) {
    if (completed.remove(job) != null) completedVersion++;
    running.add(job);
  }

  /// Only an acknowledged running job may publish a terminal record.
  boolean ended(String job, JsonObject record) {
    if (!running.remove(job)) return false;
    completed.put(job, record);
    completedVersion++;
    return true;
  }

  /// Invalidation is the commit point. Until the worker confirms unlinking, the exit fence owns any
  /// files left behind, even if the acknowledgment or client reply is lost.
  boolean beginDiscard(String job) {
    if (completed.remove(job) == null) return false;
    discarding.add(job);
    completedVersion++;
    return true;
  }

  boolean finishDiscard(String job) {
    return discarding.remove(job);
  }

  /// Detaches the directories that the retiring process could still be writing.
  Retired retire() {
    var retired = new Retired(List.copyOf(running), List.copyOf(discarding));
    running.clear();
    discarding.clear();
    return retired;
  }

  /// Removes detached directories only once their former owner can no longer write them.
  void cleanup(Retired retired) {
    JobLedger owner = ledger;
    if (owner == null) return;
    try {
      for (String job : retired.running()) storage.remove(owner, job);
      for (String job : retired.discarding()) storage.remove(owner, job);
    } catch (IOException failure) {
      throw new CompletionException(failure);
    }
  }

  /// Publishes the same ids announced in the stop notice, after their files have been removed.
  void recordStopped(Retired retired) {
    for (String job : retired.running()) {
      var empty = new JsonArray(List.of());
      var report =
          new JsonObject(Map.of("summary", new JsonString("Worker stopped"), "stops", empty));
      completed.put(
          job,
          new JsonObject(
              Map.of(
                  "job",
                  new JsonString(job),
                  "outcome",
                  new JsonString("stopped"),
                  "files",
                  empty,
                  "report",
                  report,
                  "edit",
                  JsonNull.NULL)));
      completedVersion++;
    }
  }
}
