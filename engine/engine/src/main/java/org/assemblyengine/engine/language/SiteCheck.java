package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.Comparator;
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
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;

/// The entry for reading a site: runs the language's stages on a site's files, which are syntax,
/// binding, form and then the building of the [Site], and reports the findings of the first stage
/// that has any. A later stage never runs on a site with findings from an earlier one, so it can
/// rely on the shapes the earlier stages checked.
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
      Map<String, EditorResult.Value> members) {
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
      this(name, kind, component, start, end, nameStart, nameEnd, Map.of());
    }
  }

  /// A language result and, once binding succeeds, the elements bound before form validation.
  public record Inspection(
      List<Finding> findings,
      Optional<Site> boundSite,
      Optional<List<BoundElement>> elements,
      List<EditorResult.Setting> settings,
      Optional<List<String>> uses) {
    /// Keeps the bound model separate from findings that prevent lowering.
    public Inspection {
      findings = List.copyOf(findings);
      elements = elements.map(List::copyOf);
      settings = List.copyOf(settings);
      uses = uses.map(List::copyOf);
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
    Outcome<BoundSite> binding = Binder.bind(valid, kinds, dataFile, solvedEntries);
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
    List<BoundElement> elements = elements(bound.files(), ends);
    List<EditorResult.Setting> settings = BindingProjection.settings(bound.files(), ends);
    List<Finding> form = FormCheck.check(bound);
    return new Inspection(
        ordered(form),
        Optional.of(Sites.of(bound)),
        Optional.of(elements),
        settings,
        Optional.of(bound.uses()));
  }

  /// The element blocks in source order, retaining the ranges of the exact parsed bytes.
  private static List<BoundElement> elements(
      List<BoundFile> files, Map<String, Map<Integer, Integer>> ends) {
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
        int nameEnd =
            block.name().offset()
                + block.name().text().codePointCount(0, block.name().text().length());
        elements.add(
            new BoundElement(
                block.name().text(),
                kind,
                component,
                position(source, block.type().offset()),
                position(source, block.end()),
                position(source, block.name().offset()),
                position(source, nameEnd),
                BindingProjection.members(
                    source, classified, Objects.requireNonNull(ends.get(source.path())))));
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
