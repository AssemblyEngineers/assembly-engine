package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Origin;
import org.assemblyengine.engine.core.SourceRange;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.BuiltIn.Kind;
import org.assemblyengine.engine.language.TemplateGraph.Written;
import org.assemblyengine.engine.language.TemplateRows.Instance;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.extension.api.Member.LocalNames;
import org.assemblyengine.extension.api.NestedBlock;
import org.jspecify.annotations.Nullable;

/// Check written contributions once. Required block fields are checked after the caller adds its
/// own.
final class TemplateChecks {
  /// Nested blocks can contribute multiple rows to the same member.
  private enum Contribution {
    MEMBER,
    ROW
  }

  /// The first writer of a member, retained across calls for conflict diagnostics.
  private record Assignment(Origin site, Written owner, Contribution contribution) {}

  /// A literal name belongs to a single scope within the definition.
  private record Local(String scope, String word) {}

  /// A single supplied word can be used in several fields, even in different local scopes.
  private record Pending(WordValue word, Local local) {}

  /// A reference is relative only at this use of this particular supplying token.
  record Reference(TemplateSources.Node use, TemplateSources.Node supplier) {
    Reference(Value use, WordValue supplier) {
      this(new TemplateSources.Node(use), new TemplateSources.Node(supplier));
    }
  }

  /// The nearest named row supplies the suffix even for a literal descendant.
  private record Generator(Instance instance, Origin site) {
    /// Keep the written row but resolve its path relative to the caller.
    Generator under(String prefix) {
      return new Generator(
          new Instance(instance.block(), instance.row(), prefix + instance.path()), site);
    }
  }

  /// A nested path must be unique across the element, but defines a name only in its own scope.
  private record RowName(Origin site, Optional<LocalNames> names, @Nullable Generator generated) {
    /// A nested name satisfies a reference only in the scope its declaration defines.
    boolean defines(Local local) {
      return names
          .filter(name -> name.use() == LocalNames.Use.DEFINES)
          .filter(name -> name.scope().text().equals(local.scope()))
          .isPresent();
    }
  }

  /// Member and nested block declarations from the same registered kind.
  private record Shape(List<Field> fields, List<NestedBlock> words, @Nullable NestedBlock parent) {
    Shape {
      fields = List.copyOf(fields);
      words = List.copyOf(words);
    }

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
  private final Map<Written, TemplateInputs> inputs = new LinkedHashMap<>();
  private final Map<Written, Map<String, Assignment>> supplied = new LinkedHashMap<>();
  private final Map<Written, Map<Local, Origin>> inheritedNames = new LinkedHashMap<>();
  private final Set<Reference> relative = new LinkedHashSet<>();
  private final Map<Pending, List<Value>> references = new LinkedHashMap<>();
  private final Map<Written, Map<String, RowName>> inheritedPaths = new LinkedHashMap<>();
  private Map<Local, Origin> localNames = new LinkedHashMap<>();
  private Map<String, RowName> paths = new LinkedHashMap<>();

  TemplateChecks(TemplateGraph graph, Binder binder) {
    this.graph = graph;
    this.sources = graph.sources;
    this.binder = binder;
  }

  /// Resolve a top-level kind within the supplying file's component set.
  private @Nullable Shape shape(Written root) {
    String type = root.block().type().text();
    var kernel = BuiltIn.of(type);
    if (kernel.isPresent()) return new Shape(kernel.orElseThrow().fields(), List.of(), null);
    Kinds kinds = binder.kinds();
    var used = binder.used(root.source());
    var components = kinds.registering(type, used);
    if (components.size() == 1) return shape(components.getFirst(), type, null);
    if (!root.definition()) return new Shape(List.of(), List.of(), null);
    if (!components.isEmpty()) return invalidKind(root, Cause.AMBIGUOUS);
    return nestedShape(root, used);
  }

  /// A row word is unique within its kind. A definition has no enclosing block to disambiguate it.
  private @Nullable Shape nestedShape(Written root, List<String> used) {
    String type = root.block().type().text();
    Shape match = null;
    for (var component : used.stream().distinct().toList()) {
      for (var word : binder.kinds().nestedBlocks().getOrDefault(component, List.of())) {
        if (!word.word().text().equals(type)) continue;
        if (match != null) return invalidKind(root, Cause.AMBIGUOUS);
        match = shape(component, word.kind().text(), word);
      }
    }
    return match == null ? invalidKind(root, Cause.NOT_ACCEPTED) : match;
  }

