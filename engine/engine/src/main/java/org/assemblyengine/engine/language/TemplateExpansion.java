package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.TemplateGraph.Written;
import org.assemblyengine.engine.language.TemplateRows.Instance;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.DecimalValue;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.FractionValue;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListEntry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Materialize only after the whole compile fits. Bindings point into the written tree.
final class TemplateExpansion {
  /// A written body and the environment in which its placeholders resolve. A definition's prefix
  /// stays fixed inside its descendants, even as their own paths grow.
  private record Frame(
      Written owner,
      Instance instance,
      Map<String, Binding> bindings,
      List<Origin> chain,
      String prefix) {
    Frame {
      bindings = Map.copyOf(bindings);
      chain = List.copyOf(chain);
    }

    /// Look up the call by its written syntax node.
    Block block() {
      return instance.block();
    }
  }

  /// A supplied value retains its original environment through forwarding.
  private record Binding(Frame frame, Value value) {}

  private final TemplateGraph graph;
  private final TemplateSources sources;
  private final Map<TemplateSources.Node, Written> written = new LinkedHashMap<>();
  private final Set<TemplateChecks.Reference> relative;
  private final boolean refused;

  /// Check the graph and its budget before creating any expanded syntax nodes.
  TemplateExpansion(List<Parsed> designs, Binder binder) {
    sources = binder.sources();
    graph = new TemplateGraph(designs, binder);
    for (var root : graph.roots) written.put(new TemplateSources.Node(root.block()), root);
    int before = sources.findings.size();
    new TemplateBudget(graph).check();
    refused = sources.findings.size() > before;
    var checks = new TemplateChecks(graph, binder);
    if (!refused) checks.check();
    relative = checks.relativeReferences();
  }

  static boolean needed(Block block) {
    return block.declaration().isPresent() || block.call().isPresent() || needed(block.body());
  }

  /// Named rows can also appear inside a record or list.
  private static boolean needed(Value value) {
    if (value instanceof ListValue list)
      return list.items().stream().anyMatch(TemplateExpansion::needed);
    return value instanceof RecordValue record
        && record.entries().stream()
            .anyMatch(entry ->
                entry instanceof Each
                    || (entry instanceof Member member && needed(member.value()))
                    || (entry instanceof Block child && needed(child)));
  }

  boolean failedElement(String name) {
    return graph.failedElement(name);
  }

  boolean visibleElement(String path, String name) {
    return graph.visibleElement(path, name);
  }

  boolean conflict(String name) {
    return graph.conflict(name);
  }

  /// A failed definition or call cannot stand for an absent protection in a checkpoint.
  boolean valid(Block block) {
    return !refused && !graph.invalid.contains(written.get(new TemplateSources.Node(block)));
  }

  /// All copies at a written position remain live until the binder has indexed the last one.
  List<Block> materialize(Block block) {
    sources.nextBlock();
    var root = Objects.requireNonNull(written.get(new TemplateSources.Node(block)));
    if (root.definition() || graph.invalid.contains(root)) return List.of();
    if (!needed(block)) return List.of(block);
    if (refused || !graph.usesTemplates(root)) return List.of();
    var result = new ArrayList<Block>();
    for (var instance : graph.rows(block).instances(block, "")) {
      var chain = new ArrayList<Origin>();
      chain.add(root.mark(sources));
      addRow(root, instance, chain);
      String name = instance.name();
      result.add(
          block(
              new Frame(root, instance, Map.of(), chain, ""),
              name.substring(name.indexOf('.') + 1)));
    }
    return result;
  }

  /// The row is more specific than the block that contains it.
  private void addRow(Written owner, Instance instance, List<Origin> chain) {
    var row = instance.row();
    if (row != null) {
      chain.addFirst(sources.mark(owner.source(), row.name(), "Row"));
    }
  }

  /// Collect the call chain iteratively and apply contributions from the innermost body first.
  private Block block(Frame frame, String path) {
    var frames = new ArrayList<Frame>();
    frames.add(frame);
    while (graph.call(frame.block()) != null) {
      frame = call(frame, path);
      frames.add(frame);
    }
    var entries = new ArrayList<Entry>();
    for (var part : frames.reversed()) {
      var row = part.instance().row();
      // Only a named row needs the completed call chain for its own additions.
      // A plain caller's child belongs to the body that wrote it.
      var enclosing = row == null ? part.chain() : frame.chain();
      append(part, path, graph.rows(part.block()).common(), entries, enclosing);
      if (row != null) {
        append(part, path, row.body().entries(), entries, enclosing);
      }
    }
    Frame first = frames.getFirst();
    var written = first.block();
    var source = first.owner().source();
    var type = name(source, written.type(), first.chain());
    var row = first.instance().row();
    var token = row == null ? written.name() : row.name();
    var name =
        sources.keep(
            new Name(token.offset(), first.instance().name()),
            sources.range(source, token.offset()),
            first.chain());
    var body = new RecordValue(written.body().offset(), entries);
    var result = new Block(type, name, body, written.end());
    if (row != null) sources.namedRow(result, source, written.name(), row.name(), path);
    return sources.keep(result, TemplateSources.block(source, written), frame.chain());
  }

