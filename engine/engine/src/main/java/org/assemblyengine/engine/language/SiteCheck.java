package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// The entry for reading a site: runs the language's stages on a site's files, which are syntax,
/// binding, form and then the building of the [Site], and reports the findings of the first stage
/// that has any. World design syntax refusals also admit independent binding diagnostics.
///
/// The findings come back ordered, so the same files give the same list on any machine.
public final class SiteCheck {
  // Path, line, column, code, cause and, for an AE2003 finding, the name of its member, comparing
  // text by code point.
  private static final Comparator<Finding> ORDER =
      Comparator.comparing((Finding finding) -> path(finding.place()), CodePointOrder.INSTANCE)
          .thenComparingInt(finding -> line(finding.place()))
          .thenComparingInt(finding -> column(finding.place()))
          .thenComparing(finding -> finding.code().text(), CodePointOrder.INSTANCE)
          .thenComparing(finding -> finding.cause().text(), CodePointOrder.INSTANCE)
          .thenComparing(SiteCheck::member, CodePointOrder.INSTANCE);

  private SiteCheck() {}

  /// A bound design element and its source positions, counted in code points from one.
  public record BoundElement(
      String name,
      String kind,
      String component,
      Place.Position start,
      Place.Position end,
      Place.Position nameStart,
      Place.Position nameEnd,
      Map<String, EditorResult.Value> members,
      Optional<SourceChain> origin) {
    public BoundElement {
      members = Map.copyOf(members);
    }

    /// An element with no captured members.
    public BoundElement(
        String name,
        String kind,
        String component,
        Place.Position start,
        Place.Position end,
        Place.Position nameStart,
        Place.Position nameEnd) {
      this(name, kind, component, start, end, nameStart, nameEnd, Map.of(), Optional.empty());
    }
  }

  /// A language result and, once binding succeeds, the elements bound before form validation.
  public record Inspection(
      List<Finding> findings,
      Optional<Site> boundSite,
      Optional<List<BoundElement>> elements,
      List<EditorResult.Setting> settings,
      Optional<List<String>> uses,
      List<FieldNames.Open> open) {
    /// An inspection before the assembly's kits have been checked.
    public Inspection(
        List<Finding> findings,
        Optional<Site> boundSite,
        Optional<List<BoundElement>> elements,
        List<EditorResult.Setting> settings,
        Optional<List<String>> uses) {
      this(findings, boundSite, elements, settings, uses, List.of());
    }

    /// Keeps the bound model separate from findings that prevent lowering.
    public Inspection {
      findings = List.copyOf(findings);
      elements = elements.map(List::copyOf);
      settings = List.copyOf(settings);
      uses = uses.map(List::copyOf);
      open = List.copyOf(open);
    }

    /// Only a site that passed form checks can proceed to lowering.
    public Outcome<Site> outcome() {
      return findings.isEmpty()
          ? new Outcome.Done<>(boundSite.orElseThrow())
          : new Outcome.Refused<>(findings);
    }
  }

  /// Compiles a site given as the bytes of every file in it, by path relative to the site with `/`
  /// separators, binding it against the element kinds of its locked components: the site, or the
  /// findings of the first stage that has any, in the order [#ordered(List)] gives. Files the
  /// language does not read are ignored. `dataFile` says whether a path relative to the site, such
  /// as `data/road.json`, is a regular file of the site, and the compile reads no byte of a data
  /// file. The bound element positions are kept even when form validation refuses.
  public static Inspection inspect(
      Map<String, byte[]> files, Kinds kinds, Predicate<String> dataFile) {
    var reserved =
        files.keySet().stream()
            .filter(path -> path.startsWith("data/") || kinds.library(path).isPresent())
            .filter(
                path -> SolvedFiles.reserved(path) || path.equals(kinds.dataFile(path, "solved")))
            .sorted(CodePointOrder.INSTANCE)
            .map(path ->
                new SolvedFiles.Entry(path, SolvedFiles.reserved(path) && dataFile.test(path), ""))
            .toList();
    return inspect(files, kinds, dataFile, reserved);
  }

  /// Binds with the reserved directory inventory, including paths that are not regular files.
  public static Inspection inspect(
      Map<String, byte[]> files,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries) {
    List<Outcome<Parsed>> parsed =
        Language.files(files.keySet(), kinds.libraries().keySet()).stream()
            .map(path -> SourceReader.read(path, Objects.requireNonNull(files.get(path), path)))
            .toList();

    return inspect(null, parsed, kinds, dataFile, solvedEntries);
  }

