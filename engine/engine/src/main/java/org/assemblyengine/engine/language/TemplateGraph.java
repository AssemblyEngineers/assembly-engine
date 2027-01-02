package org.assemblyengine.engine.language;

import java.util.ArrayDeque;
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
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.NameRule;
import org.assemblyengine.engine.language.syntax.Recovery;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Resolve all calls before expanding. The graph itself contains only written nodes.
final class TemplateGraph {
  /// A block and the file that determines its visibility.
  record Written(SourceText source, Block block) {
    /// A written root is unique by its source and header. Avoid walking its body per row.
    @Override
    public int hashCode() {
      return Objects.hash(source.path(), block.name());
    }

    String name() {
      return block.name().text();
    }

    boolean definition() {
      return block.declaration().isPresent();
    }

    Origin mark(TemplateSources sources) {
      return sources.mark(source, block.name(), definition() ? "Definition" : "Instance");
    }
  }

  /// A resolved call, retaining its written target token.
  record Edge(Written caller, Written target, Name name) {
    Origin mark(TemplateSources sources) {
      return sources.mark(caller.source(), name, "Call");
    }
  }

  /// A proven header can reserve a name but has no body to visit or expand.
  record Header(SourceText source, Recovery.Unread unread, Name written) {
    Recovery.Identity identity() {
      return unread.identity();
    }

    Origin mark(TemplateSources sources) {
      if (identity().definition()) return sources.mark(source, written, "Definition");
      return sources.mark(source, written, written.equals(identity().name()) ? "Instance" : "Row");
    }
  }

  /// A suspended visit resumes at the next outgoing call.
  private record Visit(Written written, List<Edge> edges, int next) {
    Visit {
      edges = List.copyOf(edges);
    }
  }

  final List<Written> roots = new ArrayList<>();
  final List<Written> ordered = new ArrayList<>();
  private final Map<TemplateSources.Node, Edge> calls = new LinkedHashMap<>();
  private final Map<TemplateSources.Node, Header> unreadCalls = new LinkedHashMap<>();
  final Set<Written> invalid = new LinkedHashSet<>();
  final TemplateSources sources;
  private final Kinds kinds;
  private final FieldNames targets;
  private final Map<String, Written> definitions = new LinkedHashMap<>();
  private final Map<Written, List<Edge>> edges = new LinkedHashMap<>();
  private final Map<String, List<Written>> declarations = new LinkedHashMap<>();
  private final Map<String, Written> generated = new LinkedHashMap<>();
  private final Map<String, List<Header>> unavailable = new LinkedHashMap<>();
  private final Set<String> conflicts = new LinkedHashSet<>();
  private final Set<Written> finished = new LinkedHashSet<>();
  private final Map<TemplateSources.Node, TemplateRows> bodies = new LinkedHashMap<>();
  final Set<Written> rejectedRows = new LinkedHashSet<>();

  /// Keep the common contributions shared through checks and materialization.
  TemplateRows rows(Block block) {
    return bodies.computeIfAbsent(new TemplateSources.Node(block), _ -> TemplateRows.of(block));
  }

  @Nullable Edge call(Block block) {
    return calls.get(new TemplateSources.Node(block));
  }

  @Nullable Header unreadCall(Block block) {
    return unreadCalls.get(new TemplateSources.Node(block));
  }

  /// Collect all declarations before resolving forward references.
  TemplateGraph(List<Parsed> files, Binder binder) {
    this.sources = binder.sources();
    this.kinds = binder.kinds();
    this.targets = new FieldNames(kinds.aspects().orElse(EditorResult.Aspects.UNAVAILABLE));
    for (Parsed file : files) {
      for (var unread : binder.unavailable().getOrDefault(file.source().path(), List.of())) {
        reserveHeader(binder, file.source(), unread);
      }
      for (Block block : file.blocks()) {
        var written = new Written(file.source(), block);
        roots.add(written);
        if (written.definition()) definitions.putIfAbsent(written.name(), written);
        String local = written.definition() ? written.name() : binder.localElement(written.name());
        declarations.computeIfAbsent(local, _ -> new ArrayList<>()).add(written);
      }
    }
    collisions(binder);
    unavailable.forEach((name, headers) -> reserveUnavailable(binder, name, headers));
    for (Written root : roots) collect(root, root.block());
    reserveRows(binder);
    edges.replaceAll((_, calls) -> List.copyOf(calls));
    for (Written root : roots) if (!finished.contains(root)) order(root);
    for (Written root : ordered) if (failedDependency(root)) invalid.add(root);
    registerTargets(binder);
  }