  /// Use the same registered fields and child words for elements and nested blocks.
  private Shape shape(String component, String type, @Nullable NestedBlock parent) {
    var kinds = binder.kinds();
    return new Shape(
        Binder.fields(kinds.members(component, type).orElseThrow()),
        kinds.nestedBlocks(component, type),
        parent);
  }

  /// Without a schema there is no basis for diagnosing individual members as unknown.
  private @Nullable Shape invalidKind(Written root, Cause cause) {
    var type = root.block().type();
    sources.named(
        Code.BLOCK_TYPE, cause, type.text(), List.of(sources.mark(root.source(), type, "Kind")));
    graph.invalid.add(root);
    return null;
  }

  /// Resolve callees first so their fields and paths are available to every caller.
  void check() {
    for (var root : graph.ordered) {
      if (!graph.usesTemplates(root) || graph.rejectedRows.contains(root)) continue;
      check(root);
    }
  }

  /// Check a definition even when no instance uses it.
  private void check(Written root) {
    int before = sources.findings.size();
    var input =
        new TemplateInputs(
            graph, binder, root, (use, word) -> local(root, use.field(), use.placeholder(), word));
    var shape = shape(root);
    if (shape == null) return;
    paths = new LinkedHashMap<>();
    localNames = new LinkedHashMap<>();
    references.clear();
    inputs.put(root, input);
    var parent = shape.parent();
    var fields = parent == null ? shape.fields() : shape.row(parent);
    for (var instance : graph.rows(root.block()).instances(root.block(), "")) {
      paths.clear();
      var row = instance.row();
      String prefix = row == null ? "" : row.name().text() + "_";
      supplied.put(root, body(root, instance, shape, fields, parent, null, prefix, null));
    }
    if (root.definition() && !paths.isEmpty()) inheritedPaths.put(root, paths);
    input.finish();
    if (root.definition() && !localNames.isEmpty()) inheritedNames.put(root, localNames);
    checkReferences(root);
    if (sources.findings.size() > before || graph.failedDependency(root)) graph.invalid.add(root);
  }

  /// Only references to inferred row names need the instance path during expansion.
  Set<Reference> relativeReferences() {
    return Set.copyOf(relative);
  }

  /// Resolve after both the body and its defaults have supplied all their definitions.
  private void checkReferences(Written root) {
    for (var reference : references.entrySet()) {
      var local = reference.getKey().local();
      var token = reference.getKey().word();
      var row = paths.get(local.word());
      if (row != null && row.defines(local)) {
        for (var use : reference.getValue()) relative.add(new Reference(use, token));
      } else if (!localNames.containsKey(local)) {
        sources.named(
            Code.LOCAL_NAME,
            Cause.UNDEFINED_NAME,
            token.text(),
            List.of(new Origin("Local name", sources.range(root.source(), token.offset()))));
      }
    }
  }

  /// Merge inherited contributions before visiting this block's own entries.
  private Map<String, Assignment> body(
      Written root,
      Instance instance,
      Shape shape,
      List<Field> fields,
      @Nullable NestedBlock parent,
      @Nullable String inferredParent,
      String prefix,
      @Nullable Generator generator) {
    var assignments = new LinkedHashMap<String, Assignment>();
    var block = instance.block();
    var call = graph.call(block);
    if (call != null && !graph.invalid.contains(call.target())) {
      var overridden = inputs(root).call(instance, inputs(call.target()));
      assignments.putAll(Objects.requireNonNull(supplied.get(call.target())));
      inherited(call, assignments, inferredParent, prefix, overridden, generator);
    } else if (block.call().isPresent()) {
      inputs(root).unresolved(block);
      if (!binder.unavailable().isEmpty()) {
        unavailablePaths(block, shape, parent, prefix);
      }
    }
    entries(
        root,
        instance,
        shape,
        fields,
        parent,
        inferredParent,
        prefix,
        assignments,
        graph.rows(block).common(),
        Body.COMMON,
        generator);
    var row = instance.row();
    if (row != null) {
      entries(
          root,
          instance,
          shape,
          fields,
          parent,
          inferredParent,
          prefix,
          assignments,
          row.body().entries(),
          Body.ADDITION,
          generator);
    }
    return assignments;
  }

