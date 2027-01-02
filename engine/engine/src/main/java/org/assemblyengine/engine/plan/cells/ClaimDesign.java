package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.jspecify.annotations.Nullable;

/// The result of checking and lowering one design, before ownership, rules or publication.
public record ClaimDesign(
    CellPlanner.SiteInput input,
    CellPlanner.Stored stored,
    FamilyDeclarations families,
    Conditions conditions,
    Map<String, Map<String, SolveState>> solved,
    Inputs inputs) {

  /// Keep the complete inventory, including missing inputs and reserved directory entries,
  /// independently of the positions that survive projection.
  public record Inputs(List<EditorResult.Input> files, List<SolvedFiles.Entry> reserved) {
    /// Keep the captured inventory fixed once a design enters the comparison.
    public Inputs {
      files = List.copyOf(files);
      reserved = List.copyOf(reserved);
    }

    /// Bind the inputs even when an edit leaves all protection boxes unchanged.
    public Fingerprint fingerprint() {
      return ClaimInventory.fingerprint(this);
    }
  }

  /// A placement only needs the lowered design. A shared capture supplies its inventory too.
  public ClaimDesign(
      CellPlanner.SiteInput input,
      CellPlanner.Stored stored,
      FamilyDeclarations families,
      Conditions conditions,
      Map<String, Map<String, SolveState>> solved) {
    this(input, stored, families, conditions, solved, new Inputs(List.of(), List.of()));
  }

  /// Use the fingerprints of the same bytes that binding and lowering consumed.
  public ClaimDesign captured(Inputs evidence) {
    return new ClaimDesign(input, stored, families, conditions, solved, evidence);
  }

  /// A candidate must either supply complete evidence or stop the entire comparison.
  public static final class Refusal extends IOException {
    private static final long serialVersionUID = 1L;
    private final @Nullable String path;
    private final String reason;
    private final transient @Nullable List<Finding> findings;

    /// Keep the finding code and the assembly or path that requires attention together.
    public Refusal(String message) {
      this(message, List.of());
    }

    /// Keep original diagnostics available to a command that reports a failed design check.
    public Refusal(String message, List<Finding> findings) {
      super(withNextCommand(message));
      path = null;
      reason = message;
      this.findings = List.copyOf(findings);
    }

    /// Keep the file and its diagnosis separate for structured settlement findings.
    public Refusal(String path, String reason) {
      super(withNextCommand("AE4407 " + path + " " + reason));
      this.path = path;
      this.reason = reason;
      findings = List.of();
    }

    /// The original findings when an assembly failed the activation check.
    public List<Finding> findings() {
      return findings == null ? List.of() : findings;
    }

    /// The world-relative path when a reader identified the offending file.
    public Optional<String> path() {
      return Optional.ofNullable(path);
    }

    /// The reader's diagnosis before adding the finding code and path.
    public String reason() {
      return reason;
    }

    /// A reader may know the damaged file but have no assembly or operation to retry.
    private static String withNextCommand(String message) {
      if (!message.startsWith("AE4407 ")
          || message.contains("ae world ")
          || message.contains("ae plan ")) return message;
      return message + " Run ae world inspect to check the world.";
    }
  }

  /// An absent optional member can still lower successfully. A lowerer waiting for it cannot
  /// establish absence of a claim.
  public ClaimDesign requireFresh(OpenedWorld view) throws Refusal {
    for (var element : input.lowered()) {
      if (!(element instanceof Lowered.Unresolved refused)) continue;
      if (refused.causes().contains(Cause.UNKNOWN_GROUND)) {
        throw new Refusal(
            "AE4407 "
                + refused.element().place().path()
                + " "
                + view.scope().qualify(refused.element().name())
                + " has unknown_ground. "
                + "Capture the missing ground before planning again.");
      }
      var members = solved.getOrDefault(element.element().name(), Map.of());
      for (var member : members.entrySet()) {
        if (member.getValue() == SolveState.STALE
            || member.getValue() == SolveState.INVALID
            || (member.getValue() == SolveState.ABSENT
                && refused.causes().contains(Cause.ABSENT))) {
          throw refresh(
              view, view.scope().qualify(element.element().name()) + "." + member.getKey());
        }
      }
      if (refused.causes().contains(Cause.ABSENT)
          || refused.causes().contains(Cause.STALE)
          || refused.causes().contains(Cause.INVALID)) {
        throw refresh(view, view.scope().qualify(element.element().name()));
      }
    }
    return this;
  }

  private static Refusal refresh(OpenedWorld view, String target) {
    return missingSolution(view, "Solve " + target + ".");
  }

  /// Keep the exact element or file that needs solving alongside its assembly.
  public static Refusal missingSolution(OpenedWorld view, String instruction) {
    return missingSolution(view, instruction, List.of());
  }

  /// Retain the underlying data findings when a reserved solution file is missing.
  public static Refusal missingSolution(
      OpenedWorld view, String instruction, List<Finding> findings) {
    var code = "AE4403";
    return new Refusal(
        code
            + " "
            + view.assembly()
            + " needs a current solution. "
            + instruction
            + " Run ae solve --assembly "
            + view.assembly()
            + " --stale.",
        findings);
  }
}
