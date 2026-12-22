package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.DesignChange;
import org.assemblyengine.engine.editor.DesignRewrite;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.BlockEdit;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.Syntax;

/// Prints the changes a solve proposes into the captured design files. A block that exists is
/// rewritten where it stands and a new one goes to the end of its file, so the text that no change
/// names stays as it was.
public final class DesignPrinter {
  private static final String PROTECTION = "protection";
  private static final String BOX = "box";

  // The blocks whose names are not held apart from the others.
  private static final Set<String> UNNAMED = Set.of("site", "settings", "owns", "downgrade");

  private final Path site;
  private final DesignRewrite.Request request;
  private final List<String> libraries;
  private final Map<String, Found> named = new LinkedHashMap<>();
  private final Map<String, List<Span>> spans = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, List<String>> appended = new TreeMap<>(CodePointOrder.INSTANCE);

  /// A named block and the file it is in.
  private record Found(Parsed file, Syntax.Block block) {
    String path() {
      return file.source().path();
    }
  }

  /// The code points of a block and the text that takes their place, which is empty to delete it.
  private record Span(int start, int end, String text) {}

  /// Indexes the captured blocks by name. A captured design that the site bound has no file that
  /// fails to parse, so such a file holds no block that a change could be of.
  private DesignPrinter(Path site, DesignRewrite.Request request) {
    this.site = site;
    this.request = request;
    this.libraries = List.copyOf(request.metadata().libraries().keySet());
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(request.sources().keySet());
    for (String path : paths) {
      if (!(SourceReader.read(path, bytes(path)) instanceof Outcome.Done<Parsed> done)) continue;
      for (Syntax.Block block : done.value().blocks()) {
        if (!UNNAMED.contains(block.type().text())) {
          named.put(block.name().text(), new Found(done.value(), block));
        }
      }
    }
  }

  /// The files the changes rewrite, or the first change that cannot be made and why. Each change is
  /// judged against the captured design, since no two changes are of one block.
  public static DesignRewrite print(Path site, DesignRewrite.Request request)
      throws EngineIoException {
    var printer = new DesignPrinter(site, request);
    for (DesignChange change : request.changes()) {
      String refusal = printer.apply(change);
      if (!refusal.isEmpty()) {
        return new DesignRewrite.Refused(change.label(request.element().name()) + ": " + refusal);
      }
    }
    return printer.written();
  }

  /// The member texts that the digest of an element covers once member values are written in its
  /// block, or empty when the block cannot be written with them.
  ///
  /// @param path the element's design file
  /// @param source the captured text of that file
  /// @param start where the element's block starts
  /// @param kind the captured declaration of the element's kind
  public static Optional<Map<String, String>> digestTexts(
      String path,
      byte[] source,
      Place.Position start,
      EditorResult.Kind kind,
      Map<String, String> values,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    MemberEdit printed =
        MemberPrinter.proposal(
            path, source, start, declarations(kind), values, inputs, libraries, libraryIds);
    if (!(printed instanceof MemberEdit.Edited edited)) return Optional.empty();
    var texts = texts(block(path, edited.block()));
    kind.members()
        .forEach((member, type) -> {
          if (type.equals(Kinds.Type.DATA_FILE.name())) texts.remove(member);
        });
    return Optional.of(texts);
  }

  /// Records what one change does to its file, and gives why it cannot, or nothing.
  private String apply(DesignChange change) throws EngineIoException {
    return switch (change) {
      case DesignChange.Members members -> members(members.values());
      case DesignChange.NewElement added -> newElement(added);
      case DesignChange.Guard guard -> guard(guard);
      case DesignChange.RemoveGuard removed -> remove(removed.name());
    };
  }