  /// Distinguish duplicate written fields from attempts to override the common body.
  private enum Body {
    COMMON,
    ADDITION
  }

  /// Check row additions against the fields supplied by both the definition and the block.
  private void entries(
      Written root,
      Instance instance,
      Shape shape,
      List<Field> fields,
      @Nullable NestedBlock parent,
      @Nullable String inferredParent,
      String prefix,
      Map<String, Assignment> assignments,
      List<Entry> entries,
      Body body,
      @Nullable Generator generator) {
    for (var entry : entries) {
      if (entry instanceof Member member) {
        if (inferredField(root, member, parent, inferredParent)) continue;
        assign(
            root,
            instance,
            assignments,
            member.name().text(),
            member.name(),
            Contribution.MEMBER,
            body);
        member(root, fields, member);
      } else if (entry instanceof Block child) {
        var declaration = shape.word(child.type().text());
        if (declaration.isEmpty() || !NestedRows.permitted(declaration.orElseThrow(), parent)) {
          unknown(root, child.type());
          continue;
        }
        var word = declaration.orElseThrow();
        assign(
            root,
            instance,
            assignments,
            word.member().text(),
            child.type(),
            Contribution.ROW,
            body);
        var rowFields = shape.row(word);
        var names = rowNames(rowFields, word);
        var parentField = parent == null ? null : word.parents().get(parent.word());
        String inferred = parentField == null ? null : parentField.text();
        var seen = new LinkedHashSet<String>();
        for (var nested : graph.rows(child).instances(child, prefix)) {
          var named = nested.row();
          // The graph already reports duplicate suffixes at their second occurrence.
          if (named != null && !seen.add(named.name().text())) continue;
          var token = named == null ? child.name() : named.name();
          var mark = sources.mark(root.source(), token, "Nested name");
          String path = nested.path();
          var origin = named == null ? generator : new Generator(nested, mark);
          var current = new RowName(mark, names, origin);
          var prior = paths.putIfAbsent(path, current);
          if (prior != null) {
            collision(root, path, current, prior, mark);
            continue;
          }
          var described = describeNested(root, nested);
          var row = body(root, described, shape, rowFields, word, inferred, path + "_", origin);
          checkNestedRow(root, nested, rowFields, row, word, inferred);
        }
      }
    }
  }

  /// A row supplies its own name and, where declared, its parent's name.
  private boolean inferredField(
      Written root, Member member, @Nullable NestedBlock parent, @Nullable String inferredParent) {
    String field = member.name().text();
    if (parent == null
        || !(parent.nameField().text().equals(field) || field.equals(inferredParent))) {
      return false;
    }
    sources.named(
        Code.MEMBER,
        Cause.DUPLICATE,
        field,
        List.of(sources.mark(root.source(), member.name(), "Inferred field")));
    return true;
  }

  /// The nested header supplies the row name and, when declared, its parent link.
  private static boolean inferredField(
      @Nullable NestedBlock parent, @Nullable String inferredParent, Member member) {
    return parent != null
        && (parent.nameField().text().equals(member.name().text())
            || member.name().text().equals(inferredParent));
  }

  /// A failed call can still establish the identities of written children. Only those names are
  /// inherited, since no field or input can be inferred from a missing body.
  private void unavailablePaths(
      Block block, Shape shape, @Nullable NestedBlock parent, String prefix) {
    var call = graph.call(block);
    if (call != null) {
      inheritPaths(call, prefix);
      return;
    }
    var header = graph.unreadCall(block);
    if (header == null) return;
    for (var row : header.unread().nested()) {
      if (row.row()) continue;
      var match = shape.word(row.type().text());
      if (match.isEmpty() || !NestedRows.permitted(match.orElseThrow(), parent)) continue;
      var word = match.orElseThrow();
      var mark = sources.mark(header.source(), row.name(), "Nested name");
      paths.putIfAbsent(prefix + row.name().text(), new RowName(mark, rowNames(shape.row(word), word), null));
    }
  }