  /// A call with named rows declares exactly the suffixed instances. The ordinary header alone
  /// cannot prove a call, so check its next token before using any row spelling.
  private void reserveHeader(Binder binder, SourceText source, Recovery.Unread unread) {
    var identity = unread.identity();
    String name = identity.name().text();
    String local = identity.definition() ? name : binder.localElement(name);
    var rows = unread.nested().stream().filter(Recovery.Identity::row).toList();
    if (!rows.isEmpty() && element(identity) && isCall(source, identity.name())) {
      for (var row : rows) {
        unavailable
            .computeIfAbsent(local + "_" + row.name().text(), _ -> new ArrayList<>())
            .add(new Header(source, unread, row.name()));
      }
    } else {
      unavailable
          .computeIfAbsent(local, _ -> new ArrayList<>())
          .add(new Header(source, unread, identity.name()));
    }
  }

  /// Only a call can expand a written element name into one name per row.
  private static boolean isCall(SourceText source, Name name) {
    int start = name.offset() + name.text().length();
    for (int i = start; i < source.length(); i++) {
      var character = source.spelling(i, i + 1);
      if (!character.isBlank()) return character.equals("=");
    }
    return false;
  }

  /// A conflict with an unread header invalidates every definition of that name. Complete ordinary
  /// blocks still need their own member checks.
  private void reserveUnavailable(Binder binder, String name, List<Header> headers) {
    var group = declarations.getOrDefault(name, List.of());
    boolean definition =
        definitions.containsKey(name)
            || headers.stream().anyMatch(header -> header.identity().definition());
    var marks = new ArrayList<Origin>();
    for (var header : headers) {
      if (!definition && ancillary(header.identity().type().text())) continue;
      var mark = header.mark(sources);
      sources.reserve(name, mark);
      marks.add(mark);
      if (element(header.identity())) targets.uncertain(name);
      reserveRows(binder, name, header);
    }
    if (marks.isEmpty()) return;
    for (var written : group) {
      if (!definition && ancillary(written.block().type().text())) continue;
      marks.add(written.mark(sources));
      if (TemplateExpansion.needed(written.block())) invalid.add(written);
    }
    if (marks.size() < 2) return;
    conflicts.add(name);
    marks.sort(
        Comparator.comparing((Origin mark) -> mark.range().start().path(), CodePointOrder.INSTANCE)
            .thenComparingInt(mark -> mark.range().start().line())
            .thenComparingInt(mark -> mark.range().start().column()));
    sources.named(Code.DUPLICATE_ELEMENT, Cause.DUPLICATE_NAME, name, marks);
  }

