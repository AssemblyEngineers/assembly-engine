package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.DesignRewrite;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.DesignPrinter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Judges a solve's changes by binding the site they leave, under the captured components, and
/// comparing it with the captured site.
public final class DesignCheck {
  private final Path site;
  private final DesignRewrite.Request request;
  private final Kinds kinds;
  private final FamilyDeclarations families;
  private final @Nullable Registry registry;

  /// Holds what binding the site under the captured components reads.
  private DesignCheck(
      Path site, DesignRewrite.Request request, Loaded components, @Nullable Registry registry) {
    this.site = site;
    this.request = request;
    this.kinds = components.kinds();
    this.families = Planner.declarationsOf(components.families());
    this.registry = registry;
  }

  /// The files the changes rewrite, or why the changes are refused: a change that cannot be made, a
  /// finding of syntax, binding or form that the captured site does not have, or a solved file that
  /// the edited site would call stale.
  public static DesignRewrite check(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    DesignRewrite printed = DesignPrinter.print(site, request);
    if (!(printed instanceof DesignRewrite.Written written) || written.files().isEmpty()) {
      return printed;
    }
    var constraints = request.authoring().constraints().orElseThrow();
    var generation = CapturedRegistration.generation(request.load(), request.metadata());
    var inputs =
        generation.isEmpty()
            ? Optional.<CapturedSolverInputs>empty()
            : CapturedPhysics.prepare(generation.orElseThrow(), constraints);
    if (inputs.isEmpty()) {
      return new DesignRewrite.Refused("design edits: the captured components cannot be loaded");
    }
    var check =
        new DesignCheck(
            site,
            request,
            generation.orElseThrow().loaded(),
            CapturedPhysics.capturedRegistry(constraints.registry().orElse(null)));
    String refusal = check.judge(written.files(), inputs.orElseThrow().world());
    return refusal.isEmpty() ? written : new DesignRewrite.Refused(refusal);
  }

  /// Why the edited site refuses the changes, or nothing.
  private String judge(List<DesignRewrite.File> files, CapturedWorld world)
      throws EngineIoException {
    var designs = new LinkedHashMap<String, byte[]>();
    request.sources().forEach((path, source) -> designs.put(path, source.bytes()));
    var data = new LinkedHashMap<String, byte[]>();
    request.authoring().data().forEach((path, source) -> data.put(path, source.bytes()));
    var captured = inspect(designs, data);

    files.forEach(file -> designs.put(file.path(), file.after().bytes()));
    data.put(request.solved(), request.envelope().bytes());
    var edited = inspect(designs, data);

    var held = new ArrayList<String>();
    captured.findings().forEach(finding -> held.add(said(finding)));
    for (Finding finding : edited.findings()) {
      if (!held.remove(said(finding))) return blamed(finding, files) + ": " + said(finding);
    }

    if (edited.boundSite().isEmpty()) return labels() + ": the edited site does not bind";
    var bound = edited.boundSite().orElseThrow();
    var binding = Planner.solvedBinding(edited, request.metadata(), bound);
    var facts = SolvedPreflight.editorFacts(bound, data, binding, world);
    String member = request.solved().substring(request.solved().lastIndexOf('.') + 1);
    var state = facts.getOrDefault(request.element().name(), Map.of()).get(member);
    return state == SolveState.CURRENT
        ? ""
        : labels()
            + ": the solved file would be stale in the edited design, "
            + "which no longer gives what the solver read";
  }

  /// Runs the language's stages and the kit check on designs, with the captured data standing for
  /// the files it holds. A data file that nothing captured is looked for on disk.
  private SiteCheck.Inspection inspect(Map<String, byte[]> designs, Map<String, byte[]> data)
      throws EngineIoException {
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    var solved =
        data.keySet().stream()
            .filter(SolvedFiles::reserved)
            .sorted(CodePointOrder.INSTANCE)
            .map(path -> new SolvedFiles.Entry(path, true, ""))
            .toList();
    var inspection =
        SiteCheck.inspect(
            designs,
            kinds,
            path ->
                data.containsKey(path)
                    || (!SolvedFiles.reserved(path)
                        && SiteDirectory.isDataFile(site, libraries, path)),
            solved);
    return SiteKits.read(site, inspection, data, registry, families).inspection();
  }

  /// What a finding says, without where it is, since an edit moves lines.
  private static String said(Finding finding) {
    return finding.code().text() + " " + finding.cause().text() + ": " + finding.message();
  }

  /// The change a new finding comes from: the one whose block it names or is placed in, and every
  /// change when it does neither.
  private String blamed(Finding finding, List<DesignRewrite.File> files) {
    var byBlock = new LinkedHashMap<String, String>();
    String solved = request.element().name();
    for (DesignChange change : request.changes()) {
      byBlock.put(change.block(solved), change.label(solved));
    }
    if (finding instanceof Finding.Named named && byBlock.containsKey(named.name())) {
      return byBlock.get(named.name());
    }
    String placed =
        finding.place() instanceof Place.Position position
            ? byBlock.get(blockAt(position, files))
            : null;
    return placed != null ? placed : labels();
  }

  /// The name of the block of a changed file that holds a position, or nothing.
  private static String blockAt(Place.Position position, List<DesignRewrite.File> files) {
    for (var file : files) {
      if (!file.path().equals(position.path())) continue;
      var read = SourceReader.read(file.path(), file.after().bytes());
      if (!(read instanceof Outcome.Done<Parsed> done)) continue;
      var source = done.value().source();
      for (var block : done.value().blocks()) {
        int first = source.lineColumn(block.type().offset()).line();
        int last = source.lineColumn(block.end()).line();
        if (position.line() >= first && position.line() <= last) return block.name().text();
      }
    }
    return "";
  }

  private String labels() {
    String solved = request.element().name();
    return String.join(
        ", ", request.changes().stream().map(change -> change.label(solved)).toList());
  }
}