  private TemplateInputs inputs(Written root) {
    return Objects.requireNonNull(inputs.get(root));
  }

  /// A joined path points to its row even when the other block came later.
  private void collision(Written root, String path, RowName current, RowName prior, Origin site) {
    var generated = current.generated() == null ? prior : current;
    var other = current.generated() == null ? current : prior;
    var generator = generated.generated();
    if (generator == null) {
      sources.named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, path, List.of(site));
      return;
    }
    String full = root.definition() ? path : root.name() + "_" + path;
    var instance = generator.instance();
    String suffix = Objects.requireNonNull(instance.row()).name().text();
    String base = instance.path().substring(0, instance.path().length() - suffix.length() - 1);
    sources.finding(
        Code.TEMPLATE_ROW,
        Cause.DUPLICATE_ELEMENT,
        "Row `"
            + suffix
            + "` of `"
            + (root.definition() ? base : root.name() + "_" + base)
            + "` would make another `"
            + full
            + "`.",
        generator.site(),
        other.site());
  }

  /// A caller can add siblings, but cannot fill in a row already written in the definition.
  private void checkNestedRow(
      Written root,
      Instance nested,
      List<Field> fields,
      Map<String, Assignment> row,
      NestedBlock word,
      @Nullable String inferredParent) {
    if (!root.definition()) return;
    var child = nested.block();
    var call = graph.call(child);
    if (child.call().isPresent() && (call == null || graph.invalid.contains(call.target()))) return;
    var named = nested.row();
    var site =
        named == null
            ? sources.mark(root.source(), child.type(), "Nested block")
            : sources.mark(root.source(), named.name(), "Row");
    for (var field : fields) {
      String name = field.name();
      if (field.optional()
          || name.equals(word.nameField().text())
          || name.equals(inferredParent)
          || row.containsKey(name)) continue;
      sources.named(Code.MEMBER, Cause.MISSING, name, List.of(site));
    }
  }

  /// A call introduces its entire subtree and cannot supply an inferred parent field.
  private void inherited(
      TemplateGraph.Edge call,
      Map<String, Assignment> assignments,
      @Nullable String inferredParent,
      String prefix,
      Set<Origin> overridden,
      @Nullable Generator generator) {
    if (inferredParent != null && assignments.containsKey(inferredParent)) {
      sources.named(
          Code.MEMBER,
          Cause.DUPLICATE,
          inferredParent,
          List.of(call.mark(sources), assignments.get(inferredParent).site()));
    }
    if (call.caller().definition()) inheritNames(call, overridden);
    inheritPaths(call, prefix);
  }

  /// Check inherited paths for collisions in the caller's scope after adding its prefix.
  private void inheritPaths(TemplateGraph.Edge call, String prefix) {
    for (var entry : inheritedPaths.getOrDefault(call.target(), Map.of()).entrySet()) {
      String path = prefix + entry.getKey();
      var value = entry.getValue();
      var inherited = value.generated();
      var origin = inherited == null ? generator : inherited.under(prefix);
      value = new RowName(value.site(), value.names(), origin);
      var prior = paths.putIfAbsent(path, value);
      if (prior != null) {
        if (value.generated() != null || prior.generated() != null) {
          collision(call.caller(), path, value, prior, call.mark(sources));
        } else {
          sources.named(
              Code.LOCAL_NAME,
              Cause.DUPLICATE_NAME,
              path,
              List.of(call.mark(sources), prior.site()));
        }
      }
    }
  }

  /// Literal definitions keep their names across calls, unlike paths introduced by row headers.
  private void inheritNames(TemplateGraph.Edge call, Set<Origin> overridden) {
    for (var entry : inheritedNames.getOrDefault(call.target(), Map.of()).entrySet()) {
      if (overridden.contains(entry.getValue())) continue;
      var prior = localNames.putIfAbsent(entry.getKey(), entry.getValue());
      if (prior != null) {
        sources.named(
            Code.LOCAL_NAME,
            Cause.DUPLICATE_NAME,
            entry.getKey().word(),
            List.of(call.mark(sources), prior));
      }
    }
  }

