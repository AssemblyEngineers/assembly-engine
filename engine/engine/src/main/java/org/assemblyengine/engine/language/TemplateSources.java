package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.jspecify.annotations.Nullable;

/// Keep syntax-node identity through substitution. Two files or two instances may share offsets.
final class TemplateSources {
  /// Separate copies can have identical syntax but distinct suppliers and call sites.
  record Node(Object syntax) {
    @SuppressWarnings("ReferenceEquality")
    @Override
    public boolean equals(Object other) {
      return other instanceof Node key && syntax == key.syntax;
    }

    @Override
    public int hashCode() {
      // Hashing a container structurally would traverse all its children on every lookup.
      if (syntax instanceof ListValue list) return list.offset();
      if (syntax instanceof RecordValue record) return record.offset();
      return syntax instanceof Block block ? block.name().hashCode() : syntax.hashCode();
    }
  }

  private final Map<SourceText, Map<Integer, Integer>> ends = new LinkedHashMap<>();
  private final Map<String, SourceText> files = new LinkedHashMap<>();
  private Map<Node, SourceChain> chains = new LinkedHashMap<>();
  private final Map<Node, NamedRow> namedRows = new LinkedHashMap<>();

  /// Retain the two written tokens separately from the joined name in the bound tree.
  record NamedRow(SourceChain block, String suffix, String parent, Origin site) {}

  private final ExpansionIndex.Builder index = new ExpansionIndex.Builder();
  final List<Finding> findings;

  TemplateSources(List<Finding> findings) {
    this.findings = findings;
  }

  /// The index retains bound paths. Discard syntax keys between blocks to avoid collisions across
  /// copies of the same written body.
  void nextBlock() {
    if (!chains.isEmpty()) chains = new LinkedHashMap<>();
    namedRows.clear();
  }

  /// Keep the block name available for reverse lookup even when the bound token is the row.
  void namedRow(Block expanded, SourceText source, Name block, Name row, String path) {
    var written = new SourceChain(range(source, block.offset()), List.of());
    String suffix = row.text();
    String parent = path.substring(0, path.length() - suffix.length() - 1);
    var named = new NamedRow(written, suffix, parent, mark(source, row, "Row"));
    namedRows.put(new Node(expanded), named);
    namedRows.put(new Node(expanded.name()), named);
  }

  @Nullable NamedRow namedRow(Name name) {
    return namedRows.get(new Node(name));
  }

  /// A record inferred from an explicit row has a more precise site than its enclosing block.
  @Nullable Origin rowOrigin(RecordValue record) {
    var named = namedRows.get(new Node(record));
    return named == null ? null : named.site();
  }

  SourceRange range(SourceText source, int start) {
    files.putIfAbsent(source.path(), source);
    int end = ends.computeIfAbsent(source, BindingProjection::ends).getOrDefault(start, start);
    return new SourceRange(Positions.at(source, start), Positions.at(source, end));
  }

  static SourceRange block(SourceText source, Block block) {
    return new SourceRange(
        Positions.at(source, block.type().offset()), Positions.at(source, block.end()));
  }

  Origin mark(SourceText source, Name name, String label) {
    return new Origin(label, range(source, name.offset()));
  }

  /// Keep the primary token first, followed by related sites in explanation order.
  void finding(Code code, Cause cause, String message, Origin primary, Origin... related) {
    finding(code, cause, message, "", primary, related);
  }

  /// Keep the advice with the same ordered places as the problem it explains.
  void finding(
      Code code, Cause cause, String message, String advice, Origin primary, Origin... related) {
    var marks = new ArrayList<Origin>();
    marks.add(primary);
    marks.addAll(List.of(related));
    findings.add(
        new Finding.Plain(code, cause, primary.range().start(), message, "", marks, advice));
  }

  /// Use the first written site as the finding's primary position.
  void named(Code code, Cause cause, String name, List<Origin> marks) {
    findings.add(
        new Finding.Named(
            code,
            cause,
            marks.getFirst().range().start(),
            name,
            FindingCells.NONE,
            "",
            Finding.Propagation.NONE,
            "",
            marks));
  }

