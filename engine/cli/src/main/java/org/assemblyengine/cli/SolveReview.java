package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;

/// Groups a run's private drafts into a single review. Only a complete set is published. Once one
/// job requires a guard, an ordinary job in that set is just as important to its proof.
final class SolveReview {
  private SolveReview() {}

  /// One completed worker result, with its private capture still held by the host.
  record Draft(JsonObject result, JsonObject evidence) {}

  /// One checked wire edit and its retained facts, in order of application.
  record Entry(SolveGuard.Job job, SolveEvidence evidence) {}

  /// The sole proof of a served job, before the host knows the versions at a result take.
  static Fingerprint retain(Path site, JsonObject result, JsonObject draft) throws IOException {
    var set = SolveGuard.membership(List.of(SolveGuard.id(result)));
    return SolveEvidence.of(set, SolveEvidence.listing(result), draft).write(site);
  }

  /// Binds the actual edit at take to the evidence from the original solve.
  static JsonObject project(JsonObject result, Fingerprint evidence) {
    var job = job(result, evidence);
    return job.seal(result, SolveGuard.fingerprint(List.of(job)));
  }

  /// Saves all proofs before constructing even the first outward-facing result.
  static List<JsonObject> seal(Path site, List<Draft> drafts) throws IOException {
    var set = SolveGuard.membership(drafts.stream().map(d -> SolveGuard.id(d.result())).toList());
    var jobs = new ArrayList<SolveGuard.Job>();
    var results = new ArrayList<JsonObject>();
    for (var draft : drafts) {
      var result = SolveEvidence.listing(draft.result());
      var proof = SolveEvidence.of(set, result, draft.evidence());
      jobs.add(job(result, proof.write(site)));
      results.add(result);
    }
    var fingerprint = SolveGuard.fingerprint(jobs);
    for (int index = 0; index < jobs.size(); index++) {
      results.set(index, jobs.get(index).seal(results.get(index), fingerprint));
    }
    return List.copyOf(results);
  }

  /// Rejects a partial set even if the client has computed another valid fingerprint for it.
  static List<Entry> read(Path site, List<JsonObject> results) throws IOException {
    var set = SolveGuard.membership(results.stream().map(SolveGuard::id).toList());
    var expected = SolveGuard.claimed(results.getFirst());
    var entries = new ArrayList<Entry>();
    for (var result : results) {
      var proof = SolveEvidence.read(site, SolveGuard.id(result));
      proof.verify(result, set);
      var job = SolveGuard.Job.read(result, proof.fingerprint(), expected);
      entries.add(new Entry(job, proof));
    }
    if (!expected.equals(SolveGuard.fingerprint(entries.stream().map(Entry::job).toList()))) {
      throw new IllegalArgumentException("changed solve review or retained evidence");
    }
    return List.copyOf(entries);
  }

  /// A refusal has no edit and cannot accidentally turn into a guarded offer.
  private static SolveGuard.Job job(JsonObject result, Fingerprint evidence) {
    if (!(result.members().get("edit") instanceof JsonObject object)) {
      throw new IllegalArgumentException("missing edit for job " + SolveGuard.id(result));
    }
    return new SolveGuard.Job(SolveGuard.id(result), evidence, object);
  }
}