  /// Compile the world-relative files selected by the assembly walk, preserving source spelling for
  /// editor positions and model hashes.
  public static Inspection inspect(
      WorldView layout,
      Map<String, byte[]> files,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries) {
    var paths =
        files.keySet().stream()
            .filter(path -> Language.worldFile(layout, kinds.libraries().keySet(), path))
            .sorted(CodePointOrder.INSTANCE)
            .toList();
    var parsed = new ArrayList<Outcome<Parsed>>();
    var complete = new ArrayList<Parsed>();
    var unavailable = new LinkedHashMap<String, List<Recovery.Unread>>();
    var findings = new ArrayList<Finding>();
    boolean headersValid = true;
    for (String path : paths) {
      var bytes = Objects.requireNonNull(files.get(path), path);
      var read = worldSource(layout, path, bytes);
      parsed.add(read);
      if (read instanceof Outcome.Done<Parsed> done) {
        complete.add(done.value());
      } else if (path.equals("world.ae") || path.equals(layout.assembly() + "/assembly.ae")) {
        headersValid = false;
        findings.addAll(((Outcome.Refused<Parsed>) read).findings());
      } else {
        var report =
            DesignRecovery.read(
                path, bytes, (parent, child) -> legalChild(kinds, layout, path, parent, child));
        findings.addAll(report.findings());
        report.parsed().ifPresent(complete::add);
        unavailable.put(path, report.unavailable());
      }
    }
    if (findings.isEmpty()) return inspect(layout, parsed, kinds, dataFile, solvedEntries);
    if (headersValid && !unavailable.isEmpty()) {
      findings.addAll(
          Binder.diagnostics(layout, complete, kinds, dataFile, solvedEntries, unavailable));
    }
    return new Inspection(
        ordered(findings), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
  }

  /// A potential child keeps its enclosing block ambiguous only in the supplying file's kits.
  private static boolean legalChild(
      Kinds kinds, WorldView layout, String path, String parent, String child) {
    return kinds.used(path, layout.uses()).stream()
        .flatMap(component -> kinds.nestedBlocks(component, parent).stream())
        .anyMatch(word -> word.word().text().equals(child));
  }

  /// Binding reports a bad box at its member. Recover the enclosing protection name from the same
  /// source so a caller can identify it without replacing the original diagnostic.
  public static Optional<String> protectionAt(Map<String, byte[]> designs, Place place) {
    if (!(place instanceof Place.Position at) || !designs.containsKey(at.path())) {
      return Optional.empty();
    }
    var read = SourceReader.readDesign(at.path(), Objects.requireNonNull(designs.get(at.path())));
    if (!(read instanceof Outcome.Done<Parsed> done)) return Optional.empty();
    var file = done.value();
    for (var block : file.blocks()) {
      if (BuiltIn.of(block.type().text()).orElse(null) != BuiltIn.PROTECTION) continue;
      var start = position(file.source(), block.type().offset());
      var end = position(file.source(), block.end());
      if (ORDER_POSITION.compare(start, at) <= 0 && ORDER_POSITION.compare(at, end) <= 0) {
        return Optional.of(block.name().text());
      }
    }
    return Optional.empty();
  }

  private static final Comparator<Place.Position> ORDER_POSITION =
      Comparator.comparingInt(Place.Position::line).thenComparingInt(Place.Position::column);

  /// The opened world fixes the two identities. The captured headers supply the editable fields.
  private static Outcome<Parsed> worldSource(WorldView layout, String path, byte[] bytes) {
    try {
      if (path.equals("world.ae")) {
        checkWorld(layout, bytes);
      } else if (path.equals(layout.assembly() + "/assembly.ae")) {
        assembly(layout, path, bytes);
      } else {
        return SourceReader.readDesign(path, bytes);
      }
      return SourceReader.read(path, bytes);
    } catch (Headers.Refusal invalid) {
      return new Outcome.Refused<>(List.of(invalid.finding));
    } catch (IllegalArgumentException invalid) {
      return new Outcome.Refused<>(
          List.of(
              new Finding.Plain(
                  Code.SYNTAX,
                  org.assemblyengine.engine.core.Cause.UNEXPECTED_CHARACTER,
                  new Place.WholeFile(path),
                  Objects.requireNonNull(invalid.getMessage()))));
    }
  }

  /// Only the opened world's identity can supply the component declarations.
  static void checkWorld(WorldView layout, byte[] bytes) {
    var world =
        layout instanceof OpenedWorld opened
            ? opened.capturedWorld(bytes)
            : Headers.world("world.ae", bytes);
    if (!world.name().equals(layout.world())) {
      throw new IllegalArgumentException("The world header changed during capture.");
    }
  }

  /// Validate the assembly header and its identity before using its dimension or bounds.
  static Headers.Assembly assembly(WorldView layout, String path, byte[] bytes) {
    var assembly = Headers.assemblyInDirectory(path, bytes);
    if (!assembly.name().equals(layout.assembly())) {
      throw new IllegalArgumentException("The assembly header changed during capture.");
    }
    return assembly;
  }

  /// A stage that fails prevents later stages from consuming incomplete bindings.
  private static Inspection inspect(
      @Nullable WorldView layout,
      List<Outcome<Parsed>> parsed,
      Kinds kinds,
      Predicate<String> dataFile,
      List<SolvedFiles.Entry> solvedEntries) {
    List<Finding> syntax =
        parsed.stream()
            .flatMap(file ->
                file instanceof Outcome.Refused<Parsed> r ? r.findings().stream() : Stream.empty())
            .toList();
    if (!syntax.isEmpty()) {
      return new Inspection(
          ordered(syntax), Optional.empty(), Optional.empty(), List.of(), Optional.empty());
    }

    List<Parsed> valid =
        parsed.stream()
            .flatMap(file ->
                file instanceof Outcome.Done<Parsed> done
                    ? Stream.of(done.value())
                    : Stream.empty())
            .toList();
    Outcome<BoundSite> binding =
        layout != null
            ? Binder.bindWorld(layout, valid, kinds, dataFile, solvedEntries)
            : Binder.bind(valid, kinds, dataFile, solvedEntries);
    if (binding instanceof Outcome.Refused<BoundSite> refused) {
      return new Inspection(
          ordered(refused.findings()),
          Optional.empty(),
          Optional.empty(),
          List.of(),
          Optional.empty());
    }

    BoundSite bound = ((Outcome.Done<BoundSite>) binding).value();
    var ends = BindingProjection.ends(bound.files());
    Site site = Sites.of(bound);
    List<BoundElement> elements = elements(bound.files(), site.expansion(), ends, layout);
    List<EditorResult.Setting> settings = BindingProjection.settings(bound.files(), ends);
    List<Finding> form = FormCheck.check(bound);
    return new Inspection(
        ordered(form),
        Optional.of(site),
        Optional.of(elements),
        settings,
        Optional.of(bound.uses()),
        bound.open());
  }

  /// The element blocks in source order, retaining the ranges of the exact parsed bytes.
  private static List<BoundElement> elements(
      List<BoundFile> files,
      ExpansionIndex expansion,
      Map<String, Map<Integer, Integer>> ends,
      @Nullable WorldView layout) {
    var elements = new ArrayList<BoundElement>();
    for (BoundFile file : files) {
      SourceText source = file.parsed().source();
      for (BoundFile.Classified classified : file.blocks()) {
        String component;
        String kind;
        switch (classified) {
          case BoundFile.Classified.Kernel kernel -> {
            if (kernel.kind() != BuiltIn.CELLS) {
              continue;
            }
            component = "kernel";
            kind = kernel.block().type().text();
          }
          case BoundFile.Classified.Extension extension -> {
            component = extension.component();
            kind = extension.kind();
          }
          case BoundFile.Classified.Settings _ -> {
            // A settings block sets no cell and is no element.
            continue;
          }
        }
        Syntax.Block block = classified.block();
        var tokens = Objects.requireNonNull(ends.get(source.path()));
        int nameEnd = Objects.requireNonNull(tokens.get(block.name().offset()));
        String name =
            layout == null ? block.name().text() : layout.scope().qualify(block.name().text());
        var origins = expansion.origins(block.name().text());
        elements.add(
            new BoundElement(
                name,
                kind,
                component,
                position(source, block.type().offset()),
                position(source, block.end()),
                position(source, block.name().offset()),
                position(source, nameEnd),
                BindingProjection.members(source, classified, tokens, origins),
                Optional.ofNullable(origins.get(""))));
      }
    }
    return List.copyOf(elements);
  }

  private static Place.Position position(SourceText source, int offset) {
    SourceText.LineColumn at = source.lineColumn(offset);
    return new Place.Position(source.path(), at.line(), at.column());
  }

  /// The findings in a fixed order: path, line, column, code, cause and, for an `AE2003` finding,
  /// the name of its member, comparing text by code point.
  public static List<Finding> ordered(List<Finding> findings) {
    return findings.stream().sorted(ORDER).toList();
  }

  /// The findings of a plan: the order of [#ordered(List)], then the message by code point, so that
  /// the findings several rules give one element come in an order that depends on their texts and
  /// not on the order the rules ran in, and then the cells, so that findings with one line come in
  /// an order that depends on their cells and not on the order they were found in.
  public static List<Finding> orderedByMessage(List<Finding> findings) {
    return findings.stream()
        .sorted(
            ORDER
                .thenComparing(Finding::message, CodePointOrder.INSTANCE)
                .thenComparing(Finding::cells))
        .toList();
  }

  /// The path a place is in, which is empty for no place.
  private static String path(Place place) {
    return switch (place) {
      case Place.None _ -> "";
      case Place.WholeFile file -> file.path();
      case Place.Position position -> position.path();
    };
  }

  private static int line(Place place) {
    return place instanceof Place.Position position ? position.line() : 0;
  }

  private static int column(Place place) {
    return place instanceof Place.Position position ? position.column() : 0;
  }

  /// The member an AE2003 finding names, which is empty for every other finding.
  private static String member(Finding finding) {
    return switch (finding) {
      case Finding.Named named when named.code() == Code.MEMBER -> named.name();
      case Finding.Named _, Finding.Plain _ -> "";
    };
  }
}
