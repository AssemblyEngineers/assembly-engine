package org.assemblyengine.engine.language;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.TemplateGraph.Written;
import org.assemblyengine.engine.language.TemplateInputs.Type;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.jspecify.annotations.Nullable;

/// Check written contributions once. Required block fields are checked after the caller adds its own.
final class TemplateChecks {
  private record Assignment(Origin site, Written owner, boolean nested) {}

  private record Local(String scope, String word) {}

  private record Shape(List<Field> fields, List<NestedBlock> words) {
    Optional<Field> field(String name) {
      return fields.stream().filter(field -> field.name().equals(name)).findFirst();
    }

    Optional<NestedBlock> word(String name) {
      return words.stream().filter(word -> word.word().text().equals(name)).findFirst();
    }

    List<Field> row(NestedBlock word) {
      return field(word.member().text()).orElseThrow().fields();
    }
  }

  private final TemplateGraph graph;
  private final TemplateSources sources;
  private final Binder binder;
  private final Map<Written, TemplateInputs> inputs = new IdentityHashMap<>();
  private final Map<Written, Map<String, Assignment>> supplied = new IdentityHashMap<>();
  private final Map<String, Shape> nested = new LinkedHashMap<>();
  private final Map<Local, Origin> localNames = new LinkedHashMap<>();
  private final Map<WordValue, Local> references = new LinkedHashMap<>();
  private final Map<Written, Set<String>> inheritedPaths = new IdentityHashMap<>();
  private Set<String> paths = new LinkedHashSet<>();

  TemplateChecks(TemplateGraph graph, Binder binder) {
    this.graph = graph;
    this.sources = graph.sources;
    this.binder = binder;
    for (var root : graph.roots) {
      var kinds = binder.kinds();
      for (String component : binder.used(root.source())) {
        for (var word : kinds.nestedBlocks().getOrDefault(component, List.of())) {
          nested.computeIfAbsent(word.word().text(), _ -> new Shape(
              Binder.fields(kinds.members(component, word.kind().text()).orElseThrow()),
              kinds.nestedBlocks(component, word.kind().text())));
        }
      }
    }
  }

  private Shape shape(Written root) {
    String type = root.block().type().text();
    var kernel = BuiltIn.of(type);
    if (kernel.isPresent()) return new Shape(kernel.orElseThrow().fields(), List.of());
    Kinds kinds = binder.kinds();
    var components = kinds.registering(type, binder.used(root.source()));
    if (components.size() != 1) return new Shape(List.of(), List.of());
    String component = components.getFirst();
    return new Shape(Binder.fields(kinds.members(component, type).orElseThrow()),
        kinds.nestedBlocks(component, type));
  }

  void check() {
    for (var root : graph.ordered) {
      if (!graph.usesTemplates(root) || graph.namedRows.contains(root)) continue;
      int before = sources.findings.size();
      var input = new TemplateInputs(graph, binder, root, (field, word) -> local(root, field, word));
      paths = new LinkedHashSet<>();
      localNames.clear();
      references.clear();
      inputs.put(root, input);
      String type = root.block().type().text();
      var shape = shape(root);
      var word = Optional.<NestedBlock>empty();
      if (root.definition() && shape.fields().isEmpty() && nested.containsKey(type)) {
        shape = nested.get(type);
        word = shape.word(type);
      }
      if (root.definition() && shape.fields().isEmpty()) {
        sources.named(Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, type,
            List.of(sources.mark(root.source(), root.block().type(), "Kind")));
      }
      var fields = word.isPresent() ? shape.row(word.orElseThrow()) : shape.fields();
      supplied.put(root, body(root, root.block(), shape, fields, word.orElse(null), null, ""));
      if (root.definition() && !paths.isEmpty()) inheritedPaths.put(root, paths);
      input.finish();
      for (var reference : references.entrySet()) {
        if (!localNames.containsKey(reference.getValue())) {
          var token = reference.getKey();
          sources.named(Code.LOCAL_NAME, Cause.UNDEFINED_NAME, token.text(),
              List.of(new Origin("Local name", sources.range(root.source(), token.offset()))));
        }
      }
      if (sources.findings.size() > before || graph.failedDependency(root)) graph.invalid.add(root);
    }
  }

