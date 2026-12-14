package org.assemblyengine.build.reference;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/// The rules a snapshot's chunks follow that a schema cannot state: every chunk of the box once,
/// ascending by cz and then by cx, and each `ok` chunk's palette and runs. A snapshot answer of the
/// sync protocol and a stored snapshot of the snapshot store both follow them, so both fixture
/// checks use this one reading.
public final class SnapshotChunks {
  private SnapshotChunks() {}

  /// Every way a snapshot's chunks break those rules, each as a message.
  ///
  /// @param chunks the snapshot's `chunks`, already valid against its schema
  /// @param cx the box's first chunk x
  /// @param cz the box's first chunk z
  /// @param countX the box's count of chunks along x
  /// @param countZ the box's count of chunks along z
  /// @param height the count of y layers of the snapshot's dimension
  public static List<String> problems(
      JsonNode chunks, long cx, long cz, long countX, long countZ, BigInteger height) {
    var problems = new ArrayList<String>();
    if (chunks.size() != countX * countZ) {
      problems.add(
          "the box has " + countX * countZ + " chunks, not " + chunks.size() + " (`R-SYNC-23`)");
      return List.copyOf(problems);
    }
    // No schema bounds a height or a run's count, so cells are counted without a limit: a count
    // that wrapped around a long could make runs that do not cover a chunk look as if they do.
    BigInteger cells = BigInteger.valueOf(256).multiply(height);
    for (int i = 0; i < chunks.size(); i++) {
      JsonNode chunk = chunks.get(i);
      String at = "chunks/" + i;
      if (chunk.path("chunk").get(0).asLong() != cx + i % countX
          || chunk.path("chunk").get(1).asLong() != cz + i / countX) {
        problems.add(
            "/"
                + at
                + " is not chunk ["
                + (cx + i % countX)
                + ","
                + (cz + i / countX)
                + "] (`R-SYNC-23`)");
      }
      if (chunk.path("status").asString().equals("ok")) {
        runs(chunk, cells, at, problems);
      }
    }
    return List.copyOf(problems);
  }

  // The palette and runs of an `ok` chunk.
  private static void runs(JsonNode chunk, BigInteger cells, String at, List<String> problems) {
    JsonNode runs = chunk.path("runs");
    int palette = chunk.path("palette").size();
    for (int i = 1; i < palette; i++) {
      for (int j = 0; j < i; j++) {
        if (chunk.path("palette").get(i).equals(chunk.path("palette").get(j))) {
          problems.add(
              "/" + at + "/palette/" + i + " repeats /" + at + "/palette/" + j + " (`R-SYNC-53`)");
        }
      }
    }

    if (runs.size() % 2 != 0) {
      problems.add("/" + at + "/runs is not pairs of an index and a count (`R-SYNC-54`)");
      return;
    }

    BigInteger covered = BigInteger.ZERO;
    BigInteger previous = null;
    int seen = 0;
    for (int i = 0; i < runs.size(); i += 2) {
      BigInteger index = runs.get(i).bigIntegerValue();
      BigInteger count = runs.get(i + 1).bigIntegerValue();
      if (index.compareTo(BigInteger.valueOf(palette)) >= 0) {
        problems.add("/" + at + "/runs/" + i + " is not an index of the palette (`R-SYNC-54`)");
      } else if (index.compareTo(BigInteger.valueOf(seen)) > 0) {
        problems.add(
            "/" + at + "/runs/" + i + " uses a palette entry before an earlier one (`R-SYNC-53`)");
      } else if (index.equals(BigInteger.valueOf(seen))) {
        seen++;
      }

      if (count.signum() < 1) {
        problems.add("/" + at + "/runs/" + (i + 1) + " is a count below 1 (`R-SYNC-54`)");
      }
      if (index.equals(previous)) {
        problems.add(
            "/" + at + "/runs/" + i + " repeats the index of the run before it (`R-SYNC-55`)");
      }
      previous = index;
      covered = covered.add(count);
    }

    if (!covered.equals(cells)) {
      problems.add(
          "/"
              + at
              + "/runs cover "
              + covered
              + " cells, not the chunk's "
              + cells
              + " (`R-SYNC-54`)");
    }
    if (seen != palette) {
      problems.add("/" + at + "/palette lists a content no run uses (`R-SYNC-53`)");
    }
  }
}
