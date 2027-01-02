package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/// Keep syntax-node identity through substitution. Two files or two instances may share offsets.
final class TemplateSources {
  private final Map<SourceText, Map<Integer, Integer>> ends = new IdentityHashMap<>();
  private final Map<String, SourceText> files = new LinkedHashMap<>();
  private final Map<Object, SourceChain> chains = new IdentityHashMap<>();
  private final ExpansionIndex.Builder index = new ExpansionIndex.Builder();
  final List<Finding> findings;

  TemplateSources(List<Finding> findings) {
    this.findings = findings;
  }

  SourceRange range(SourceText source, int start) {
    files.putIfAbsent(source.path(), source);
    int end = ends.computeIfAbsent(source, BindingProjection::ends).getOrDefault(start, start);
    return new SourceRange(Positions.at(source, start), Positions.at(source, end));
  }

  static SourceRange block(SourceText source, Block block) {
    return new SourceRange(Positions.at(source, block.type().offset()), Positions.at(source, block.end()));
  }

  Origin mark(SourceText source, Name name, String label) {
    return new Origin(label, range(source, name.offset()));
  }

  void finding(Code code, Cause cause, String message, Origin primary, Origin... related) {
    var marks = new ArrayList<Origin>();
    marks.add(primary);
    marks.addAll(List.of(related));
    findings.add(new Finding.Plain(code, cause, primary.range().start(), message, "", marks));
  }

  void named(Code code, Cause cause, String name, List<Origin> marks) {
    findings.add(new Finding.Named(code, cause, marks.getFirst().range().start(), name, FindingCells.NONE,
        "", Finding.Propagation.NONE, "", marks));
  }

  <T> T keep(T node, SourceRange token, List<Origin> origins) {
    chains.put(node, new SourceChain(token, origins));
    return node;
  }

  <T> T copy(Object original, T node) {
    if (chains.containsKey(original)) chains.put(node, chains.get(original));
    return node;
  }

  Place.Position position(SourceText source, Object node, int offset) {
    var chain = chains.get(node);
    return chain == null ? Positions.at(source, offset) : chain.token().start();
  }

  SourceChain chain(Object node) {
    return chains.get(node);
  }

  SourceText supplying(SourceText fallback, Value value) {
    var chain = chains.get(value);
    return chain == null ? fallback : files.get(chain.token().start().path());
  }

  void index(Block block, boolean unique) {
    var root = chains.get(block);
    if (root == null) return;
    var paths = new LinkedHashMap<String, SourceChain>();
    paths.put("", root);
    String name = block.name().text();
    index.name(root.token(), name);
    index.name(chains.get(block.name()).token(), name);
    collect(paths, "", block.body());
    index.add(name, paths, unique);
  }

  private void collect(Map<String, SourceChain> paths, String path, Value value) {
    var chain = chains.get(value);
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

  void name(SourceRange written, String name) {
    index.name(written, name);
  }

  ExpansionIndex build() {
    return index.build();
  }
}
