package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignRewrite;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.DesignPrinter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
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
    var added = new ArrayList<Finding>();
    for (Finding finding : edited.findings()) {
      if (!held.remove(said(finding))) added.add(finding);
    }
    if (!added.isEmpty()) return first(added, files);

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

  /// A new finding and where it stands among the changes: the index of the change it comes from and
  /// the member of that change's block it is placed in, or nothing.
  private record Blamed(Finding finding, int change, String member) {}

  /// The block and member of a changed file that hold a position, either of them nothing.
  private record Spot(String block, String member) {}

  /// Why the new findings refuse the changes: the one that comes first by the order of the changes
  /// in the solution and then by member name in code point order.
  private String first(List<Finding> added, List<DesignRewrite.File> files) {
    var order =
        Comparator.comparingInt(Blamed::change)
            .thenComparing(Blamed::member, CodePointOrder.INSTANCE);
    Blamed first = added.stream().map(finding -> blame(finding, files)).min(order).orElseThrow();
    String label =
        first.change() < request.changes().size()
            ? request.changes().get(first.change()).label(request.element().name())
            : labels();
    return label + ": " + said(first.finding());
  }

  /// A finding comes from the change whose block it names or is placed in. One that does neither
  /// comes from every change, and stands after those that one change accounts for.
  private Blamed blame(Finding finding, List<DesignRewrite.File> files) {
    String solved = request.element().name();
    var blocks = request.changes().stream().map(change -> change.block(solved)).toList();
    Spot spot =
        finding.place() instanceof Place.Position position
            ? spot(position, files)
            : new Spot("", "");
    int named = finding instanceof Finding.Named of ? blocks.indexOf(of.name()) : -1;
    int change = named >= 0 ? named : blocks.indexOf(spot.block());
    if (change < 0) return new Blamed(finding, blocks.size(), "");
    String member = spot.block().equals(blocks.get(change)) ? spot.member() : "";
    return new Blamed(finding, change, member);
  }

  /// Where a position is in the files as the changes leave them.
  private static Spot spot(Place.Position position, List<DesignRewrite.File> files) {
    for (var file : files) {
      if (!file.path().equals(position.path())) continue;
      var read = SourceReader.read(file.path(), file.after().bytes());
      if (!(read instanceof Outcome.Done<Parsed> done)) continue;
      var source = done.value().source();
      for (var block : done.value().blocks()) {
        int first = source.lineColumn(block.type().offset()).line();
        int last = source.lineColumn(block.end()).line();
        if (position.line() < first || position.line() > last) continue;
        String held = "";
        for (var entry : block.body().entries()) {
          if (entry instanceof Syntax.Member member
              && !after(source.lineColumn(member.name().offset()), position)) {
            held = member.name().text();
          }
        }
        return new Spot(block.name().text(), held);
      }
    }
    return new Spot("", "");
  }

  private static boolean after(SourceText.LineColumn start, Place.Position position) {
    return start.line() > position.line()
        || (start.line() == position.line() && start.column() > position.column());
  }

  private String labels() {
    String solved = request.element().name();
    return String.join(
        ", ", request.changes().stream().map(change -> change.label(solved)).toList());
  }
}
