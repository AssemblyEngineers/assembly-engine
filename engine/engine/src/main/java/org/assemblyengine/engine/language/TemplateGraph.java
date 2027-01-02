package org.assemblyengine.engine.language;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.Name;

/// Resolve all calls before expanding. The graph itself contains only written nodes.
final class TemplateGraph {
  record Written(SourceText source, Block block) {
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

  record Edge(Written caller, Written target, Name name) {
    Origin mark(TemplateSources sources) {
      return sources.mark(caller.source(), name, "Call");
    }
  }

  private record Visit(Written written, List<Edge> edges, int next) {}

  final List<Written> roots = new ArrayList<>();
  final List<Written> ordered = new ArrayList<>();
  final Map<Block, Edge> calls = new IdentityHashMap<>();
  final Set<Written> invalid = Collections.newSetFromMap(new IdentityHashMap<>());
  final TemplateSources sources;
  private final Kinds kinds;
  private final Map<String, Written> definitions = new LinkedHashMap<>();
  private final Map<Written, List<Edge>> edges = new IdentityHashMap<>();
  private final Map<String, List<Written>> declarations = new LinkedHashMap<>();
  private final Set<Written> finished = Collections.newSetFromMap(new IdentityHashMap<>());
  final Set<Written> namedRows = Collections.newSetFromMap(new IdentityHashMap<>());

  TemplateGraph(List<Parsed> files, Binder binder) {
    this.sources = binder.sources();
    this.kinds = binder.kinds();
    for (Parsed file : files) {
      for (Block block : file.blocks()) {
        var written = new Written(file.source(), block);
        roots.add(written);
        if (written.definition()) definitions.putIfAbsent(written.name(), written);
        String local = written.definition() ? written.name() : binder.localElement(written.name());
        declarations.computeIfAbsent(local, _ -> new ArrayList<>()).add(written);
      }
    }
    for (var entry : declarations.entrySet()) {
      var group = entry.getValue();
      if (!definitions.containsKey(entry.getKey())) {
        group.removeIf(w -> BuiltIn.of(w.block().type().text())
            .filter(k -> k == BuiltIn.OWNS || k == BuiltIn.DOWNGRADE || k == BuiltIn.SETTINGS)
            .isPresent());
      }
      if (group.size() > 1 && group.stream().anyMatch(w -> TemplateExpansion.needed(w.block()))) {
        sources.named(Code.DUPLICATE_ELEMENT, Cause.DUPLICATE_NAME, binder.localElement(group.getFirst().name()),
            group.stream().map(w -> w.mark(sources)).toList());
        invalid.addAll(group);
      }
    }
    for (Written root : roots) collect(root, root.block());
    for (Written root : roots) if (!finished.contains(root)) order(root);
    for (Written root : ordered) if (failedDependency(root)) invalid.add(root);
  }

  private void collect(Written root, Block block) {
    block.declaration().ifPresent(declaration -> collectInputs(root, TemplateInputs.parameters(declaration.parameters())));
    block.call().ifPresent(call -> {
      resolve(root, block, call.name());
      collectInputs(root, TemplateInputs.parameters(call.parameters()));
    });
    collect(root, block.body());
  }

  private void collectInputs(Written root, List<Parameter> parameters) {
    for (var parameter : parameters) parameter.value().ifPresent(value -> collect(root, value));
  }

  private void collect(Written root, Value value) {
    if (value instanceof ListValue list) {
      for (var item : list.items()) collect(root, item);
    }
    if (!(value instanceof RecordValue record)) return;
    for (var entry : record.entries()) {
      if (entry instanceof Member member) collect(root, member.value());
      if (entry instanceof Block child) collect(root, child);
      if (entry instanceof Each each) {
        if (!namedRows.add(root)) return;
        sources.finding(Code.TEMPLATE_EACH, Cause.NOT_ACCEPTED, Code.TEMPLATE_EACH.template(),
            sources.mark(root.source(), each.keyword(), "Named row"));
        invalid.add(root);
        return;
      }
    }
  }

  private void resolve(Written root, Block block, Name name) {
    var target = definitions.get(name.text());
    var mark = sources.mark(root.source(), name, "Call");
    if (target == null || name.text().contains(".") || !visible(root.source(), target)) {
      sources.finding(Code.TEMPLATE_CALL, Cause.UNKNOWN_TEMPLATE,
          "There is no template named `" + name.text() + "` here.", mark);
      invalid.add(root);
    } else if (!target.block().type().text().equals(block.type().text())) {
      sources.finding(Code.TEMPLATE_CALL, Cause.WRONG_TYPE,
          "`" + name.text() + "` makes `" + target.block().type().text()
              + "`, but this instance needs `" + block.type().text() + "`.",
          mark, target.mark(sources));
      invalid.add(root);
    } else {
      var edge = new Edge(root, target, name);
      calls.put(block, edge);
      edges.computeIfAbsent(root, _ -> new ArrayList<>()).add(edge);
    }
  }

  /// Explicit frames keep a long chain of aliases independent of the Java stack.
  private void order(Written root) {
    var stack = new ArrayDeque<Visit>();
    var path = new ArrayList<Edge>();
    var active = new IdentityHashMap<Written, Integer>();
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

  private void cycle(Edge edge, List<Edge> chain) {
    String name = edge.target().name();
    String via = chain.isEmpty() ? "" : " through `" + chain.getFirst().target().name() + "`";
    sources.finding(Code.TEMPLATE_CYCLE, Cause.CYCLE, "`" + name + "` uses itself" + via + ".",
        edge.mark(sources), chain.stream().map(call -> call.mark(sources)).toArray(Origin[]::new));
    invalid.add(edge.caller());
    chain.forEach(call -> invalid.add(call.caller()));
  }

  boolean usesTemplates(Written written) {
    return written.definition() || edges.containsKey(written) || invalid.contains(written);
  }

  boolean failedDependency(Written written) {
    return edges.getOrDefault(written, List.of()).stream().anyMatch(e -> invalid.contains(e.target()));
  }

  private boolean visible(SourceText source, Written target) {
    var library = kinds.library(source.path());
    return library.isEmpty() || kinds.library(target.source().path()).equals(library);
  }

  boolean failedElement(String name) {
    return declarations.getOrDefault(name, List.of()).stream()
        .anyMatch(w -> element(w) && usesTemplates(w));
  }

  private static boolean element(Written declaration) {
    return !declaration.definition() && BuiltIn.of(declaration.block().type().text())
        .filter(kind -> kind != BuiltIn.CELLS).isEmpty();
  }

  boolean visibleElement(SourceText source, String name) {
    for (var declaration : declarations.getOrDefault(name, List.of())) {
      if (element(declaration) && visible(source, declaration)) return true;
    }
    return false;
  }
}