  /// Rewrites the solved element's block with the values that differ from what it holds.
  private String members(Map<String, String> values) {
    var element = request.element();
    Found target = named.get(element.name());
    var kind = kind(element.component(), element.kind());
    if (target == null || kind.isEmpty()) return "the solved element has no block to edit";

    MemberEdit printed = proposal(target, kind.orElseThrow(), values);
    if (!(printed instanceof MemberEdit.Edited edited)) return refusal(printed);
    var changed = changed(target.block(), edited.block(), values);
    if (changed.isEmpty()) return "";
    var block = (MemberEdit.Edited) proposal(target, kind.orElseThrow(), changed);
    return replace(target, block.block());
  }

  /// The values that the block does not already hold, so that writing what it holds moves no
  /// comment and rewrites no line.
  private static Map<String, String> changed(
      Syntax.Block original, String printed, Map<String, String> values) {
    var held = texts(original);
    var written = texts(block(original.name().text(), printed));
    var changed = new LinkedHashMap<String, String>();
    values.forEach((member, value) -> {
      if (!Objects.equals(written.get(member), held.get(member))) changed.put(member, value);
    });
    return changed;
  }

  /// The canonical text of each member of a block, which is what a digest covers.
  private static Map<String, String> texts(Syntax.Block block) {
    var texts = new LinkedHashMap<String, String>();
    Shapes.members(block.body())
        .forEach(member -> texts.put(member.name().text(), Canonical.memberText(member)));
    return texts;
  }

  /// Appends a block for a new element, or nothing when the site already has that element.
  private String newElement(DesignChange.NewElement added) throws EngineIoException {
    String component = added.component();
    if (!request.components().contains(component)) {
      return component + " is neither the solver's component nor one that it requires";
    }
    if (!request.load().uses().contains(component)) {
      return "the site block's uses does not list " + component;
    }
    var kind = kind(component, added.kind());
    if (kind.isEmpty()) return component + " registers no kind " + added.kind();
    Found existing = named.get(added.name());
    if (existing != null) {
      String held = existing.block().type().text();
      return held.equals(added.kind()) ? "" : "the name belongs to a " + held + " block";
    }

    String file = added.file().orElse(request.element().start().path());
    String refusal = refusedFile(file);
    if (!refusal.isEmpty()) return refusal;
    MemberEdit printed =
        MemberPrinter.scratch(
            file,
            new byte[0],
            added.kind(),
            added.name(),
            declarations(kind.orElseThrow()),
            added.values(),
            request.inputs(),
            request.metadata().libraries(),
            request.metadata().libraryIds());
    if (!(printed instanceof MemberEdit.Edited edited)) return refusal(printed);
    append(file, edited.block().stripTrailing());
    return "";
  }

  /// Sets the box of a protection that lets the solved element through, or appends a new one.
  private String guard(DesignChange.Guard guard) throws EngineIoException {
    var box = guard.box();
    String written =
        "protection "
            + guard.name()
            + " { box = { min = ["
            + box.minX()
            + ", "
            + box.minY()
            + ", "
            + box.minZ()
            + "] max = ["
            + box.maxX()
            + ", "
            + box.maxY()
            + ", "
            + box.maxZ()
            + "] } allows = ["
            + request.element().name()
            + "] }";
    Syntax.Block block = block(guard.name(), written);

    Found existing = named.get(guard.name());
    if (existing == null) {
      String file = guard.file().orElse(request.element().start().path());
      String refusal = refusedFile(file);
      if (!refusal.isEmpty()) return refusal;
      append(file, Canonical.of(new Syntax.FileTree(List.of(block))).stripTrailing());
      return "";
    }
    if (!guards(existing)) return notGuard(guard.name());
    var constraints = request.authoring().constraints().orElseThrow();
    if (box.equals(constraints.protections().get(guard.name()))) return "";
    var value =
        Shapes.members(block.body()).stream()
            .filter(member -> member.name().text().equals(BOX))
            .map(Syntax.Member::value)
            .toList();
    return replace(existing, BlockEdit.edit(existing.block(), BOX, value).block());
  }