  <T> T keep(T node, SourceRange token, List<Origin> origins) {
    chains.put(new Node(node), new SourceChain(token, origins));
    return node;
  }

  /// Retain both the source chain and the row identity when replacing a node.
  <T> T copy(Object original, T node) {
    var chain = chain(original);
    if (chain != null) chains.put(new Node(node), chain);
    var named = namedRows.get(new Node(original));
    if (named != null) namedRows.put(new Node(node), named);
    return node;
  }

  Place.Position position(SourceText source, Object node, int offset) {
    var chain = chain(node);
    return chain == null ? Positions.at(source, offset) : chain.token().start();
  }

  @Nullable SourceChain chain(Object node) {
    return chains.get(new Node(node));
  }

  /// File-relative values resolve against the file containing the original literal.
  SourceText supplying(SourceText fallback, Value value) {
    var chain = chain(value);
    return chain == null
        ? fallback
        : Objects.requireNonNull(files.get(chain.token().start().path()));
  }

  /// Index bound paths only for blocks that were materialized from written contributions.
  void index(Block block, ExpansionIndex.Namespace namespace) {
    var root = chain(block);
    if (root == null) return;
    var paths = new LinkedHashMap<String, SourceChain>();
    paths.put("", root);
    String name = block.name().text();
    index.name(root, name, namespace);
    index.name(Objects.requireNonNull(chain(block.name())), name, namespace);
    var named = namedRow(block.name());
    if (named != null) index.name(named.block(), name, namespace);
    collect(paths, "", block.body());
    index.add(name, paths, namespace);
  }

  /// Preserve the solver's list order, including the rows inferred from nested blocks.
  private void collect(Map<String, SourceChain> paths, String path, Value value) {
    var chain = chain(value);
    if (chain != null && !path.isEmpty()) paths.put(path, chain);
    if (value instanceof RecordValue record) {
      for (var member : Shapes.members(record)) {
        String prefix = path.isEmpty() ? "" : path + ".";
        collect(paths, prefix + member.name().text(), member.value());
      }
    } else if (value instanceof ListValue list) {
      int i = 0;
      for (Value item : list.items()) collect(paths, path + "[" + i++ + "]", item);
    }
  }

  void reserve(String name, Origin origin) {
    index.reserve(name, origin);
  }

  /// A joined name has one primary site even when its block produces other elements.
  boolean reserveRow(String name, String parent, String row, Origin origin) {
    return index.row(name, parent, row, List.of(origin), ExpansionIndex.PathKind.GENERATED, this);
  }

  /// An ordinary row can conflict with a generated path in a different instance.
  void row(
      SourceText source,
      Name instance,
      Block child,
      String prefix,
      String path,
      @Nullable NamedRow ancestor) {
    if (!index.hasDeclarations()) return;
    var written = chain(child);
    var row = chain(child.name());
    var named = namedRow(child.name());
    if (written != null) {
      index.name(written, path, ExpansionIndex.Namespace.ELEMENT);
      index.name(Objects.requireNonNull(row), path, ExpansionIndex.Namespace.ELEMENT);
      if (named != null) index.name(named.block(), path, ExpansionIndex.Namespace.ELEMENT);
    }
    var marks = new ArrayList<Origin>();
    if (named == null && ancestor != null) {
      // The ancestor's suffix made this literal path. Retain the child as a related site.
      named = ancestor;
      marks.add(named.site());
    }
    marks.add(row == null ? mark(source, child.name(), "Row") : new Origin("Row", row.token()));
    var enclosing = namedRow(instance);
    var owner = chain(instance);
    if (enclosing != null) {
      marks.add(new Origin("Instance", enclosing.block().token()));
    } else if (owner != null) {
      marks.add(new Origin("Instance", owner.token()));
    } else {
      marks.add(mark(source, instance, "Instance"));
    }
    var kind =
        written != null && ExpansionIndex.generated(written)
            ? ExpansionIndex.PathKind.GENERATED
            : ExpansionIndex.PathKind.WRITTEN;
    String suffix = named == null ? child.name().text() : named.suffix();
    String parent = named == null ? prefix : named.parent();
    index.row(path, parent, suffix, marks, kind, this);
  }

  ExpansionIndex build() {
    return index.build();
  }
}
