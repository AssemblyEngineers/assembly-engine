package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.language.DesignPrinter;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.DesignLinks;
import org.assemblyengine.engine.solve.DesignRewrite;
import org.assemblyengine.engine.solve.StaleOrder;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Judges the changes of a solve or a survey by binding the site they leave, under the captured
/// components, and comparing it with the captured site.
public final class DesignCheck {
  private static final String NOT_LOADED = "design edits: the captured components cannot be loaded";

  private final Path site;
  private final @Nullable WorldView layout;
  private final DesignRewrite.Request request;
  private final Kinds kinds;
  private final Loaded components;
  private final ComponentRegistry.CapturedGeneration generation;
  private final FamilyDeclarations families;
  private final @Nullable Registry registry;
  private final Map<String, byte[]> designs = new LinkedHashMap<>();
  private final Map<String, byte[]> data = new LinkedHashMap<>();
  private final SiteCheck.Inspection original;

  /// Holds what binding the site under the captured components reads.
  private DesignCheck(
      Path site,
      DesignRewrite.Request request,
      ComponentRegistry.CapturedGeneration generation,
      @Nullable Registry registry,
      @Nullable WorldView layout)
      throws EngineIoException {
    this.site = site;
    this.layout = layout;
    this.request = request;
    this.generation = generation;
    this.components = generation.loaded();
    this.kinds = components.kinds();
    this.families = Planner.declarationsOf(components.families());
    this.registry = registry;
    request.sources().forEach((path, source) -> designs.put(path, source.bytes()));
    request.authoring().data().forEach((path, source) -> data.put(local(path), source.bytes()));
    addOpenKits(data);
    this.original = inspect(designs, data);
  }

  /// The files the changes rewrite, or why the changes are refused: a change that cannot be made, a
  /// finding of syntax, binding or form that the captured site does not have, or a solved file that
  /// the edited site would call stale. The data files of a survey are judged first: where each
  /// would be, and then each kit among them, whether or not anything names it.
  public static DesignRewrite check(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    var layout = layout(site, request);
    if (request.origin() instanceof DesignRewrite.Origin.Surveyed survey) {
      var files =
          survey.data().stream()
              .sorted(Comparator.comparing(DesignRewrite.DataFile::path, CodePointOrder.INSTANCE))
              .toList();
      String refusal = refusedPaths(site, layout, request, files);
      if (refusal.isEmpty()) refusal = refusedKits(request, files);
      if (!refusal.isEmpty()) return new DesignRewrite.Refused(refusal);
    }
    return printed(site, request, layout);
  }

  /// A world capture must resolve to its original root before any proposed edit is inspected.
  private static @Nullable WorldView layout(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    if (!request.sources().containsKey("world.ae")) return null;
    try {
      return OpenedWorld.readCapture(site, request.sources().keySet());
    } catch (java.io.IOException failure) {
      throw new EngineIoException("world.ae", "opening the captured world", failure);
    }
  }

  /// Why the first of the data files that cannot be written is refused, or nothing. Each has to
  /// leave room for the open documents and for the other data files.
  private static String refusedPaths(
      Path site,
      @Nullable WorldView layout,
      DesignRewrite.Request request,
      List<DesignRewrite.DataFile> files)
      throws EngineIoException {
    var open = new ArrayList<String>();
    String prefix = layout == null ? "" : layout.assembly() + "/";
    for (String path : request.open().keySet()) {
      if (path.startsWith(prefix)) open.add(path.substring(prefix.length()));
    }
    for (int index = 0; index < files.size(); index++) {
      var others = new ArrayList<>(open);
      for (int other = 0; other < files.size(); other++) {
        if (other != index) others.add("data/" + files.get(other).path());
      }
      String path = files.get(index).path();
      // Before any refusal that quotes the path, which the job's report could not hold.
      String unwritable = DesignPrinter.refusedText(path);
      if (!unwritable.isEmpty()) return "a data file: " + unwritable;
      String refusal =
          SiteDirectory.refusedDataFile(
              layout == null ? site : layout.assemblyRoot(), others, path);
      if (!refusal.isEmpty()) return "data/" + path + ": " + refusal;
    }
    return "";
  }

