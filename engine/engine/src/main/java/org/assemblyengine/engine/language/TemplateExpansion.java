package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import org.jspecify.annotations.Nullable;

/// Materialize only after the whole compile fits. Bindings point into the written tree.
final class TemplateExpansion {
  /// A written body and the environment in which its placeholders resolve. A definition's prefix
  /// stays fixed inside its descendants, even as their own paths grow.
  private record Frame(
      Written owner,
      Block block,
      Map<String, Binding> bindings,
      List<Origin> chain,
      String prefix) {
    Frame {
      bindings = Map.copyOf(bindings);
      chain = List.copyOf(chain);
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

  /// A failed definition or call cannot stand for an absent protection in a checkpoint.
  boolean valid(Block block) {
    return !refused && !graph.invalid.contains(written.get(new TemplateSources.Node(block)));
  }

  /// Materialize one valid instance at its written position. Ordinary blocks need no copies.
  @Nullable Block materialize(Block block) {
    sources.nextBlock();
    var root = Objects.requireNonNull(written.get(new TemplateSources.Node(block)));
    if (root.definition() || graph.invalid.contains(root)) return null;
    if (!needed(block)) return block;
    if (refused || !graph.usesTemplates(root)) return null;
    String name = block.name().text();
    return block(
        new Frame(root, block, Map.of(), List.of(root.mark(sources)), ""),
        name.substring(name.indexOf('.') + 1));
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
      for (var entry : part.block().body().entries()) {
        if (entry instanceof Member member) {
          entries.add(member(part, member, part.chain()));
        } else if (entry instanceof Block child) {
          var chain = new ArrayList<>(part.chain());
          chain.addFirst(sources.mark(part.owner().source(), child.name(), "Row"));
          entries.add(
              block(
                  new Frame(part.owner(), child, part.bindings(), chain, part.prefix()),
                  path + "_" + child.name().text()));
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
  private Frame call(Frame caller, String path) {
    var edge = Objects.requireNonNull(graph.call(caller.block()));
    var chain = new ArrayList<>(caller.chain());
    chain.add(edge.target().mark(sources));
    chain.add(edge.mark(sources));
    var bindings = new LinkedHashMap<String, Binding>();
    for (var argument :
        caller.block().call().orElseThrow().parameters().map(Parameters::items).orElse(List.of())) {
      bindings.put(argument.name().text(), new Binding(caller, argument.value().orElseThrow()));
    }
    var target = new Frame(edge.target(), edge.target().block(), Map.of(), chain, path + "_");
    var declaration = target.block().declaration().orElseThrow();
    for (var input : declaration.parameters().map(Parameters::items).orElse(List.of())) {
      if (input.value().isPresent()) {
        bindings.putIfAbsent(input.name().text(), new Binding(target, input.value().orElseThrow()));
      }
    }
    return new Frame(target.owner(), target.block(), bindings, target.chain(), target.prefix());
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