  /// Only two nested contributions may share a member.
  private void assign(
      Written root,
      Instance instance,
      Map<String, Assignment> assigned,
      String name,
      Name token,
      Contribution contribution,
      Body body) {
    var site = sources.mark(root.source(), token, "Assignment");
    var earlier = assigned.putIfAbsent(name, new Assignment(site, root, contribution));
    if (earlier == null
        || (earlier.contribution() == Contribution.ROW && contribution == Contribution.ROW)) return;
    if (earlier.owner().equals(root) && body == Body.COMMON) {
      sources.named(Code.MEMBER, Cause.DUPLICATE, name, List.of(site, earlier.site()));
    } else {
      boolean shared = earlier.owner().equals(root);
      sources.finding(
          Code.TEMPLATE_OVERRIDE,
          Cause.DUPLICATE,
          (shared ? "The block" : "`" + earlier.owner().name() + "`")
              + " already sets `"
              + name
              + "` for "
              + instance.description()
              + ".",
          site,
          earlier.site(),
          shared
              ? sources.mark(root.source(), instance.block().name(), "Instance")
              : earlier.owner().mark(sources));
    }
  }

  /// Point unknown members and nested words to their written names.
  private void unknown(Written root, Name name) {
    sources.named(
        Code.MEMBER,
        Cause.UNKNOWN,
        name.text(),
        List.of(sources.mark(root.source(), name, "Member")));
  }

  /// Infer placeholders from the field at their exact position in the shape.
  private void member(Written root, List<Field> fields, Member member) {
    var field = fields.stream().filter(f -> f.name().equals(member.name().text())).findFirst();
    if (field.isEmpty()) {
      unknown(root, member.name());
      return;
    }
    var declared = field.orElseThrow();
    Value value = member.value();
    if (value instanceof Placeholder placeholder) {
      inputs(root).require(placeholder, declared, TemplateInputs.Type.of(declared));
    } else if (value instanceof ListValue list) {
      list(root, declared, member, list);
    } else if (value instanceof RecordValue record && declared.kind() == Kind.BOX) {
      box(root, member, record);
    } else if (value instanceof RecordValue record && declared.kind() == Kind.PROPERTIES) {
      for (var property : Shapes.members(record)) {
        if (property.value() instanceof Placeholder placeholder) {
          inputs(root).require(placeholder, declared, TemplateInputs.Type.PROPERTY);
        } else {
          MemberChecks.propertyValue(root.source(), property, sources.findings);
        }
      }
    } else {
      literal(root, declared, member);
    }
  }

  /// Resolve definition literals in their own scope before ordinary shape checks.
  private void literal(Written root, Field field, Member member) {
    if (root.definition()
        && field.names().isPresent()
        && member.value() instanceof WordValue word) {
      local(root, field, word, word);
    }
    if (field.kind() == Kind.ELEMENT
        && root.definition()
        && member.value() instanceof WordValue word) {
      inputs(root).element(field, word);
    } else {
      binder.checkLiteral(root.source(), field, member);
    }
  }

  /// Defer references until all literal definitions are known.
  private void local(Written root, Field field, Value use, WordValue word) {
    var names = field.names().orElseThrow();
    var local = new Local(names.scope().text(), word.text());
    if (names.use() == LocalNames.Use.DEFINES) {
      var mark = new Origin("Local name", sources.range(root.source(), word.offset()));
      var previous = localNames.putIfAbsent(local, mark);
      if (previous != null) {
        sources.named(Code.LOCAL_NAME, Cause.DUPLICATE_NAME, word.text(), List.of(mark, previous));
      }
    }
    if (names.use() == LocalNames.Use.REFERS) {
      references.computeIfAbsent(new Pending(word, local), _ -> new ArrayList<>()).add(use);
    }
  }