  private Map<String, Assignment> body(Written root, Block block, Shape shape,
      List<Field> fields, @Nullable NestedBlock parent, @Nullable String inferredParent, String prefix) {
    var assignments = new LinkedHashMap<String, Assignment>();
    var call = graph.calls.get(block);
    if (call != null && !graph.invalid.contains(call.target())) {
      inputs.get(root).call(block, inputs.get(call.target()));
      assignments.putAll(supplied.get(call.target()));
      for (String path : inheritedPaths.getOrDefault(call.target(), Set.of())) paths.add(prefix + path);
    } else if (block.call().isPresent()) {
      inputs.get(root).unresolved(block);
    }
    for (var entry : block.body().entries()) {
      if (entry instanceof Member member) {
        if (parent != null && (parent.nameField().text().equals(member.name().text())
            || member.name().text().equals(inferredParent))) {
          sources.named(Code.MEMBER, Cause.DUPLICATE, member.name().text(),
              List.of(sources.mark(root.source(), member.name(), "Inferred field")));
          continue;
        }
        assign(root, block, assignments, member.name().text(), member.name(), false);
        member(root, fields, member);
      } else if (entry instanceof Block child) {
        var declaration = shape.word(child.type().text());
        if (declaration.isEmpty() || !NestedRows.permitted(declaration.orElseThrow(), parent)) {
          unknown(root, child.type());
          continue;
        }
        var word = declaration.orElseThrow();
        assign(root, block, assignments, word.member().text(), child.type(), true);
        String path = prefix + child.name().text();
        if (!paths.add(path)) {
          sources.named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, path,
              List.of(sources.mark(root.source(), child.name(), "Nested name")));
          continue;
        }
        var parentField = parent == null ? null : word.parents().get(parent.word());
        body(root, child, shape, shape.row(word), word, parentField == null ? null : parentField.text(), path + "_");
      }
    }
    return assignments;
  }

  private void assign(Written root, Block block, Map<String, Assignment> assigned,
      String name, Name token, boolean nestedField) {
    var site = sources.mark(root.source(), token, "Assignment");
    var earlier = assigned.putIfAbsent(name, new Assignment(site, root, nestedField));
    if (earlier == null || earlier.nested() && nestedField) return;
    if (earlier.owner() == root) {
      sources.named(Code.MEMBER, Cause.DUPLICATE, name, List.of(site, earlier.site()));
    } else {
      sources.finding(Code.TEMPLATE_OVERRIDE, Cause.DUPLICATE,
          "`" + earlier.owner().name() + "` already sets `" + name + "` for `"
              + block.name().text() + "`.", site, earlier.site(), earlier.owner().mark(sources));
    }
  }

  private void unknown(Written root, Name name) {
    sources.named(Code.MEMBER, Cause.UNKNOWN, name.text(),
        List.of(sources.mark(root.source(), name, "Member")));
  }

  private void member(Written root, List<Field> fields, Member member) {
    var field = fields.stream().filter(f -> f.name().equals(member.name().text())).findFirst();
    if (field.isEmpty()) {
      unknown(root, member.name());
      return;
    }
    var declared = field.orElseThrow();
    Value value = member.value();
    if (value instanceof Placeholder placeholder) {
      inputs.get(root).require(placeholder, declared, Type.of(declared));
    } else if (value instanceof ListValue list) {
      list(root, declared, member, list);
    } else if (value instanceof RecordValue record && declared.kind() == Kind.BOX) {
      box(root, record);
    } else if (value instanceof RecordValue record && declared.kind() == Kind.PROPERTIES) {
      for (var property : Shapes.members(record)) {
        if (property.value() instanceof Placeholder placeholder) {
          inputs.get(root).require(placeholder, declared, Type.PROPERTY);
        } else {
          MemberChecks.propertyValue(root.source(), property, sources.findings);
        }
      }
    } else {
      literal(root, declared, member);
    }
  }

  private void literal(Written root, Field field, Member member) {
    if (root.definition() && field.names().isPresent() && member.value() instanceof WordValue word) {
      local(root, field, word);
    }
    if (field.kind() == Kind.ELEMENT && root.definition() && member.value() instanceof WordValue word) {
      inputs.get(root).element(word);
    } else {
      binder.checkLiteral(root.source(), field, member);
    }
  }

  private void local(Written root, Field field, WordValue word) {
    var names = field.names().orElseThrow();
    var local = new Local(names.scope().text(), word.text());
    if (names.use() == LocalNames.Use.DEFINES) {
      var mark = new Origin("Local name", sources.range(root.source(), word.offset()));
      var previous = localNames.putIfAbsent(local, mark);
      if (previous != null) {
        sources.named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, word.text(), List.of(mark, previous));
      }
    }
    if (names.use() == LocalNames.Use.REFERS) references.put(word, local);
  }

  private void box(Written root, RecordValue record) {
    var fields = List.of(new Field("min", Kind.POINT), new Field("max", Kind.POINT),
        new Field("at", Kind.POINT), new Field("size", Kind.POINT));
    for (var member : Shapes.members(record)) member(root, fields, member);
  }

  private void list(Written root, Field field, Member member, ListValue list) {
    var items = list.items();
    switch (field.kind()) {
      case RECORDS -> {
        for (var item : items) {
          if (item instanceof RecordValue row) {
            row(root, field.fields(), row);
          } else {
            literal(root, field, member);
            return;
          }
        }
      }
      case POSITIONS, INTEGERS, ELEMENTS, POINT, ROLES, COMPONENT_IDS -> {
        if (field.kind() == Kind.POINT && items.size() != 3) {
          literal(root, field, member);
          return;
        }
        Kind kind = switch (field.kind()) {
          case POSITIONS -> Kind.POINT;
          case ELEMENTS -> Kind.ELEMENT;
          case ROLES, COMPONENT_IDS -> Kind.STRING;
          default -> Kind.INTEGER;
        };
        var itemField = new Field(field.name(), kind);
        for (var item : items) member(root, List.of(itemField), new Member(member.name(), item));
      }
      default -> literal(root, field, member);
    }
  }

  private void row(Written root, List<Field> fields, RecordValue row) {
    var assignments = new LinkedHashMap<String, Assignment>();
    for (var piece : Shapes.members(row)) {
      assign(root, root.block(), assignments, piece.name().text(), piece.name(), false);
      member(root, fields, piece);
    }
    for (var field : fields) {
      if (field.optional() || assignments.containsKey(field.name())) continue;
      var start = Positions.at(root.source(), row.offset());
      var end = Positions.at(root.source(), row.offset() + 1);
      sources.named(Code.MEMBER, Cause.MISSING, field.name(),
          List.of(new Origin("Record", new SourceRange(start, end))));
    }
  }
}