  /// Apply shared entries and row additions in the same environment.
  private void append(
      Frame part, String path, List<Entry> body, List<Entry> entries, List<Origin> enclosing) {
    for (var entry : body) {
      if (entry instanceof Member member) {
        entries.add(member(part, member, part.chain()));
      } else if (entry instanceof Block child) {
        for (var instance : graph.rows(child).instances(child, path + "_")) {
          // Even a literal child added by the caller belongs to the completed instance.
          var chain = new ArrayList<>(enclosing);
          chain.addFirst(sources.mark(part.owner().source(), child.name(), "Row"));
          addRow(part.owner(), instance, chain);
          entries.add(
              block(
                  new Frame(part.owner(), instance, part.bindings(), chain, part.prefix()),
                  instance.path()));
        }
      } else {
        entries.add(entry);
      }
    }
  }

  /// Arguments keep the caller's environment. Literal defaults belong to the definition.
  private Frame call(Frame caller, String path) {
    var edge = Objects.requireNonNull(graph.call(caller.block()));
    var chain = new ArrayList<>(caller.chain());
    int at = caller.instance().row() == null ? chain.size() : 2;
    chain.add(at, edge.target().mark(sources));
    chain.add(at + 1, edge.mark(sources));
    var bindings = new LinkedHashMap<String, Binding>();
    for (var argument : caller.instance().arguments()) {
      bindings.put(argument.name().text(), new Binding(caller, argument.value().orElseThrow()));
    }
    var target =
        new Frame(
            edge.target(),
            new Instance(edge.target().block(), null, path),
            Map.of(),
            chain,
            path + "_");
    var declaration = target.block().declaration().orElseThrow();
    for (var input : declaration.parameters().map(Parameters::items).orElse(List.of())) {
      if (input.value().isPresent()) {
        bindings.putIfAbsent(input.name().text(), new Binding(target, input.value().orElseThrow()));
      }
    }
    return new Frame(target.owner(), target.instance(), bindings, target.chain(), target.prefix());
  }

  private Name name(SourceText source, Name name, List<Origin> chain) {
    return sources.keep(
        new Name(name.offset(), name.text()), sources.range(source, name.offset()), chain);
  }

  /// Retain the field site separately from the token supplying its value.
  private Member member(Frame frame, Member member, List<Origin> chain) {
    var source = frame.owner().source();
    var field = new ArrayList<>(chain);
    field.add(sources.mark(source, member.name(), "Field"));
    return new Member(
        name(source, member.name(), chain), value(frame, member.value(), List.copyOf(field)));
  }

  /// Follow forwarded inputs to their written token and copy the value for this instance.
  private Value value(Frame frame, Value value, List<Origin> chain) {
    Value use = value;
    if (value instanceof Placeholder) {
      var forwarded = new ArrayList<Origin>();
      while (value instanceof Placeholder placeholder) {
        forwarded.add(
            new Origin("Input", sources.range(frame.owner().source(), placeholder.offset())));
        var binding = Objects.requireNonNull(frame.bindings().get(placeholder.text()));
        frame = binding.frame();
        value = binding.value();
      }
      var sites = new ArrayList<>(chain);
      sites.addAll(forwarded.reversed());
      chain = List.copyOf(sites);
    }
    var token = sources.range(frame.owner().source(), value.offset());
    Value result =
        switch (value) {
          case IntegerValue v -> new IntegerValue(v.offset(), v.text());
          case DecimalValue v -> new DecimalValue(v.offset(), v.text());
          case FractionValue v -> new FractionValue(v.offset(), v.text());
          case StringValue v -> new StringValue(v.offset(), v.spelling());
          case WordValue v -> word(frame, use, v);
          case ListValue list -> list(frame, list, chain);
          case RecordValue record -> record(frame, record, chain);
          case Placeholder _ -> throw new IllegalStateException("Unresolved template input");
        };
    return sources.keep(result, token, chain);
  }

  /// Apply the path of the definition that supplied the token, even when a later call forwarded it.
  private WordValue word(Frame frame, Value use, WordValue value) {
    String prefix =
        relative.contains(new TemplateChecks.Reference(use, value)) ? frame.prefix() : "";
    return new WordValue(value.offset(), prefix + value.text());
  }

  /// Substitute list items without moving comments.
  private ListValue list(Frame frame, ListValue list, List<Origin> chain) {
    var entries = new ArrayList<ListEntry>();
    for (var entry : list.entries()) {
      entries.add(entry instanceof Value item ? value(frame, item, chain) : entry);
    }
    return new ListValue(list.offset(), entries);
  }

  /// Copy record fields in written order.
  private RecordValue record(Frame frame, RecordValue record, List<Origin> chain) {
    var entries = new ArrayList<Entry>();
    for (var entry : record.entries()) {
      entries.add(entry instanceof Member member ? member(frame, member, chain) : entry);
    }
    return new RecordValue(record.offset(), entries);
  }
}
