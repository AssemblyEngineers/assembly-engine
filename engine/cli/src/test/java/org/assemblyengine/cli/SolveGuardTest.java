package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.junit.jupiter.api.Test;

/// Tests the canonical grouping independently of a worker or a site.
class SolveGuardTest {
  private static final Fingerprint EVIDENCE = new Fingerprint("sha256:" + "e".repeat(64));

  /// The fixtures pin the bytes independently of the code that produces the guard.
  @Test
  void groupingBindsOrderLengthAndTheExactChanges() throws IOException {
    var file =
        Path.of(System.getProperty("assembly.fixtureRoot"), "solve-guards", "fingerprints.jsonl");
    for (String line : Files.readAllLines(file)) {
      var parsed =
          (ReadResult.Accepted) CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8));
      var row = ((JsonObject) parsed.value()).members();
      var order = ((JsonString) Objects.requireNonNull(row.get("order"))).value();
      var jobs = new ArrayList<SolveGuard.Job>();
      for (int index = 0; index < order.length(); index++) {
        var letter = order.substring(index, index + 1);
        var version =
            letter.equals("a") ? row.getOrDefault("version", JsonNull.NULL) : JsonNull.NULL;
        jobs.add(job(letter, version));
      }
      if (row.containsKey("set")) {
        var ids = jobs.stream().map(SolveGuard.Job::id).toList();
        assertEquals(row.get("set"), new JsonString(SolveGuard.membership(ids).text()));
      }
      var fingerprint = SolveGuard.fingerprint(jobs);
      assertEquals(row.get("fingerprint"), new JsonString(fingerprint.text()), line);
      for (var job : jobs) {
        var result = result(job, job.edit());
        var guarded = job.seal(result, fingerprint);
        assertEquals(fingerprint, SolveGuard.claimed(guarded));
        assertEquals(job, SolveGuard.Job.read(guarded, EVIDENCE, fingerprint));
      }
    }
  }

  /// A matching fingerprint alone cannot authorize a guard in the wrong position.
  @Test
  void aGuardMustBeLastAndUniqueEvenAfterAValidSolvedFile() {
    var job = job("a", JsonNull.NULL);
    var fingerprint = SolveGuard.fingerprint(List.of(job));
    var guarded = job.seal(result(job, job.edit()), fingerprint);
    var edit = (JsonObject) Objects.requireNonNull(guarded.members().get("edit"));
    var changes =
        ((JsonArray) Objects.requireNonNull(edit.members().get("documentChanges"))).elements();
    var solved = changes.getFirst();
    var guard = changes.getLast();
    for (var invalid :
        List.of(
            List.of(solved),
            List.of(solved, guard, solved),
            List.of(solved, guard, guard),
            List.of(guard, solved))) {
      var wrong = result(job, new JsonObject(Map.of("documentChanges", new JsonArray(invalid))));
      assertThrows(
          IllegalArgumentException.class, () -> SolveGuard.Job.read(wrong, EVIDENCE, fingerprint));
    }
    assertThrows(IllegalArgumentException.class, () -> SolveGuard.fingerprint(List.of(job, job)));
    assertThrows(IllegalArgumentException.class, () -> SolveGuard.fingerprint(List.of()));
  }

  private static JsonObject result(SolveGuard.Job job, JsonObject edit) {
    return new JsonObject(Map.of("job", new JsonString(job.id()), "edit", edit));
  }

  /// A synthetic edit taking the version of the indicated job in the fixture.
  private static SolveGuard.Job job(String letter, JsonValue version) {
    String id = letter.repeat(64);
    var solved =
        new JsonObject(
            Map.of(
                "kind", new JsonString("solvedFile"),
                "oldUri", new JsonString("file:///site/.ae/jobs/" + id + "/solution"),
                "newUri", new JsonString("file:///site/data/solved/" + letter + ".line"),
                "designUri", new JsonString("file:///site/test.ae"),
                "version", version,
                "designFingerprint", new JsonString("sha256:" + "c".repeat(64)),
                "previousFingerprint", JsonNull.NULL,
                "solutionFingerprint", new JsonString("sha256:" + "d".repeat(64))));
    return new SolveGuard.Job(
        id, EVIDENCE, new JsonObject(Map.of("documentChanges", new JsonArray(List.of(solved)))));
  }
}
