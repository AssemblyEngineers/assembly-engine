package org.assemblyengine.engine.plan;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.layout.WorldView;
import org.jspecify.annotations.Nullable;

/// Applies certain member separator repairs before the mechanical passes on a site's own files, and
/// gives each file in canonical form. It reads and writes no file and loads no component: the
/// caller gives the design files and the kinds they bind against, so the same fixes apply to a site
/// on disk, to files in an editor and to files whose components are described, not built.
///
/// A pass binds the files as the passes before it left them and takes the preferred fix of each
/// finding whose fix the catalog marks mechanical, the fix a code action offers. Remaining semantic
/// findings do not prevent the fixes.
public final class SiteFixes {
  private SiteFixes() {}

  /// What a run fixed.
  ///
  /// @param files the site's own design files with the fixes made, by path
  /// @param fixed how many fixes were applied
  public record Result(Map<String, byte[]> files, int fixed) {
    /// Copies the files in code point order.
    public Result {
      var copy = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      files.forEach((path, bytes) -> copy.put(path, bytes.clone()));
      files = java.util.Collections.unmodifiableMap(copy);
    }
  }

  /// The syntax findings of the files, in the order of the files.
  public static List<Finding> syntax(Map<String, byte[]> files) {
    return syntax(files, null);
  }

  /// Check the selected grammar before applying any edit.
  public static List<Finding> syntax(Map<String, byte[]> files, @Nullable WorldView layout) {
    var findings = new ArrayList<Finding>();
    files.forEach((path, bytes) -> {
      if (format(layout, path, bytes) instanceof Outcome.Refused<CanonicalText> refused) {
        findings.addAll(refused.findings());
      }
    });
    return findings;
  }

  /// Fixes the own files among `designs`, or refuses with the syntax findings of the own files.
  ///
  /// @param designs every design file the binding reads, the files of locked libraries included, by
  ///   path relative to the site
  /// @param kinds the kinds the designs bind against, which say which files are a library's
  /// @param binding binds a set of design files, as a compile of the site does
  public static Outcome<Result> fix(
      Map<String, byte[]> designs,
      Kinds kinds,
      Function<Map<String, byte[]>, SiteCheck.Inspection> binding) {
    return fix(designs, kinds, binding, null);
  }

  /// Keep the selected language across every repair pass and the final canonical output.
  public static Outcome<Result> fix(
      Map<String, byte[]> designs,
      Kinds kinds,
      Function<Map<String, byte[]>, SiteCheck.Inspection> binding,
      @Nullable WorldView layout) {
    return switch (passes(designs, kinds, binding, layout)) {
      case Outcome.Refused<Result> refused -> refused;
      case Outcome.Done<Result>(var result) -> {
        var canonical = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
        result
            .files()
            .forEach((path, bytes) -> canonical.put(path, canonical(layout, path, bytes)));
        yield new Outcome.Done<>(new Result(canonical, result.fixed()));
      }
    };
  }

  /// Applies the fixes as [#fix] does and leaves each own file as the fixes edited it, with the
  /// layout it had, so that a file not written in canonical form keeps its form.
  static Outcome<Result> passes(
      Map<String, byte[]> designs,
      Kinds kinds,
      Function<Map<String, byte[]>, SiteCheck.Inspection> binding) {
    return passes(designs, kinds, binding, null);
  }