  /// Both box spellings accept coordinate placeholders.
  private void box(Written root, Member box, RecordValue record) {
    boolean sized = SizedBox.used(record);
    if (sized || root.definition()) {
      int before = sources.findings.size();
      if (sized) {
        SizedBox.check(record, root.source(), sources);
      } else {
        SizedBox.checkCorners(box.name(), record, root.source(), sources);
      }
      if (sources.findings.size() != before) {
        inputs(root).used(record);
        return;
      }
      inputs(root).box(box.name().text(), record);
    }
    var fields =
        List.of(
            new Field("min", Kind.POINT),
            new Field("max", Kind.POINT),
            new Field("at", Kind.POINT));
    for (var member : Shapes.members(record)) {
      if (member.name().text().equals("size")) {
        sizes(root, member.value());
      } else {
        member(root, fields, member);
      }
    }
  }

  /// Keep positivity attached to size inputs through forwarding and default checks.
  private void sizes(Written root, Value value) {
    if (value instanceof Placeholder placeholder) {
      inputs(root)
          .require(
              placeholder,
              new Field("size", Kind.POINT),
              TemplateInputs.Type.POSITION,
              SizedBox.Extent.ALL);
    } else if (value instanceof ListValue list) {
      var items = list.items();
      for (int i = 0; i < items.size(); i++) {
        if (items.get(i) instanceof Placeholder placeholder) {
          inputs(root)
              .require(
                  placeholder,
                  new Field("size", Kind.INTEGER),
                  TemplateInputs.Type.INTEGER,
                  SizedBox.AXES.get(i));
        }
      }
    }
  }

  /// Check each list item against its scalar or row shape.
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
        Kind kind =
            switch (field.kind()) {
              case POSITIONS -> Kind.POINT;
              case ELEMENTS -> Kind.ELEMENT;
              case ROLES, COMPONENT_IDS -> Kind.STRING;
              case POINT, INTEGERS -> Kind.INTEGER;
              case LANGUAGE_VERSION,
                  WORLD_FORMAT,
                  STRING,
                  RESOURCE_ID,
                  ELEMENT,
                  SLOT,
                  DATA_FILE,
                  SOLVED_DATA_FILE,
                  KIT_DATA_FILE,
                  CHOICE,
                  RECORDS,
                  ADOPTION,
                  PROPERTIES,
                  LOOK,
                  USES,
                  INTEGER,
                  NUMBER,
                  BOX,
                  NAME ->
                  throw new IllegalStateException("Not a list");
            };
        var itemField =
            new Field(
                field.name(), kind, false, List.of(), List.of(), Optional.empty(), field.rule());
        for (var item : items) member(root, List.of(itemField), new Member(member.name(), item));
      }
      case LANGUAGE_VERSION,
          WORLD_FORMAT,
          STRING,
          RESOURCE_ID,
          ELEMENT,
          SLOT,
          DATA_FILE,
          SOLVED_DATA_FILE,
          KIT_DATA_FILE,
          CHOICE,
          ADOPTION,
          PROPERTIES,
          LOOK,
          USES,
          INTEGER,
          NUMBER,
          BOX,
          NAME ->
          literal(root, field, member);
    }
  }

  /// Include the enclosing element in the expanded name of a named row.
  private static Instance describeNested(Written root, Instance nested) {
    return root.definition() || nested.row() == null
        ? nested
        : new Instance(nested.block(), nested.row(), root.name() + "_" + nested.path());
  }

  /// Look up the name constraint on the field supplied by the nested block.
  private static Optional<LocalNames> rowNames(List<Field> fields, NestedBlock word) {
    return fields.stream()
        .filter(field -> field.name().equals(word.nameField().text()))
        .flatMap(field -> field.names().stream())
        .findFirst();
  }

  /// Literal rows cannot acquire further fields from an instance.
  private void row(Written root, List<Field> fields, RecordValue row) {
    var assignments = new LinkedHashMap<String, Assignment>();
    for (var piece : Shapes.members(row)) {
      assign(
          root,
          new Instance(root.block(), null, root.name()),
          assignments,
          piece.name().text(),
          piece.name(),
          Contribution.MEMBER,
          Body.COMMON);
      member(root, fields, piece);
    }
    for (var field : fields) {
      if (field.optional() || assignments.containsKey(field.name())) continue;
      var start = Positions.at(root.source(), row.offset());
      var end = Positions.at(root.source(), row.offset() + 1);
      sources.named(
          Code.MEMBER,
          Cause.MISSING,
          field.name(),
          List.of(new Origin("Record", new SourceRange(start, end))));
    }
  }
}
