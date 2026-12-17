package org.assemblyengine.engine.command;

import java.util.List;
import org.assemblyengine.engine.core.Finding;

/// How `ae apply` ended: the plan applied, a dry run that nothing refused, or refused with the
/// findings that say why. A refusal is a result, not an exception.
public sealed interface ApplyOutcome
    permits ApplyOutcome.Applied,
        ApplyOutcome.Staged,
        ApplyOutcome.Rehearsed,
        ApplyOutcome.Refused {
  /// The transaction ended `done` and its receipt is `done`.
  ///
  /// @param planId the plan that was applied
  /// @param receiptId the receipt's id
  /// @param path the receipt's directory relative to the site, with `/` between names
  /// @param cells the count of cells in the receipt's request
  record Applied(String planId, String receiptId, String path, long cells)
      implements ApplyOutcome {}

  /// A plan made with `--stage` that apply sent stages of, in order: the stages whose transactions
  /// ended `done`, and why the next stage was not sent when one was not.
  ///
  /// @param planId the plan that was applied
  /// @param sent the stages this run sent that ended `done` and were merged into the index, in
  ///   order; at least one, since a run that sends none is [Refused]
  /// @param findings what stopped the run at the stage after them; empty when every stage that was
  ///   unapplied is now applied
  record Staged(String planId, List<Sent> sent, List<Finding> findings) implements ApplyOutcome {
    /// Copies the stages and the findings.
    public Staged {
      sent = List.copyOf(sent);
      findings = List.copyOf(findings);
    }
  }

  /// A stage whose transaction ended `done`.
  ///
  /// @param stage the stage's index in `stages.json`
  /// @param receiptId the stage receipt's id
  /// @param path the receipt's directory relative to the site, with `/` between names
  /// @param cells the count of cells in the receipt's request
  record Sent(int stage, String receiptId, String path, long cells) {}

  /// A dry run that no step before step 7 refused, which changed nothing.
  ///
  /// @param planId the plan the dry run checked
  /// @param cells the count of the cells in the plan's units
  record Rehearsed(String planId, long cells) implements ApplyOutcome {}

  /// The apply did not succeed. A refusal at step 1, 2 or before the receipt is prepared leaves no
  /// trace in any site. A refusal after that has a receipt, which a finding names by its place:
  /// `failed` when the transaction's end, a refusal that reserves no key or `key_used` is known,
  /// and `prepared` when the key's fate is unknown. A `done` receipt whose merge into the ownership
  /// index the index refuses stays `done` without `index`, and the `AE5003` finding is placed in
  /// the index.
  ///
  /// @param findings what refused the apply, at least one
  record Refused(List<Finding> findings) implements ApplyOutcome {
    /// Copies the findings and requires a reason for the refusal.
    public Refused {
      findings = List.copyOf(findings);
      if (findings.isEmpty()) {
        throw new IllegalArgumentException("a refusal has no findings");
      }
    }
  }
}