  /// Deletes a protection that lets the solved element through. A site that has no block of the
  /// name is left as it is.
  private String remove(String name) {
    Found existing = named.get(name);
    if (existing == null) return "";
    if (!guards(existing)) return notGuard(name);
    return replace(existing, "");
  }

  /// Whether a block is a protection whose `allows` names the solved element.
  private boolean guards(Found found) {
    var allows = request.authoring().constraints().orElseThrow().allows();
    return found.block().type().text().equals(PROTECTION)
        && allows
            .getOrDefault(found.block().name().text(), Set.of())
            .contains(request.element().name());
  }

  private String notGuard(String name) {
    return name + " names a block that is no protection allowing " + request.element().name();
  }

  /// Records new text for a block, which is none to delete it.
  private String replace(Found found, String text) {
    if (libraries.stream().anyMatch(library -> found.path().startsWith(library + "/"))) {
      return found.path() + " is a file of a locked library";
    }
    var block = found.block();
    spans
        .computeIfAbsent(found.path(), _ -> new ArrayList<>())
        .add(new Span(block.type().offset(), block.end(), text));
    return "";
  }

  private void append(String file, String block) {
    appended.computeIfAbsent(file, _ -> new ArrayList<>()).add(block);
  }

  /// Why a new block cannot go to a file, or nothing.
  private String refusedFile(String file) throws EngineIoException {
    boolean captured =
        request.sources().containsKey(file)
            && !file.equals(Language.SITE_FILE)
            && libraries.stream().noneMatch(library -> file.startsWith(library + "/"));
    if (captured || SiteDirectory.creatableDesign(site, libraries, file)) return "";
    return file + " is no design file that the site has or could have";
  }

  private Optional<EditorResult.Kind> kind(String component, String name) {
    return request.metadata().kinds().stream()
        .filter(kind -> kind.component().equals(component) && kind.name().equals(name))
        .findFirst();
  }

  /// The canonical block with member values written, as a tool's proposal prints it.
  private MemberEdit proposal(Found target, EditorResult.Kind kind, Map<String, String> values) {
    return MemberPrinter.proposal(
        target.path(),
        bytes(target.path()),
        Positions.at(target.file().source(), target.block().type().offset()),
        declarations(kind),
        values,
        request.inputs(),
        request.metadata().libraries(),
        request.metadata().libraryIds());
  }

  /// Why the printer refused to write a block.
  private static String refusal(MemberEdit refused) {
    return switch (refused) {
      case MemberEdit.UnknownMember _ -> "the kind declares no such member";
      case MemberEdit.InvalidValue _ -> "a value does not fit the declaration of its member";
      case MemberEdit.InvalidSettingValue _,
          MemberEdit.RequiredMember _,
          MemberEdit.UnknownBlock _,
          MemberEdit.Edited _ ->
          "the block cannot be written";
    };
  }

  /// The captured declaration of a kind as the printer reads it.
  private static Map<String, MemberEdit.Declaration> declarations(EditorResult.Kind kind) {
    var declarations = new LinkedHashMap<String, MemberEdit.Declaration>();
    kind.members()
        .forEach((name, type) ->
            declarations.put(
                name,
                new MemberEdit.Declaration(
                    type,
                    kind.optional().contains(name),
                    kind.choices().getOrDefault(name, List.of()),
                    kind.fields().getOrDefault(name, List.of()))));
    return declarations;
  }

  /// Parses the text of one block that the engine wrote itself.
  private static Syntax.Block block(String name, String text) {
    var read = SourceReader.read(name, text.getBytes(StandardCharsets.UTF_8));
    return ((Outcome.Done<Parsed>) read).value().blocks().getFirst();
  }

  private byte[] bytes(String path) {
    var source = request.sources().get(path);
    return source == null ? new byte[0] : source.bytes();
  }

  /// The changed files in code point order of path.
  private DesignRewrite written() {
    var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
    paths.addAll(spans.keySet());
    paths.addAll(appended.keySet());
    return new DesignRewrite.Written(paths.stream().map(this::file).toList());
  }

