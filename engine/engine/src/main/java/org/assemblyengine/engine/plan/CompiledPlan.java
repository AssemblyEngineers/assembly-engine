package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.cells.ClaimPlan;
import org.assemblyengine.engine.plan.compose.WriteCell;

/// A plan that is placed, ordered, staged and diagnosed, before any of its bytes exist. Both
/// callers of a compile share it: an editor reads its findings and stops here, and publication, or
/// a caller that wants the plan's bytes, asks for [#files], which serializes and hashes the plan.
///
/// The findings are final once this exists. Producing the files raises no finding and no refusal,
/// so an editor sees exactly the findings, in the same order and with the same downgrades, that the
/// published plan carries.
final class CompiledPlan {
  private final PlanFiles.Source source;
  private final PlanFiles.Planning planning;
  private final Downgrades downgrades;
  private final String engineBuild;
  private final List<Finding> findings;

  /// Private, so the downgrades are always the ones [#of] works out from the planning.
  private CompiledPlan(
      PlanFiles.Source source,
      PlanFiles.Planning planning,
      Downgrades downgrades,
      String engineBuild,
      List<Finding> findings) {
    this.source = source;
    this.planning = planning;
    this.downgrades = downgrades;
    this.engineBuild = engineBuild;
    this.findings = findings;
  }

  /// Applies the site's downgrades to what the source planned to, by the engine build
  /// `engineBuild`, which only the plan's bytes record.
  ///
  /// @throws EngineFault when the data files read are not the ones the site names, in its order,
  ///   since the model hash and the manifest would then vouch for other bytes than the lowerers
  ///   read
  static CompiledPlan of(PlanFiles.Source source, PlanFiles.Planning planning, String engineBuild) {
    List<String> read = source.data().stream().map(Site.ModelFile::path).toList();
    var layout = source.layout();
    List<String> expected =
        source.site().dataFiles().stream()
            .map(path -> layout == null ? path : SiteDirectory.dataPath(layout, path))
            .sorted(CodePointOrder.INSTANCE)
            .toList();
    if (!expected.equals(read)) {
      throw new EngineFault(
          "data-files-are-the-named-ones",
          "the data files read are not the ones the assembly names");
    }
    Downgrades downgrades =
        Downgrades.of(source.site(), planning.planned().findings(), source::element);
    return new CompiledPlan(source, planning, downgrades, engineBuild, downgrades.findings());
  }

  /// Binding warnings inform the author without entering the plan's serialized evidence.
  CompiledPlan withWarnings(List<Finding> warnings) {
    var all = new ArrayList<>(findings);
    all.addAll(warnings);
    return new CompiledPlan(
        source, planning, downgrades, engineBuild, SiteCheck.orderedByMessage(all));
  }

  /// The compiled site, whose protections the plan is published with.
  Site site() {
    return source.site();
  }

  /// The findings the plan carries, the downgraded ones and `AE5470` included, by path, line,
  /// column, code, cause and member name, and then by message.
  List<Finding> findings() {
    return findings;
  }

  /// The findings whose severity the site's downgrade blocks changed.
  Set<Finding> downgraded() {
    return downgrades.downgraded();
  }

  /// Use the same decision as the manifest, including the site's downgrades.
  boolean blocking() {
    return downgrades.blocking();
  }

  /// Serializes and hashes the plan: every file of its directory and its plan id. Each call does
  /// the work again and gives the same bytes.
  PlanFiles.Built files() {
    var built = PlanFiles.of(source, planning, downgrades, engineBuild);
    return new PlanFiles.Built(
        built.planId(), built.files(), findings, built.downgraded(), built.snapshot());
  }

  /// Preserve the local diagnostics and reports, using the checked shared cells for the plan.
  PlanFiles.Built sharedFiles(ClaimPlan claims, List<List<WriteCell>> units) {
    return PlanFiles.shared(source, planning, downgrades, engineBuild, claims, units);
  }
}
