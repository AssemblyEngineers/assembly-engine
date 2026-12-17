package org.assemblyengine.engine.editor;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.command.ServerName;

/// Compares saved observations with the original block states sent by completed reversals. Samples
/// may have been read at different ticks and may never have coexisted in the world.
public sealed interface RestorationComparison
    permits RestorationComparison.Compared, RestorationComparison.Unavailable {
  /// Identifies a completed reversal and its paired apply in the checked receipt history. The
  /// original apply supplies the states to compare and may record a different server. An absent
  /// request fingerprint identifies an index-only reversal.
  record Receipt(String id, String rollsBack, Optional<String> request) {
    private static final Pattern RECEIPT_ID = Pattern.compile("r-[0-9]{12}");
    private static final Pattern REQUEST = Pattern.compile("sha256:[0-9a-f]{64}");

    /// Rejects malformed receipt ids and request fingerprints before any file lookup.
    public Receipt {
      requireMatch(RECEIPT_ID, id, "receipt id");
      requireMatch(RECEIPT_ID, rollsBack, "original receipt id");
      if (id.equals(rollsBack)) {
        throw new IllegalArgumentException("A reversal and its original receipt must be distinct");
      }
      if (request == null) {
        throw new IllegalArgumentException("Missing optional request fingerprint");
      }
      request.ifPresent(value -> requireMatch(REQUEST, value, "request fingerprint"));
    }
  }

  /// Names one exact snapshot and the reversals in execution order. The server name binds the
  /// reversal receipts. The snapshot digest identifies saved bytes and cannot prove their origin.
  /// For same-server readback, the caller must fetch all samples from the reversal server without
  /// resuming a fetch or reusing saved tiles.
  record Query(String planId, String server, String snapshot, List<Receipt> receipts) {
    /// Maximum number of reversals that a comparison can select.
    public static final int MAX_RECEIPTS = 4096;

    private static final Pattern PLAN_ID = Pattern.compile("p-[0-9a-f]{16}");
    private static final Pattern SNAPSHOT = Pattern.compile("[0-9a-f]{64}");

    /// A bounded list of distinct receipts fixes the evidence and its order before any read.
    public Query {
      requireMatch(PLAN_ID, planId, "plan id");
      requireMatch(ServerName.FORM, server, "server name");
      requireMatch(SNAPSHOT, snapshot, "snapshot digest");
      if (receipts == null || receipts.isEmpty() || receipts.size() > MAX_RECEIPTS) {
        throw new IllegalArgumentException("Expected 1 to " + MAX_RECEIPTS + " reversal receipts");
      }
      receipts = new ArrayList<>(receipts);
      var ids = new LinkedHashSet<String>();
      for (Receipt receipt : receipts) {
        if (receipt == null || !ids.add(receipt.id()) || !ids.add(receipt.rollsBack())) {
          throw new IllegalArgumentException("Expected distinct reversal and apply receipt ids");
        }
      }
      receipts = List.copyOf(receipts);
    }
  }

  /// A cell coordinate in the compared dimension.
  record At(int x, int y, int z) {}

  /// The tick records the start of the earliest saved read. Only sent reversals supply a time
  /// bound, using the latest selected finish tick. Ticks from different servers are incomparable.
  /// Compared includes different. Left counts positions intentionally left alone in the checked
  /// receipts, including completed index-only reversals at the end of the selection. An all-left
  /// result compares zero cells and establishes no match. Examples are a deterministic sample of
  /// differences.
  record Compared(
      String dimension, long tick, long compared, long different, long left, List<At> examples)
      implements RestorationComparison {
    /// Maximum size of the sample regardless of the number of differences.
    public static final int MAX_EXAMPLES = 8;

    /// Freezes a sample whose size and distinct positions are consistent with the counts.
    public Compared {
      if (!ResourceLocation.isValid(dimension)) {
        throw new IllegalArgumentException("Invalid dimension");
      }
      examples = List.copyOf(examples);
      if (tick < 0
          || compared < 0
          || different < 0
          || different > compared
          || left < 0
          || compared > Integer.MAX_VALUE - left) {
        throw new IllegalArgumentException("Invalid comparison counts or tick");
      }
      if ((different > 0 && examples.isEmpty())
          || examples.size() > Math.min(different, MAX_EXAMPLES)
          || new LinkedHashSet<>(examples).size() != examples.size()) {
        throw new IllegalArgumentException("Invalid sample of differing positions");
      }
    }
  }

  /// The saved evidence could not support a comparison.
  record Unavailable(Reason reason) implements RestorationComparison {
    /// An unavailable comparison always explains which evidence was insufficient.
    public Unavailable {
      Objects.requireNonNull(reason);
    }
  }

  /// The evidence needed to produce a complete comparison.
  enum Reason {
    RECEIPTS,
    SNAPSHOT,
    DIMENSION,
    EARLY,
    COVERAGE,
    OVERLAP,
    LIMIT,
    UNREADABLE
  }

  private static void requireMatch(Pattern pattern, String value, String member) {
    if (value == null || !pattern.matcher(value).matches()) {
      throw new IllegalArgumentException("Invalid " + member);
    }
  }
}