  /// Turns the spans of one file into replacements of its captured text, the new blocks last.
  private DesignRewrite.File file(String path) {
    var before = Optional.ofNullable(request.sources().get(path));
    String text = new String(bytes(path), StandardCharsets.UTF_8);
    var splices = new ArrayList<DesignRewrite.Splice>();
    for (Span span : spans.getOrDefault(path, List.of())) {
      int start = text.offsetByCodePoints(0, span.start());
      int end = text.offsetByCodePoints(0, span.end());
      splices.add(
          span.text().isEmpty()
              ? deletion(text, start, end)
              : new DesignRewrite.Splice(start, end, span.text()));
    }

    var blocks = appended.getOrDefault(path, List.of());
    if (!blocks.isEmpty()) {
      String separator = separator(path, applied(text, joined(splices)));
      splices.add(
          new DesignRewrite.Splice(
              text.length(), text.length(), separator + String.join("\n\n", blocks) + "\n"));
    }
    var joined = joined(splices);
    var after = applied(text, joined).getBytes(StandardCharsets.UTF_8);
    return new DesignRewrite.File(path, before, new EditorResult.Source(after), joined);
  }

  /// The range that leaves a file in canonical form once a block is gone: the block, its line, and
  /// the blank lines that would be left beside each other or at the end.
  private static DesignRewrite.Splice deletion(String text, int start, int end) {
    int stop = end;
    while (stop < text.length() && " \t\r".indexOf(text.charAt(stop)) >= 0) stop++;
    if (stop < text.length() && text.charAt(stop) == '\n') {
      stop++;
      for (int next = stop; next < text.length(); next++) {
        if (!Character.isWhitespace(text.charAt(next))) break;
        if (text.charAt(next) == '\n' || next == text.length() - 1) stop = next + 1;
      }
    }
    if (stop < text.length()) return new DesignRewrite.Splice(start, stop, "");

    int from = text.substring(0, start).stripTrailing().length();
    int line = from == 0 ? -1 : text.indexOf('\n', from);
    int first = from == 0 ? 0 : line >= 0 && line < start ? line + 1 : start;
    return new DesignRewrite.Splice(first, stop, "");
  }

  /// Orders the replacements and makes one of any that meet.
  private static List<DesignRewrite.Splice> joined(List<DesignRewrite.Splice> splices) {
    var ordered =
        splices.stream()
            .sorted(
                Comparator.comparingInt(DesignRewrite.Splice::start)
                    .thenComparingInt(DesignRewrite.Splice::end))
            .toList();
    var joined = new ArrayList<DesignRewrite.Splice>();
    for (var next : ordered) {
      if (!joined.isEmpty() && next.start() <= joined.getLast().end()) {
        var last = joined.removeLast();
        next =
            new DesignRewrite.Splice(
                last.start(), Math.max(last.end(), next.end()), last.text() + next.text());
      }
      joined.add(next);
    }
    return joined;
  }

  private static String applied(String text, List<DesignRewrite.Splice> splices) {
    var out = new StringBuilder(text);
    for (var splice : splices.reversed()) out.replace(splice.start(), splice.end(), splice.text());
    return out.toString();
  }

  /// What goes before blocks appended to a text: a blank line after a block and none after a
  /// comment, as canonical form has it.
  private static String separator(String path, String text) {
    var read = SourceReader.read(path, text.getBytes(StandardCharsets.UTF_8));
    var items = ((Outcome.Done<Parsed>) read).value().tree().items();
    if (items.isEmpty()) return "";
    int wanted = items.getLast() instanceof Syntax.Block ? 2 : 1;
    String tail = text.substring(text.stripTrailing().length());
    int held = Math.toIntExact(tail.chars().filter(character -> character == '\n').count());
    return "\n".repeat(Math.max(0, wanted - held));
  }
}