  /// Why the first kit that has a finding is refused, or nothing.
  private static String refusedKits(
      DesignRewrite.Request request, List<DesignRewrite.DataFile> files) throws EngineIoException {
    var kits = files.stream().filter(file -> Formatter.isKit(file.path())).toList();
    if (kits.isEmpty()) return "";
    var constraints = request.authoring().constraints().orElseThrow();
    var generation = CapturedRegistration.generation(request.load(), request.metadata());
    if (generation.isEmpty()) return NOT_LOADED;
    var families = Planner.declarationsOf(generation.orElseThrow().loaded().families());
    var registry = CapturedPhysics.capturedRegistry(constraints.registry().orElse(null));
    for (var kit : kits) {
      String path = "data/" + kit.path();
      if (KitReader.read(path, kit.bytes().bytes(), registry, families)
          instanceof Outcome.Refused<Kit> refused) {
        return path + ": " + said(SiteCheck.ordered(refused.findings()).getFirst());
      }
    }
    return "";
  }

  /// Apply only the proposed members, before the solver has supplied any files or additions.
  public static SolvedBinding projectMembers(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    if (!(request.origin() instanceof DesignRewrite.Origin.Solved solve)
        || !solve.files().isEmpty()
        || request.changes().size() != 1
        || !(request.changes().getFirst() instanceof DesignChange.Members)) {
      throw new IllegalArgumentException("a proposed view needs exactly one member edit");
    }
    var layout = layout(site, request);
    var prepared = prepare(site, request, layout);
    if (prepared.printed() instanceof DesignRewrite.Refused refused)
      throw new IllegalArgumentException(refused.reason());
    var check = prepared.check().orElseThrow(() -> new IllegalArgumentException(NOT_LOADED));
    var files = ((DesignRewrite.Written) prepared.printed()).files();
    var inspected = check.inspectChanges(files);
    String refusal = check.refusal(inspected, files);
    if (!refusal.isEmpty()) throw new IllegalArgumentException(refusal);
    var sources = new LinkedHashMap<>(request.sources());
    files.forEach(file -> sources.put(file.path(), file.after()));
    return check.binding(inspected.edited(), sources);
  }

  /// A refusal can be established from written syntax alone, even without a retained registration.
  private record Prepared(Optional<DesignCheck> check, DesignRewrite printed) {}

  /// Use the original expansion to reserve generated names before printing any changes.
  private static Prepared prepare(
      Path site, DesignRewrite.Request request, @Nullable WorldView layout)
      throws EngineIoException {
    var generation = CapturedRegistration.generation(request.load(), request.metadata());
    if (generation.isEmpty()) {
      return new Prepared(Optional.empty(), DesignPrinter.print(site, request, layout));
    }
    var constraints = request.authoring().constraints().orElseThrow();
    var check =
        new DesignCheck(
            site,
            request,
            generation.orElseThrow(),
            CapturedPhysics.capturedRegistry(constraints.registry().orElse(null)),
            layout);
    var generated =
        check.original.boundSite().map(bound -> bound.expansion().generated()).orElse(Map.of());
    return new Prepared(Optional.of(check), DesignPrinter.print(site, request, layout, generated));
  }

  /// Prints the changes into the captured design files and judges the site they leave.
  private static DesignRewrite printed(
      Path site, DesignRewrite.Request request, @Nullable WorldView layout)
      throws EngineIoException {
    if (request.changes().isEmpty()
        && !(request.origin() instanceof DesignRewrite.Origin.Solved solve
            && solve.links().isPresent())) {
      return DesignPrinter.print(site, request, layout);
    }
    var prepared = prepare(site, request, layout);
    var printed = prepared.printed();
    if (!(printed instanceof DesignRewrite.Written written)) {
      return printed;
    }
    if (written.files().isEmpty()
        && !(request.origin() instanceof DesignRewrite.Origin.Solved solve
            && solve.links().isPresent())) {
      return printed;
    }
    if (prepared.check().isEmpty()) return new DesignRewrite.Refused(NOT_LOADED);
    var check = prepared.check().orElseThrow();
    var inputs =
        CapturedPhysics.prepare(check.generation, request.authoring().constraints().orElseThrow());
    if (inputs.isEmpty()) return new DesignRewrite.Refused(NOT_LOADED);
    return check.judge(written.files(), inputs.orElseThrow().world());
  }

  /// Both inspections share a capture of the data files, with any replacement files applied.
  private record Inspected(
      SiteCheck.Inspection captured, SiteCheck.Inspection edited, Map<String, byte[]> data) {}