  /// A nested name belongs to its enclosing element. Only a generated path can collide with a
  /// declaration elsewhere. A definition has no instance prefix of its own.
  private void reserveRows(Binder binder, String name, Header header) {
    if (!element(header.identity())
        || name.contains(".")
        || !header.written().equals(header.identity().name())) return;
    String type = header.identity().type().text();
    var owners = kinds.registering(type, binder.used(header.source()));
    if (owners.size() != 1) return;
    var words = kinds.nestedBlocks(owners.getFirst(), type);
    var paths = new LinkedHashMap<String, Origin>();
    for (var row : header.unread().nested()) {
      if (row.row()) continue;
      if (words.stream()
          .noneMatch(word ->
              word.word().text().equals(row.type().text()) && NestedRows.permitted(word, null)))
        continue;
      String path = name + "_" + row.name().text();
      var mark = sources.mark(header.source(), row.name(), "Nested name");
      var earlier = paths.putIfAbsent(path, mark);
      if (earlier != null) {
        sources.named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, path, List.of(mark, earlier));
      }
      sources.reserve(path, mark);
    }
  }

  boolean conflict(String name) {
    return conflicts.contains(name);
  }

  /// Reserve joined names after all written names, including ones later in another file.
  private void reserveRows(Binder binder) {
    for (var root : roots) {
      if (root.definition() || rows(root.block()).rows().isEmpty()) continue;
      // An unread call in a row can invalidate its root even when the root's own call resolved.
      if (invalid.contains(root) && !knownInstance(root)) continue;
      String parent = binder.localElement(root.name());
      var reserved = new LinkedHashSet<String>();
      for (var row : rows(root.block()).rows()) {
        // Collection already reported repeated suffixes within the instance.
        if (!reserved.add(row.name().text())) continue;
        String path = parent + "_" + row.name().text();
        var mark = sources.mark(root.source(), row.name(), "Row");
        if (sources.reserveRow(path, parent, row.name().text(), mark)) {
          if (element(root)) generated.put(path, root);
        } else {
          invalid.add(root);
        }
      }
    }
  }

  /// Reserve only an established instance during recovery, never a rejected use of each.
  private boolean knownInstance(Written root) {
    return !unavailable.isEmpty()
        && !rejectedRows.contains(root)
        && (call(root.block()) != null || unreadCall(root.block()) != null);
  }

  /// Check even unused definitions against the component that registers each written element.
  private void registerTargets(Binder binder) {
    for (var entry : declarations.entrySet()) {
      String name = entry.getKey();
      var group = entry.getValue();
      if (group.size() != 1) {
        targets.uncertain(name);
        continue;
      }
      var written = group.getFirst();
      if (element(written) && rows(written.block()).rows().isEmpty())
        register(binder, name, written);
    }
    generated.forEach((name, written) -> register(binder, name, written));
  }

  /// Each generated element has the same declaring kind as its written block.
  private void register(Binder binder, String name, Written written) {
    if (!unavailable.isEmpty() && invalid.contains(written)) {
      targets.uncertain(name);
      return;
    }
    String type = written.block().type().text();
    if (BuiltIn.of(type).isPresent()) {
      targets.element(name, "kernel", type);
      return;
    }
    var owners = kinds.registering(type, binder.used(written.source()));
    if (owners.size() == 1) targets.element(name, owners.getFirst(), type);
    else targets.uncertain(name);
  }

  Optional<Cause> refusal(NameRule rule, String name) {
    return targets.refusal(rule, name);
  }

  /// Reserve written names before expansion, including declarations after the instance.
  private void collisions(Binder binder) {
    for (var entry : declarations.entrySet()) {
      var group = entry.getValue();
      if (!definitions.containsKey(entry.getKey()) && !unreadDefinition(entry.getKey())) {
        group.removeIf(w -> ancillary(w.block().type().text()));
      }
      for (var declaration : group) {
        sources.reserve(entry.getKey(), declaration.mark(sources));
      }
      if (group.size() > 1
          && !hasUnavailableDeclaration(entry.getKey())
          && group.stream().anyMatch(w -> TemplateExpansion.needed(w.block()))) {
        sources.named(
            Code.DUPLICATE_ELEMENT,
            Cause.DUPLICATE_NAME,
            binder.localElement(group.getFirst().name()),
            group.stream().map(w -> w.mark(sources)).toList());
        invalid.addAll(group);
      }
    }
  }

  /// An unread ancillary block competes for a name only when a definition claims that name.
  private boolean hasUnavailableDeclaration(String name) {
    return unavailable.getOrDefault(name, List.of()).stream()
        .anyMatch(header ->
            header.identity().definition()
                || !ancillary(header.identity().type().text())
                || definitions.containsKey(name));
  }

  private boolean unreadDefinition(String name) {
    return unavailable.getOrDefault(name, List.of()).stream()
        .anyMatch(header -> header.identity().definition());
  }

  private static boolean ancillary(String type) {
    return BuiltIn.of(type)
        .filter(k -> k == BuiltIn.OWNS || k == BuiltIn.DOWNGRADE || k == BuiltIn.SETTINGS)
        .isPresent();
  }

  /// Include calls and named rows inside arguments as well as bodies.
  private void collect(Written root, Block block) {
    block
        .declaration()
        .flatMap(declaration -> declaration.parameters())
        .ifPresent(p -> collectInputs(root, p.items()));
    block
        .call()
        .ifPresent(call -> {
          resolve(root, block, call.name());
          call.parameters().ifPresent(p -> collectInputs(root, p.items()));
        });
    var body = rows(block);
    collectEntries(root, body.common());
    if (body.rows().isEmpty()) return;
    if (block.call().isEmpty()
        || block.declaration().isPresent()
        || ancillary(block.type().text())) {
      reject(root, body.rows().getFirst());
      return;
    }
    var names = new LinkedHashMap<String, Origin>();
    for (var row : body.rows()) {
      var mark = sources.mark(root.source(), row.name(), "Row");
      var first = names.putIfAbsent(row.name().text(), mark);
      if (first != null) {
        sources.finding(
            Code.TEMPLATE_ROW,
            Cause.DUPLICATE_NAME,
            "This block already has a row named `" + row.name().text() + "`.",
            mark,
            first);
        invalid.add(root);
        continue;
      }
      row.parameters().ifPresent(p -> collectInputs(root, p.items()));
      collect(root, row.body());
    }
  }

  private void collectInputs(Written root, List<Parameter> parameters) {
    for (var parameter : parameters) parameter.value().ifPresent(value -> collect(root, value));
  }

  /// Rows are allowed directly in an instance body, never in a value or another row.
  private void collect(Written root, Value value) {
    if (value instanceof ListValue list) {
      for (var item : list.items()) collect(root, item);
    }
    if (value instanceof RecordValue record) collectEntries(root, record.entries());
  }

  /// Descend through child blocks, but reject a row without a block of its own.
  private void collectEntries(Written root, List<Entry> entries) {
    for (var entry : entries) {
      if (entry instanceof Member member) collect(root, member.value());
      if (entry instanceof Block child) collect(root, child);
      if (entry instanceof Each each) reject(root, each);
    }
  }

  /// Keep the first illegal keyword as the primary site.
  private void reject(Written root, Each each) {
    if (!rejectedRows.add(root)) return;
    sources.finding(
        Code.TEMPLATE_EACH,
        Cause.NOT_ACCEPTED,
        Code.TEMPLATE_EACH.template(),
        sources.mark(root.source(), each.keyword(), "Named row"));
    invalid.add(root);
  }

  /// Only visible definitions of the required kind can contribute edges.
  private void resolve(Written root, Block block, Name name) {
    var target = definitions.get(name.text());
    var mark = sources.mark(root.source(), name, "Call");
    var unread =
        unavailable.getOrDefault(name.text(), List.of()).stream()
            .filter(header ->
                header.identity().definition() && visible(root.source().path(), header.source()))
            .findFirst();
    if (unread.isPresent()) {
      var header = unread.orElseThrow();
      if (!conflicts.contains(name.text())
          && header.identity().type().text().equals(block.type().text())) {
        unreadCalls.put(new TemplateSources.Node(block), header);
      }
      invalid.add(root);
    } else if (target == null
        || name.text().contains(".")
        || !visible(root.source().path(), target.source())) {
      sources.finding(
          Code.TEMPLATE_CALL,
          Cause.UNKNOWN_TEMPLATE,
          "There is no template named `" + name.text() + "` here.",
          mark);
      invalid.add(root);
    } else if (conflicts.contains(name.text())) {
      invalid.add(root);
    } else if (!target.block().type().text().equals(block.type().text())) {
      sources.finding(
          Code.TEMPLATE_CALL,
          Cause.WRONG_TYPE,
          "`"
              + name.text()
              + "` makes `"
              + target.block().type().text()
              + "`, but this instance needs `"
              + block.type().text()
              + "`.",
          "Use a template that makes `" + block.type().text() + "`.",
          mark,
          target.mark(sources));
      invalid.add(root);
    } else {
      var edge = new Edge(root, target, name);
      calls.put(new TemplateSources.Node(block), edge);
      edges.computeIfAbsent(root, _ -> new ArrayList<>()).add(edge);
    }
  }

  /// Explicit frames keep a long chain of aliases independent of the Java stack.
  private void order(Written root) {
    var stack = new ArrayDeque<Visit>();
    var path = new ArrayList<Edge>();
    var active = new LinkedHashMap<Written, Integer>();
    stack.push(new Visit(root, edges.getOrDefault(root, List.of()), 0));
    active.put(root, 0);
    while (!stack.isEmpty()) {
      var visit = stack.pop();
      var written = visit.written();
      if (visit.next() == visit.edges().size()) {
        active.remove(written);
        if (!path.isEmpty()) path.removeLast();
        finished.add(written);
        ordered.add(written);
        continue;
      }
      var edge = visit.edges().get(visit.next());
      stack.push(new Visit(written, visit.edges(), visit.next() + 1));
      if (active.containsKey(edge.target())) {
        cycle(edge, path.subList(active.get(edge.target()), path.size()));
      } else if (!finished.contains(edge.target())) {
        path.add(edge);
        active.put(edge.target(), path.size());
        stack.push(new Visit(edge.target(), edges.getOrDefault(edge.target(), List.of()), 0));
      }
    }
  }

  /// Mark the closing call and retain the path back to its target.
  private void cycle(Edge edge, List<Edge> chain) {
    String name = edge.target().name();
    String via = chain.isEmpty() ? "" : " through `" + chain.getFirst().target().name() + "`";
    sources.finding(
        Code.TEMPLATE_CYCLE,
        Cause.CYCLE,
        "`" + name + "` uses itself" + via + ".",
        edge.mark(sources),
        chain.stream().map(call -> call.mark(sources)).toArray(Origin[]::new));
    invalid.add(edge.caller());
    chain.forEach(call -> invalid.add(call.caller()));
  }

  boolean usesTemplates(Written written) {
    return written.definition() || edges.containsKey(written) || invalid.contains(written);
  }

  boolean failedDependency(Written written) {
    return edges.getOrDefault(written, List.of()).stream()
        .anyMatch(e -> invalid.contains(e.target()));
  }

  private boolean visible(String path, SourceText target) {
    var library = kinds.library(path);
    return library.isEmpty() || kinds.library(target.path()).equals(library);
  }

  /// A failed expansion still reserves its instance name.
  boolean failedElement(String name) {
    if (generated.containsKey(name)) return true;
    return unavailable.getOrDefault(name, List.of()).stream()
            .anyMatch(header -> element(header.identity()))
        || declarations.getOrDefault(name, List.of()).stream()
            .anyMatch(w -> element(w) && usesTemplates(w) && rows(w.block()).rows().isEmpty());
  }

  /// Ancillary blocks and definitions do not introduce element references.
  private static boolean element(Written declaration) {
    return !declaration.definition() && element(declaration.block().type().text());
  }

  private static boolean element(Recovery.Identity identity) {
    return !identity.definition() && element(identity.type().text());
  }

  private static boolean element(String type) {
    return BuiltIn.of(type).filter(kind -> kind != BuiltIn.CELLS).isEmpty();
  }

  /// Literal references see generated names only within the supplying file's visibility.
  boolean visibleElement(String path, String name) {
    if (!unavailable.isEmpty() && name.contains(".")) return false;
    var row = generated.get(name);
    if (row != null) return visible(path, row.source());
    for (var declaration : declarations.getOrDefault(name, List.of())) {
      if (element(declaration)
          && rows(declaration.block()).rows().isEmpty()
          && visible(path, declaration.source())) return true;
    }
    return unavailable.getOrDefault(name, List.of()).stream()
        .anyMatch(header -> element(header.identity()) && visible(path, header.source()));
  }
}
