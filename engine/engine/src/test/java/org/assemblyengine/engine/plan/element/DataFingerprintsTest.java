package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Counts hashes across staged compiles and checks that replacements take effect immediately.
class DataFingerprintsTest {
  private static final String TABLET = "data/tablet.txt";

  @Test
  void stagedCompilesHashEachDistinctCaptureOnce(@TempDir Path site) throws IOException {
    copy(site, "base");
    copy(site, "data-file");
    var inputs =
        new EditorInputs(
            Optional.of(prefix(site, "snapshots")), Optional.of(prefix(site, "registry")));
    var engine = new Engine(site);
    var file = site.resolve(TABLET);
    var original = Files.readAllBytes(file);
    var time = Files.getLastModifiedTime(file);
    var hashes = new HashSet<Fingerprint>();
    var review =
        new DataFingerprints(bytes -> {
          var fingerprint = Fingerprint.of(bytes);
          assertTrue(hashes.add(fingerprint), fingerprint::text);
          return fingerprint;
        });

    review.during(() -> {
      var first = engine.compileWithProposals(inputs, Map.of(), Map.of());
      int firstCount = hashes.size();
      var next = engine.compileWithProposals(inputs, Map.of(), Map.of());
      // Both files appear in the editor inputs. Only the tablet is named in the model and digest.
      assertEquals(firstCount, hashes.size());
      var data =
          first.inputs().orElseThrow().stream()
              .filter(input -> input.kind().equals("data"))
              .toList();
      assertEquals(2, data.size());
      for (var input : data) {
        assertTrue(hashes.contains(new Fingerprint("sha256:" + input.digest().orElseThrow())));
      }
      assertTrue(named(first).sameBytes(named(next)));
      var change = original.clone();
      change[change.length - 1] ^= 1;
      Files.write(file, change);
      Files.setLastModifiedTime(file, time);
      var replaced = engine.compileWithProposals(inputs, Map.of(), Map.of());
      assertTrue(hashes.contains(Fingerprint.of(change)));
      int changedCount = hashes.size();
      assertTrue(
          replaced
              .inputs()
              .orElseThrow()
              .contains(
                  new EditorResult.Input(
                      "data", TABLET, Optional.of(Fingerprint.of(change).digits()))));
      assertFalse(named(first).sameBytes(named(replaced)));
      Files.write(file, original);
      var restored = engine.compileWithProposals(inputs, Map.of(), Map.of());
      assertTrue(named(first).sameBytes(named(restored)));
      assertEquals(changedCount, hashes.size());
      return null;
    });
  }

  @Test
  void aReusedArrayCannotChangeTheRetainedCapture() {
    var bytes = new byte[] {1, 2};
    var count = new AtomicInteger();
    var review = counting(count);
    review.during(() -> {
      var first = DataFingerprints.of(bytes);
      bytes[1] = 3;
      assertEquals(Fingerprint.of(bytes), DataFingerprints.of(bytes));
      assertNotEquals(first, DataFingerprints.of(bytes));
      assertEquals(first, DataFingerprints.of(new byte[] {1, 2}));
      assertEquals(2, count.get());
      return null;
    });
    var unseen = new byte[] {4, 5};
    assertEquals(Fingerprint.of(unseen), DataFingerprints.of(unseen));
    assertEquals(2, count.get());
  }

  @Test
  void aFullReviewStillHashesNewFilesAndKeepsEarlierCaptures() {
    var count = new AtomicInteger();
    var review = counting(count);
    review.during(() -> {
      int limit = 4096;
      for (int i = 0; i < limit; i++) {
        DataFingerprints.of(new byte[] {(byte) (i >>> 8), (byte) i});
      }
      var extra = new byte[] {1};
      assertEquals(Fingerprint.of(extra), DataFingerprints.of(extra));
      assertEquals(Fingerprint.of(extra), DataFingerprints.of(extra));
      DataFingerprints.of(new byte[] {0, 0});
      assertEquals(limit + 2, count.get());
      return null;
    });
  }

  @Test
  void anOversizedFileDoesNotConsumeTheRemainingBudget() {
    var count = new AtomicInteger();
    var review = counting(count);
    review.during(() -> {
      var large = new byte[64 * 1024 * 1024 + 1];
      var expected = Fingerprint.of(large);
      assertEquals(expected, DataFingerprints.of(large));
      assertEquals(expected, DataFingerprints.of(large));
      var small = new byte[] {1};
      assertEquals(Fingerprint.of(small), DataFingerprints.of(small));
      assertEquals(Fingerprint.of(small), DataFingerprints.of(small));
      assertEquals(3, count.get());
      return null;
    });
  }

  private static DataFingerprints counting(AtomicInteger count) {
    return new DataFingerprints(bytes -> {
      count.incrementAndGet();
      return Fingerprint.of(bytes);
    });
  }
  private static EditorResult.Source named(EditorResult result) {
    return result.bound().orElseThrow().authoring().orElseThrow().named().get("tablet");
  }

  private static DigestPrefix prefix(Path site, String kind) throws IOException {
    return StoredNames.selector(site.resolve(".ae").resolve(kind));
  }

  private static void copy(Path site, String fixture) throws IOException {
    var source = Path.of(System.getProperty("assembly.fixtureRoot"), "lowering", fixture, "site");
    try (var files = Files.walk(source)) {
      for (var file : files.filter(Files::isRegularFile).toList()) {
        var destination = site.resolve(source.relativize(file));
        Files.createDirectories(destination.getParent());
        Files.copy(file, destination);
      }
    }
  }
}