  /// Both the proposed view and the finished solution must bind against the captured design.
  private Inspected inspectChanges(List<DesignRewrite.File> files) throws EngineIoException {
    files.forEach(file -> designs.put(file.path(), file.after().bytes()));
    switch (request.origin()) {
      case DesignRewrite.Origin.Solved solve ->
          solve.files().forEach(file -> data.put(file.path(), file.envelope().bytes()));
      case DesignRewrite.Origin.Surveyed survey ->
          survey.data().forEach(file -> data.put("data/" + file.path(), file.bytes().bytes()));
    }
    return new Inspected(original, inspect(designs, data), data);
  }

  /// Only a new finding or an unbound design prevents a proposal.
  private String refusal(Inspected inspected, List<DesignRewrite.File> files) {
    var captured = inspected.captured();
    var edited = inspected.edited();
    var held = new ArrayList<String>();
    captured.findings().forEach(finding -> held.add(said(finding)));
    var added = new ArrayList<Finding>();
    for (Finding finding : edited.findings()) {
      if (!held.remove(said(finding))) added.add(finding);
    }
    if (!added.isEmpty()) return first(added, files);

    if (edited.boundSite().isEmpty()) return labels() + ": the edited assembly does not bind";
    return "";
  }

  /// Checks the printed design and binds its added rows before any artifacts are staged.
  private DesignRewrite judge(List<DesignRewrite.File> files, CapturedWorld world)
      throws EngineIoException {
    var inspected = inspectChanges(files);
    String refusal = refusal(inspected, files);
    if (!refusal.isEmpty()) return new DesignRewrite.Refused(refusal);
    var captured = inspected.captured();
    var edited = inspected.edited();
    var data = inspected.data();
    if (!(request.origin() instanceof DesignRewrite.Origin.Solved solve)) {
      return new DesignRewrite.Written(files);
    }
    if (captured.boundSite().isEmpty())
      return new DesignRewrite.Refused(subject() + " has no captured design to check");
    var original =
        Planner.solvedBinding(
            captured, request.metadata(), captured.boundSite().orElseThrow(), components, layout);
    var binding =
        Planner.solvedBinding(
            edited, request.metadata(), edited.boundSite().orElseThrow(), components, layout);
    var loop = StaleOrder.loopReason(original, binding);
    if (loop.isPresent()) return new DesignRewrite.Refused(labels() + ": " + loop.orElseThrow());
    refusal = queriedAddition(solve, captured, data);
    if (refusal.isEmpty()) refusal = stale(solve, edited, binding, data, world);
    if (!refusal.isEmpty()) return new DesignRewrite.Refused(refusal);
    if (solve.links().isEmpty()) return new DesignRewrite.Written(files);
    return checkedLinks(files, solve.links().orElseThrow(), captured, edited);
  }

  /// Compare the captured and edited designs using the same declarations and namespace that the
  /// printer used. A new row can only come from a printed addition.
  private DesignRewrite checkedLinks(
      List<DesignRewrite.File> files,
      DesignLinks.Proposal proposal,
      SiteCheck.Inspection captured,
      SiteCheck.Inspection edited) {
    if (captured.boundSite().isEmpty())
      return new DesignRewrite.Refused(subject() + " has no captured design to check");
    var after = new LinkedHashMap<>(request.sources());
    files.forEach(file -> after.put(file.path(), file.after()));
    try {
      var checked = proposal.check(binding(captured, request.sources()), binding(edited, after));
      return new DesignRewrite.Written(files, Optional.of(checked));
    } catch (IllegalArgumentException refused) {
      return new DesignRewrite.Refused(
          subject() + " cannot verify design conditions, " + refused.getMessage());
    }
  }

  /// Include named kernel blocks and library names in the namespace used by reservations.
  private EditorResult.SolvedBinding binding(
      SiteCheck.Inspection inspection, Map<String, EditorResult.Source> sources) {
    var bound =
        Planner.solvedBinding(
            inspection,
            request.metadata(),
            inspection.boundSite().orElseThrow(),
            components,
            layout);
    return new EditorResult.SolvedBinding(
            bound.metadata(),
            bound.uses(),
            bound.constraints(),
            bound.elements(),
            bound.settings(),
            bound.ownDigests(),
            bound.requires(),
            DesignPrinter.names(
                sources, layout, libraries(), inspection.boundSite().orElseThrow().expansion()))
        .withCalculations(bound.calculations());
  }