  /// Fix only the selected root's editable files, leaving all locked libraries untouched.
  private static Outcome<Result> passes(
      Map<String, byte[]> designs,
      Kinds kinds,
      Function<Map<String, byte[]>, SiteCheck.Inspection> binding,
      @Nullable WorldView layout) {
    var own = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    var locked = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    designs.forEach((path, bytes) -> {
      if (kinds.library(path).isPresent()) {
        if (layout != null
            && Language.editorDesign(layout.assembly(), kinds.libraries().keySet(), path)) {
          locked.put(path, bytes);
        }
      } else if (layout == null
          || path.equals("world.ae")
          || path.equals(layout.assembly() + "/assembly.ae")
          || Language.editorDesign(layout.assembly(), List.of(), path)) {
        own.put(path, bytes);
      }
    });
    var lockedSyntax = syntax(locked, layout);
    if (!lockedSyntax.isEmpty()) {
      return syntaxRefusal(lockedSyntax, binding.apply(designs).findings());
    }
    EditorResult.Metadata metadata = EditorProjection.metadata(kinds);
    var current = new LinkedHashMap<String, byte[]>(designs);
    int fixed = 0;
    List<Finding> syntax = syntax(own, layout);
    if (!syntax.isEmpty()) {
      if (layout == null) return new Outcome.Refused<>(syntax);
      var findings = binding.apply(current).findings();
      fixed = repair(layout, own, findings, explainer(current, metadata));
      if (fixed == 0) {
        return syntaxRefusal(syntax, findings);
      }
      current.putAll(own);
    }
    while (true) {
      Map<String, List<Explanation.Edit>> edits =
          mechanical(binding.apply(current).findings(), current, metadata, own.keySet());
      int applied = edits.values().stream().mapToInt(List::size).sum();
      if (applied == 0) {
        break;
      }
      edits.forEach((path, fileEdits) ->
          current.put(path, apply(Objects.requireNonNull(current.get(path)), fileEdits)));
      fixed += applied;
    }

    var edited = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String path : own.keySet()) {
      edited.put(path, Objects.requireNonNull(current.get(path)));
    }
    return new Outcome.Done<>(new Result(edited, fixed));
  }

  /// Report recovered syntax errors without introducing unrelated binding failures into a fix.
  private static Outcome<Result> syntaxRefusal(List<Finding> strict, List<Finding> findings) {
    var recovered =
        findings.stream()
            .filter(
                finding -> finding.code() == Code.SYNTAX || finding.code() == Code.NUMBER_SYNTAX)
            .toList();
    return new Outcome.Refused<>(recovered.isEmpty() ? strict : recovered);
  }

  /// A trial covers a single block. Collect its edits against the original bytes and refuse the
  /// batch if two findings claim the same token or a replacement is not a member assignment.
  private static int repair(
      WorldView layout, Map<String, byte[]> own, List<Finding> findings, Explainer explainer) {
    var edits = new TreeMap<String, List<Explanation.Edit>>(CodePointOrder.INSTANCE);
    var sources = new LinkedHashMap<String, SourceText>();
    for (Finding finding : findings) {
      if (finding.code() != Code.SYNTAX
          || finding.cause() != Cause.UNEXPECTED_CHARACTER
          || !(finding.place() instanceof Place.Position point)
          || !own.containsKey(point.path())
          || !Language.editorDesign(layout.assembly(), List.of(), point.path())) {
        continue;
      }
      var source = sources.get(point.path());
      if (source == null) {
        var bytes = Objects.requireNonNull(own.get(point.path()));
        if (!(Utf8.decode(point.path(), bytes) instanceof Utf8.Decoded.Valid valid)) return 0;
        source = valid.source();
        sources.put(point.path(), source);
      }
      var candidate = separator(explainer.explain(finding), point, source);
      if (candidate.isEmpty()) return 0;
      edits.computeIfAbsent(point.path(), _ -> new ArrayList<>()).add(candidate.orElseThrow());
    }
    return combined(layout, own, edits);
  }

  /// Accept only a certain replacement of the exact colon reported by the parser.
  private static Optional<Explanation.Edit> separator(
      Explanation explanation, Place.Position point, SourceText source) {
    var fixes = explanation.fixes();
    if (fixes.size() != 1) return Optional.empty();
    var fix = fixes.getFirst();
    if (!fix.sure().equals(Optional.of("certain")) || fix.edits().size() != 1) {
      return Optional.empty();
    }
    var edit = fix.edits().getFirst();
    int start = source.offset(point.line(), point.column());
    if (!edit.text().equals("=")
        || !edit.range().path().equals(point.path())
        || start >= source.length()
        || edit.range().start() != start
        || edit.range().end() != start + 1
        || !source.spelling(start, start + 1).equals(":")) {
      return Optional.empty();
    }
    return Optional.of(edit);
  }

  /// Strictly read every editable file with the complete batch in memory before binding again.
  private static int combined(
      WorldView layout, Map<String, byte[]> own, Map<String, List<Explanation.Edit>> edits) {
    int count = 0;
    for (var file : own.entrySet()) {
      var changes = edits.get(file.getKey());
      if (changes == null) {
        if (format(layout, file.getKey(), file.getValue()) instanceof Outcome.Refused<?>) return 0;
        continue;
      }
      var offsets = new LinkedHashSet<Integer>();
      for (var edit : changes) {
        if (!offsets.add(edit.range().start())) return 0;
      }
      var bytes = apply(file.getValue(), changes);
      if (!(SourceReader.readDesign(file.getKey(), bytes) instanceof Outcome.Done<Parsed> done)) {
        return 0;
      }
      for (var block : done.value().blocks()) {
        assignments(block.body(), offsets);
      }
      if (!offsets.isEmpty()) return 0;
      file.setValue(bytes);
      count += changes.size();
    }
    return count;
  }

  /// A colon in a nested block header could also produce a readable call. Only a separator between
  /// a written member name and its value can authorize this repair.
  private static void assignments(Syntax.Value value, Set<Integer> offsets) {
    if (value instanceof Syntax.ListValue list) {
      for (var item : list.items()) assignments(item, offsets);
    } else if (value instanceof Syntax.RecordValue record) {
      for (var entry : record.entries()) {
        if (entry instanceof Syntax.Member member) {
          int start = member.name().offset() + member.name().text().length();
          int end = member.value().offset();
          for (int at = start; at < end; at++) offsets.remove(at);
          assignments(member.value(), offsets);
        } else if (entry instanceof Syntax.Block block) {
          assignments(block.body(), offsets);
        } else if (entry instanceof Syntax.Each row) {
          assignments(row.body(), offsets);
        }
      }
    }
  }

  /// The edits of the fixes one pass applies, by the file they are in: the preferred fix of each
  /// finding whose fix the catalog marks mechanical, in one of the site's own files.
  private static Map<String, List<Explanation.Edit>> mechanical(
      List<Finding> findings,
      Map<String, byte[]> files,
      EditorResult.Metadata metadata,
      Set<String> own) {
    var explainer = explainer(files, metadata);
    var edits = new TreeMap<String, List<Explanation.Edit>>(CodePointOrder.INSTANCE);
    for (Finding finding : findings) {
      if (finding.code() == Code.SYNTAX || finding.code() == Code.NUMBER_SYNTAX) continue;
      Optional<FindingCatalog.Fix> listed = FindingCatalog.fix(finding.code(), finding.cause());
      if (listed.isEmpty() || !listed.orElseThrow().mechanical()) {
        continue;
      }
      for (Explanation.Fix fix : explainer.explain(finding).fixes()) {
        if (fix.preferred() && fix.title().equals(listed.orElseThrow().title())) {
          for (Explanation.Edit edit : fix.edits()) {
            if (own.contains(edit.range().path())) {
              edits.computeIfAbsent(edit.range().path(), _ -> new ArrayList<>()).add(edit);
            }
          }
        }
      }
    }
    return edits;
  }

  /// Give the explainer the current pass's bytes so its ranges match the text being edited.
  private static Explainer explainer(Map<String, byte[]> files, EditorResult.Metadata metadata) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    files.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    var result =
        new EditorResult(
            List.of(),
            sources,
            List.of(),
            Optional.empty(),
            Optional.of(metadata),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of()));
    return new Explainer(result);
  }

  /// The text with each edit made, from the last to the first so that an offset stays where it was
  /// written.
  private static byte[] apply(byte[] bytes, List<Explanation.Edit> edits) {
    var text = new StringBuilder(new String(bytes, StandardCharsets.UTF_8));
    edits.stream()
        .sorted((a, b) -> Integer.compare(b.range().start(), a.range().start()))
        .forEach(edit -> {
          int start = text.offsetByCodePoints(0, edit.range().start());
          int end = text.offsetByCodePoints(start, edit.range().end() - edit.range().start());
          text.replace(start, end, edit.text());
        });
    return text.toString().getBytes(StandardCharsets.UTF_8);
  }

  /// The canonical form of a file that parsed before its fixes and must still parse after them.
  private static byte[] canonical(@Nullable WorldView layout, String path, byte[] bytes) {
    return switch (format(layout, path, bytes)) {
      case Outcome.Done<CanonicalText>(var text) -> text.bytes();
      case Outcome.Refused<CanonicalText> _ ->
          throw new IllegalStateException(path + " no longer parses after its fixes");
    };
  }

  /// Keep the general formatter unless the layout identifies the file as a design.
  private static Outcome<CanonicalText> format(
      @Nullable WorldView layout, String path, byte[] bytes) {
    if (layout == null
        || path.equals("world.ae")
        || path.equals(layout.assembly() + "/assembly.ae")) {
      return Formatter.format(path, bytes);
    }
    return Formatter.formatDesign(path, bytes);
  }
}
