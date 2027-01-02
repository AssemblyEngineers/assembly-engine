package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.language.TemplateGraph.Written;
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
  /// A written body and the environment in which its placeholders resolve.
  private record Frame(
      Written owner, Block block, Map<String, Binding> bindings, List<Origin> chain) {
    Frame {
      bindings = Map.copyOf(bindings);
      chain = List.copyOf(chain);
    }
  }

  /// A supplied value retains its original environment through forwarding.
  private record Binding(Frame frame, Value value) {}

  private final TemplateGraph graph;
  private final TemplateSources sources;
  private final Map<TemplateSources.Node, Block> expanded = new LinkedHashMap<>();
  private final Map<TemplateSources.Node, Written> written = new LinkedHashMap<>();
  private final boolean refused;

  /// Check the graph and its budget before creating any expanded syntax nodes.
  TemplateExpansion(List<Parsed> designs, Binder binder, int limit) {
    sources = binder.sources();
    graph = new TemplateGraph(designs, binder);
    for (var root : graph.roots) written.put(new TemplateSources.Node(root.block()), root);
    int before = sources.findings.size();
    new TemplateBudget(graph, limit).check();
    refused = sources.findings.size() > before;
    if (!refused) new TemplateChecks(graph, binder).check();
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

  /// Expand only valid instances, keeping definitions out of the binding stream.
  void expand() {
    if (refused) return;
    for (var root : graph.roots) {
      if (root.definition() || !graph.usesTemplates(root) || graph.invalid.contains(root)) continue;
      var frame = new Frame(root, root.block(), Map.of(), List.of(root.mark(sources)));
      expanded.put(new TemplateSources.Node(root.block()), block(frame));
    }
  }

  /// Preserve written order and reuse ordinary blocks directly.
  List<Block> blocks(Parsed file) {
    var result = new ArrayList<Block>();
    for (var block : file.blocks()) {
      var key = new TemplateSources.Node(block);
      if (block.declaration().isPresent() || graph.invalid.contains(written.get(key))) continue;
      if (needed(block) && !expanded.containsKey(key)) continue;
      result.add(expanded.getOrDefault(key, block));
    }
    return result;
  }

  /// Collect the call chain iteratively and apply contributions from the innermost body first.
  private Block block(Frame frame) {
    var frames = new ArrayList<Frame>();
    frames.add(frame);
    while (graph.call(frame.block()) != null) {
      frame = call(frame);
      frames.add(frame);
    }
    var entries = new ArrayList<Entry>();
    for (var part : frames.reversed()) {
      for (var entry : part.block().body().entries()) {
        if (entry instanceof Member member) {
          entries.add(member(part, member, part.chain()));
        } else if (entry instanceof Block child) {
          var chain = new ArrayList<>(part.chain());
          chain.addFirst(sources.mark(part.owner().source(), child.name(), "Row"));
          entries.add(block(new Frame(part.owner(), child, part.bindings(), List.copyOf(chain))));
        } else {
          entries.add(entry);
        }
      }
    }
    Frame instance = frames.getFirst();
    var written = instance.block();
    var source = instance.owner().source();
    var type = name(source, written.type(), instance.chain());
    var name = name(source, written.name(), instance.chain());
    var body = new RecordValue(written.body().offset(), entries);
    var result = new Block(type, name, body, written.end());
    return sources.keep(result, TemplateSources.block(source, written), frame.chain());
  }

  /// Arguments keep the caller's environment. Literal defaults belong to the definition.
  private Frame call(Frame caller) {
    var edge = Objects.requireNonNull(graph.call(caller.block()));
    var chain = new ArrayList<>(caller.chain());
    chain.add(edge.target().mark(sources));
    chain.add(edge.mark(sources));
    var bindings = new LinkedHashMap<String, Binding>();
    for (var argument :
        caller.block().call().orElseThrow().parameters().map(Parameters::items).orElse(List.of())) {
      bindings.put(argument.name().text(), new Binding(caller, argument.value().orElseThrow()));
    }
    var target = new Frame(edge.target(), edge.target().block(), Map.of(), chain);
    var declaration = target.block().declaration().orElseThrow();
    for (var input : declaration.parameters().map(Parameters::items).orElse(List.of())) {
      if (input.value().isPresent()) {
        bindings.putIfAbsent(input.name().text(), new Binding(target, input.value().orElseThrow()));
      }
    }
    return new Frame(target.owner(), target.block(), bindings, target.chain());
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
          case WordValue v -> new WordValue(v.offset(), v.text());
          case ListValue list -> list(frame, list, chain);
          case RecordValue record -> record(frame, record, chain);
          case Placeholder _ -> throw new IllegalStateException("Unresolved template input");
        };
    return sources.keep(result, token, chain);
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