  /// A new peer can be outside every query box. The proposal rule applies to the whole kind, while
  /// an existing name of that kind has already been treated as a no-op by the printer.
  private String queriedAddition(
      DesignRewrite.Origin.Solved solve, SiteCheck.Inspection captured, Map<String, byte[]> data) {
    if (request.changes().stream().noneMatch(DesignChange.NewElement.class::isInstance)) return "";
    var envelopes =
        solve.files().stream()
            .map(file -> SolvedData.read(Objects.requireNonNull(data.get(file.path()))))
            .flatMap(Optional::stream)
            .toList();
    var names = new LinkedHashSet<String>();
    captured.elements().orElseThrow().forEach(element -> names.add(localName(element.name())));
    for (var change : request.changes()) {
      if (!(change instanceof DesignChange.NewElement added) || names.contains(added.name()))
        continue;
      for (var envelope : envelopes) {
        if (envelope
                .values()
                .filter(saved -> saved.asked(added.component(), added.kind()))
                .isPresent()
            || envelope
                .selections()
                .filter(saved -> saved.asked(added.component(), added.kind()))
                .isPresent()
            || envelope
                .proposed()
                .filter(saved -> saved.asked(added.component(), added.kind()))
                .isPresent()) {
          return added.label(subject()) + ": the solver asked for peers of " + added.kind();
        }
      }
    }
    return "";
  }

  /// Why the edited site would call a proposed solved file stale, or nothing.
  private String stale(
      DesignRewrite.Origin.Solved solve,
      SiteCheck.Inspection edited,
      SolvedBinding binding,
      Map<String, byte[]> data,
      CapturedWorld world)
      throws EngineIoException {
    var bound = edited.boundSite().orElseThrow();
    var facts = SolvedPreflight.editorFacts(bound, data, binding, world, Set.of(), layout);
    var states = facts.getOrDefault(localName(solve.element().name()), Map.of());
    for (var file : solve.files()) {
      var record =
          SolvedData.read(Objects.requireNonNull(data.get(file.path())))
              .flatMap(SolvedData.Envelope::values);
      if (record.isEmpty()) continue;
      for (var pair : record.orElseThrow().sources()) {
        String producer = ((JsonString) pair.elements().getFirst()).value();
        String member = ((JsonString) pair.elements().getLast()).value();
        if (facts.getOrDefault(localName(producer), Map.of()).get(member) != SolveState.CURRENT) {
          return valueEditLabels()
              + " puts "
              + producer
              + " out of date. This change is not supported yet.";
        }
      }
    }
    boolean current =
        solve.files().stream().allMatch(file -> states.get(file.member()) == SolveState.CURRENT);
    return current
        ? ""
        : labels()
            + ": the solved file would be stale in the edited design, "
            + "which no longer gives what the solver read";
  }

  /// Adds each open kit that the captured data lacks, as an editor compile reads it: by its open
  /// text in place of the file, so a kit that a change names for the first time is judged by what
  /// the editor shows. A document with no file yet adds nothing, and a member that names it is
  /// refused as one that names a missing file.
  private void addOpenKits(Map<String, byte[]> data) throws EngineIoException {
    List<String> libraries = libraries();
    for (var open : request.open().entrySet()) {
      String path = local(open.getKey());
      Path root = dataRoot(path);
      if (!data.containsKey(path)
          && SiteDirectory.isKitOf(root, libraries, path)
          && SiteDirectory.isDataFile(root, libraries, path)) {
        data.put(path, SiteDirectory.openKitText(root, path, open.getValue().bytes()));
      }
    }
  }

  private List<String> libraries() {
    return List.copyOf(kinds.libraries().keySet());
  }

  /// Keep locked libraries at their world paths while resolving ordinary data within the assembly.
  private String local(String path) {
    var world = layout;
    if (world == null || !path.startsWith(world.assembly() + "/data/")) return path;
    return path.substring(world.assembly().length() + 1);
  }

  private Path dataRoot(String path) {
    var world = layout;
    return world != null && path.startsWith("data/") ? world.assemblyRoot() : site;
  }

  private String localName(String name) {
    return layout == null ? name : layout.scope().local(name);
  }

  /// Runs the language's stages and the kit check on designs, with the captured data standing for
  /// the files it holds. A data file that nothing captured is looked for on disk.
  private SiteCheck.Inspection inspect(Map<String, byte[]> designs, Map<String, byte[]> data)
      throws EngineIoException {
    List<String> libraries = libraries();
    var solved =
        data.keySet().stream()
            .filter(SolvedFiles::reserved)
            .sorted(CodePointOrder.INSTANCE)
            .map(path -> new SolvedFiles.Entry(path, true, ""))
            .toList();
    java.util.function.Predicate<String> present =
        path ->
            data.containsKey(path)
                || (!SolvedFiles.reserved(path)
                    && SiteDirectory.isDataFile(dataRoot(path), libraries, path));
    var inspection =
        layout == null
            ? SiteCheck.inspect(designs, kinds, present, solved)
            : SiteCheck.inspect(layout, designs, kinds, present, solved);
    var kits = SiteKits.read(site, inspection, data, registry, families, layout).inspection();
    return kits.equals(inspection) ? inspection : both(inspection, kits);
  }

  /// The form findings and the kit findings together. The kit step gives its own in place of the
  /// others, which would let the fault of a later change hide that of an earlier one.
  private static SiteCheck.Inspection both(SiteCheck.Inspection form, SiteCheck.Inspection kits) {
    var findings = new ArrayList<>(form.findings());
    findings.addAll(kits.findings());
    return new SiteCheck.Inspection(
        SiteCheck.ordered(findings),
        form.boundSite(),
        form.elements(),
        form.settings(),
        form.uses());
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
            ? request.changes().get(first.change()).label(subject())
            : unaccounted(first.finding());
    return label + ": " + said(first.finding());
  }

  /// What a refusal calls a finding that no one change accounts for. A survey can add too many
  /// elements to list them all, so its finding goes by the file it is in.
  private String unaccounted(Finding finding) {
    if (request.origin() instanceof DesignRewrite.Origin.Solved) return labels();
    return finding.place() instanceof Place.Position position ? position.path() : "the proposal";
  }

  /// The name of the element being solved, which a change to it is labeled with. A survey solves
  /// none and makes no change to one.
  private String subject() {
    return request.origin() instanceof DesignRewrite.Origin.Solved solve
        ? solve.element().name()
        : "";
  }

  /// A finding comes from the change whose block it is placed in, or, placed in none of them, from
  /// the one whose block it names. A name comes second because it can be that of a member, and a
  /// name in a kit's finding is never that of a block. A finding that neither accounts for comes
  /// from every change, and stands after those that one change accounts for.
  private Blamed blame(Finding finding, List<DesignRewrite.File> files) {
    String solved = subject().isEmpty() ? "" : localName(subject());
    var blocks = request.changes().stream().map(change -> change.block(solved)).toList();
    Spot spot =
        finding.place() instanceof Place.Position position
            ? spot(position, files)
            : new Spot("", "");
    int placed = blocks.indexOf(spot.block());
    boolean inKit =
        finding.place() instanceof Place.Position position && Formatter.isKit(position.path());
    int change =
        placed < 0 && !inKit && finding instanceof Finding.Named of
            ? blocks.indexOf(of.name())
            : placed;
    if (change < 0) return new Blamed(finding, blocks.size(), "");
    String member = spot.block().equals(blocks.get(change)) ? spot.member() : "";
    return new Blamed(finding, change, member);
  }

  /// Where a position is in the files as the changes leave them.
  private static Spot spot(Place.Position position, List<DesignRewrite.File> files) {
    for (var file : files) {
      if (!file.path().equals(position.path())) continue;
      var read = SourceReader.readDesign(file.path(), file.after().bytes());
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

  /// Name new elements in the same namespace as the producer in a value refusal.
  private String valueEditLabels() {
    var world = layout;
    if (world == null) return labels();
    return String.join(
        ", ",
        request.changes().stream()
            .map(change ->
                change instanceof DesignChange.NewElement added
                    ? "new " + added.kind() + " " + world.scope().qualify(added.name())
                    : change.label(subject()))
            .toList());
  }

  private String labels() {
    String solved = subject();
    return String.join(
        ", ", request.changes().stream().map(change -> change.label(solved)).toList());
  }
}
