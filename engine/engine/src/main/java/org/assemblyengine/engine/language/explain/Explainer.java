package org.assemblyengine.engine.language.explain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.jspecify.annotations.Nullable;

/// Explains the findings of one editor compile from what that compile captured: its sources, the
/// kinds and registry it loaded, its bound elements and its other findings.
///
/// Each code has a handler that names the construct, the rule it breaks and the value it holds, and
/// says what to do. A handler offers a candidate or an edit only when the compile shows it is
/// valid, such as a member the kind declares or a block the registry lists. A code without its own
/// handler is explained from the findings catalog, so every finding gets at least the catalog's
/// remedy and background.
public final class Explainer {
  private final EditorResult result;
  private final EditorQueries queries;
  private final FieldAdvice fieldAdvice = new FieldAdvice();
  private final SyntaxTrials trials = new SyntaxTrials();
  private final Map<EditorQuery.Range, Map<String, String>> remaining = new LinkedHashMap<>();
  // The code points of each captured file a handler has quoted, decoded on its first quote.
  private final Map<String, int[]> texts = new LinkedHashMap<>();
  private final Map<String, Document> kits = new LinkedHashMap<>();
  // The refusals by a setting, made on the first ask.
  private @Nullable Map<String, Finding> settingRefusals;
  // The findings of lowering by element, made on the first ask.
  private @Nullable Map<String, Finding> loweringFindings;
  // The element declarations by name, made on the first ask.
  private @Nullable Map<String, List<EditorQueries.Declaration>> declarations;
  private @Nullable Map<String, List<EditorQueries.Declaration>> designNames;
  // The declared element names and the block ids the registry lists, prepared on the first ask for
  // a name close to a written one.
  private Near.@Nullable Names elementNames;
  private Near.@Nullable Names blockNames;
  // The names each list of allowed elements holds, by where its member is.
  private final Map<EditorQuery.Range, Set<String>> listed = new LinkedHashMap<>();
  // The brackets open along each member of records a finding was placed in, by where the member is.
  private final Map<EditorQuery.Range, List<Opening>> openings = new LinkedHashMap<>();
  // The declared rows and targets of each element, indexed once for all its findings.
  private final Map<EditorQuery.Range, NestedQueries.Index> nested = new LinkedHashMap<>();
  // What reads could name, made on the first ask.
  private ReadExplanations.@Nullable Nameable nameable;

  /// An explainer for one compile.
  public Explainer(EditorResult result) {
    this.result = result;
    this.queries = new EditorQueries(result);
  }

  /// One explanation for each diagnostic of the compile, in the order of
  /// [EditorResult#diagnostics()].
  public List<Explanation> explainAll() {
    return result.diagnostics().stream().map(this::explain).toList();
  }

  /// The explanation of one finding of the compile.
  public Explanation explain(Finding finding) {
    return explain(new EditorResult.Diagnostic(finding, Finding.Standing.of(finding, Set.of())));
  }

  /// Carry the original diagnostic through the handlers, including evidence specific to its input.
  public Explanation explain(EditorResult.Diagnostic diagnostic) {
    Finding finding = diagnostic.finding();
    Located at = locate(finding);
    var draft = new Draft(diagnostic, category(finding.code()));
    if (finding.place() instanceof Place.Position point
        && finding.cause() != Cause.INVALID_ENCODING) {
      if (at.document().isPresent()) {
        draft.primary(
            primary(finding, at.document().orElseThrow(), at.offset(), at.token().orElse(null)));
      } else if (result.kits().containsKey(point.path())) {
        var document =
            kits.computeIfAbsent(
                point.path(),
                path ->
                    EditorSyntax.read(
                        path, Objects.requireNonNull(result.kits().get(path)).bytes()));
        int offset = EditorQueries.offset(document, point);
        var token = EditorQueries.tokenAt(document, offset).orElse(null);
        draft.primary(primary(finding, document, offset, token));
      }
    }
    explainInContext(draft, at);
    markedPlaces(draft);
    // This runs before the catalog, whose remedy may be to change a file that is locked.
    LibraryExplanations.apply(this, draft, at);
    return catalog(draft).done();
  }

  /// Prefer the written value when a value check identifies the whole member. Otherwise keep the
  /// token extent from the reported point, including a zero-width point between tokens.
  private static EditorQuery.Range primary(
      Finding finding, Document document, int offset, @Nullable Token token) {
    int end = token == null ? offset : token.end();
    boolean value =
        finding.code() == Code.VALUE
            || (finding.code() == Code.OWNS && finding.cause() == Cause.NO_ROLES)
            || (finding.code() == Code.PROTECTION && finding.cause() == Cause.NO_NAMES);
    if (value && token != null) {
      String spelling = token.spelling();
      if (spelling.equals("[") || spelling.equals("{")) {
        var tokens = document.tokens();
        int open = EditorSyntax.firstIndex(tokens, item -> item.start() >= offset);
        int close = EditorSyntax.closing(tokens, open, tokens.size());
        if (close >= 0) end = tokens.get(close).end();
      }
    }
    return range(document.source().path(), offset, end);
  }

  /// Only findings with advice specific to the captured compile need a handler. All findings
  /// receive the catalog's advice after any handler runs.
  private void explainInContext(Draft draft, Located at) {
    if (KitExplanations.explains(draft.finding(), at.path())) {
      KitExplanations.explain(draft, at.path());
      return;
    }

    switch (draft.finding().code()) {
      case SYNTAX -> SourceExplanations.syntax(this, draft, at);
      case NUMBER_SYNTAX -> SourceExplanations.number(draft, at);
      case SITE_FILE -> SourceExplanations.siteFile(this, draft, at);
      case HEADER -> SourceExplanations.header(draft, at);
      case BLOCK_TYPE -> SourceExplanations.blockType(this, draft, at);
      case MEMBER -> SourceExplanations.member(this, draft, at);
      case VALUE, CHOICE -> ValueExplanations.value(this, draft, at);
      case DUPLICATE_ELEMENT -> SourceExplanations.duplicateElement(this, draft, at);
      case USES -> SourceExplanations.uses(this, draft, at);
      case OWNS, DOWNGRADE -> SourceExplanations.namedElement(this, draft, at);
      case PROTECTION -> SourceExplanations.allowedElement(this, draft, at);
      case DATA_FILE -> SourceExplanations.dataFile(this, draft, at);
      case MEMBER_DEFAULT -> DefaultExplanations.memberDefault(this, draft, at);
      case LOWERING -> ReadExplanations.lowering(this, draft, at);
      case SETTINGS_BLOCK -> SettingExplanations.block(this, draft, at);
      case SETTING -> SettingExplanations.missing(draft, at);
      case OUTSIDE_BOUNDS -> ValueExplanations.outsideBounds(this, draft, at);
      case PLAN_CELLS -> ValueExplanations.planCells(this, draft, at);
      case STORED_FILE, PLAN_MERGE -> InputExplanations.stored(this, draft);
      case LOCK_FILE, LOCK_COMPONENT, LOCK_LIBRARY -> InputExplanations.lock(this, draft);
      case LOCK_PART -> InputExplanations.part(draft);
      case AUTHORING_PART -> InputExplanations.authoringPart(draft);
      case REGISTRATION,
          MEMBER_SHAPE,
          NUMBER_REGISTRATION,
          SETTINGS_REGISTRATION,
          ROLE,
          BLOCK_PACK_FILE,
          BLOCK_PACK_FAMILY ->
          InputExplanations.component(this, draft);
      case SOLVED_DATA -> solvedData(draft);
      case NOT_CANONICAL, COMMAND_LINE -> {}
      case WRITTEN_SOLVED_MEMBER, ORPHAN_SOLVED_FILE, RESERVED_PATH_SPELLING, VIEW -> {}
      case KIT_ENTRY, KIT_BLOCK, KIT_NAME, KIT_SECTION, KIT_PART, KIT_SURFACE -> {}
      case CONFLICT -> conflict(draft);
      case OVERLAPPING_PROTECTIONS, TAKEN_FROM_SOLVED -> {}
      case LOCAL_NAME, ELEMENT_REFERENCE, OPEN_NAME -> fieldAdvice.name(this, draft, at);
      case VIEW_OUTSIDE_BOUNDS -> {}
      case TEMPLATE_INPUT,
          TEMPLATE_TYPE,
          TEMPLATE_CYCLE,
          TEMPLATE_CALL,
          TEMPLATE_ARGUMENT,
          TEMPLATE_VALUE,
          TEMPLATE_OVERRIDE,
          TEMPLATE_ROW,
          TEMPLATE_LIMIT,
          TEMPLATE_EACH ->
          template(draft);
      case PHYSICAL_COMPONENT, PHYSICAL_FLOATING_BUILD -> {}
      case PHYSICAL_FALLING, PHYSICAL_LEAF, ORIGINAL_GRAVITY_ORDER -> {}
      case PHYSICAL_SEAM, PHYSICAL_SUPPORT, PHYSICAL_MISSING_SEAM -> {}
      case PHYSICAL_UNCARRIED_SPAN, PHYSICAL_EMPTY_SPAN, PHYSICAL_SHARED_STRETCH -> {}
      case RULE_EXTENSION, RULE_FINISHED, SHARED_EVIDENCE -> {}
      case PLAN_APPLY, PLAN_UNREADABLE, PLAN_SUPPORT, PLAN_UNCHANGED, PLAN_FILL_SKIPPED -> {}
      case PLAN_STILL_BUILT -> {}
      case INDEX, INDEX_DRIFT, PLAN_STAGE, PLAN_POST, PLAN_UNDESCRIBED, PLAN_DOWNGRADE -> {}
      case SYNC_REFUSED, SYNC_ANSWER, SYNC_STREAM, SYNC_PROTOCOL -> {}
      case APPLY_SERVER, APPLY_SETTING, APPLY_ANSWER, APPLY_REFUSED, APPLY_FAILED -> {}
      case APPLY_NOT_PUT_BACK, ROLLBACK_WATER, ROLLBACK_FALLBACK, ROLLBACK_SOIL -> {}
      case APPLY_RECEIPTS, ROLLBACK_RECEIPT, CHECK_BUILD, APPLY_RECONCILE -> {}
      case APPLY_GATE, ROLLBACK_GATE, APPLY_PROTECTIONS, APPLY_FIDELITY, APPLY_LIVE -> {}
      case RENDER_VIEW, RENDER_PLAN, RENDER_ASSETS, INSPECTION_NOTE -> {}
      case SCENE_REQUEST, SCENE_PRUNE, ASSETS_BUILD -> {}
      case SERVERS_FILE, UNKNOWN_SERVER, FAMILY, CONFIRM, MANIFEST -> {}
      case ENVIRONMENT_UNREADABLE, ENVIRONMENT_BUSY, QUERY_SIZE, SNAPSHOT_PRUNE, UNKNOWN_CODE -> {}
      case SOLVE, STALE_SOLVE -> solve(draft);
      case MISPLACED_SOLVER_STORE, ORPHAN_SOLVER_STORE -> {}
      case DISTRIBUTION_INDEX, DISTRIBUTION_COMPONENT, COMPONENT_REMOVAL -> {}
      case TOOL_UPDATE -> update(draft);
    }
  }

  /// How a copy of `ae` was installed decides how it is updated.
  private static void update(Draft draft) {
    var cause = draft.finding().cause();
    if (cause == Cause.HOMEBREW) {
      draft.step("Run `brew upgrade ae`.");
    } else if (cause == Cause.OTHER_COPY) {
      draft.step("Update it the way it was installed, or use the version that replaced it.");
    } else if (cause == Cause.NO_ANSWER) {
      draft.step("Check the connection and try again.");
    } else if (cause == Cause.NO_TERMINAL) {
      draft.step("Run `ae update --yes`.");
    } else if (cause == Cause.NOT_INSTALLED) {
      draft.step("The old version is still in use.");
    }
  }

  /// Use the step for the particular template mistake when the binder supplied one.
  private void template(Draft draft) {
    var finding = draft.finding();
    if (finding instanceof Finding.Plain plain && !plain.advice().isEmpty()) {
      draft.step(FindingCatalog.boundedStep(plain.code(), plain.advice()));
    }
  }

  /// A value check can carry written sites from a template even under an ordinary value code.
  private void markedPlaces(Draft draft) {
    var finding = draft.finding();
    for (int i = 0; i < finding.marks().size(); i++) {
      var mark = finding.marks().get(i);
      var source = mark.range();
      var document = queries.documents().get(source.start().path());
      if (document == null) continue;
      var written =
          range(
              source.start().path(),
              EditorQueries.offset(document, source.start()),
              EditorQueries.offset(document, source.end()));
      if (i == 0 && source.start().equals(finding.place())) {
        draft.primary(written);
        draft.label(mark.label());
      } else {
        draft.related(written, mark.label());
      }
    }
  }

  /// Use the reason for this refusal to select the step. A stopped job's report and a list of
  /// commands for an ambiguous solver stay with the operation, apart from the finding.
  private static void solve(Draft draft) {
    var cause = draft.finding().cause();
    if (cause == Cause.STOPPED || cause == Cause.SOLVER_FAILED) {
      draft.step("Read the report and correct the inputs or the solver.");
    } else if (cause == Cause.UNKNOWN_ELEMENT) {
      draft.step("Name an extension element in the assembly.");
    } else if (cause == Cause.UNKNOWN_SOLVER) {
      draft.step("Choose a solver registered by a component the world uses.");
    } else if (cause == Cause.WRONG_KIND) {
      draft.step("Choose a solver that accepts this element's kind.");
    } else if (cause == Cause.LOCKED_LIBRARY) {
      draft.step("Choose an element outside a locked library.");
    } else if (cause == Cause.INCOMPLETE_CAPTURE) {
      draft.step("Compile the current assembly again.");
    } else if (cause == Cause.CANCELLED) {
      draft.step("Run the command again.");
    } else if (cause == Cause.NO_SOLVER) {
      draft.step(
          "Use a component that registers a solver for the element's kind, or remove the element.");
    } else if (cause == Cause.AMBIGUOUS_SOLVER) {
      draft.step(
          "Run the commands for the earlier elements in order, accepting each result, then choose"
              + " one solver for this element.");
    } else if (cause == Cause.CYCLE) {
      draft.step("Break the loop of elements that read each other's digests.");
    }
  }

  /// The winning layer matters: two structures cannot share the cell, while envelopes and firm
  /// earth may share it if they agree on its content.
  private static void conflict(Draft draft) {
    String name = ((Finding.Named) draft.finding()).name();
    String reason =
        Map.of(
                Cause.STRUCTURE, "both put a structure part in the same cell",
                Cause.EARTH, "put different firm earth in the same cell",
                Cause.ENVELOPE, "put different envelope parts in the same cell")
            .get(draft.finding().cause());
    if (reason != null)
      draft.summary("`" + name + "` and another element conflict because they " + reason + ".");
  }

  /// A solve the element waits for is the environment's to resolve, by running the solver; invalid
  /// solved data keeps the catalog's remedy.
  private static void solvedData(Draft draft) {
    if (draft.finding().pendingSolve()) {
      draft.category(Category.ENVIRONMENT).step("Run the solver and accept its result.");
    }
  }

  /// Adds the catalog's background to every explanation. A handler that wrote no step but offered a
  /// fix gets the fix as its step; otherwise the catalog supplies the next step for this cause.
  private Draft catalog(Draft draft) {
    var entry = Prose.catalog(draft.finding().code());
    if (!draft.hasSteps() && draft.firstFix().isPresent()) {
      draft.step(draft.firstFix().orElseThrow().title() + ".");
    }
    if (!draft.hasSteps()) {
      String step = Prose.step(draft.finding());
      if (!step.isEmpty()) draft.step(step);
    }
    if (!entry.explanation().isEmpty()) draft.detail(entry.explanation());
    return draft.reference("contracts/findings.json#" + draft.finding().code().text());
  }

  /// Who can resolve a finding of a code, before a handler refines it.
  private static Category category(Code code) {
    if (code == Code.SHARED_EVIDENCE) return Category.ENVIRONMENT;
    if (code == Code.RULE_EXTENSION || code == Code.RULE_FINISHED) return Category.COMPONENT;
    return switch (code.text().charAt(2)) {
      case '1', '2', '3', '4' -> Category.SOURCE;
      case '5' -> code == Code.PLAN_MERGE ? Category.INPUT : Category.SOURCE;
      default -> code == Code.STORED_FILE ? Category.INPUT : Category.ENVIRONMENT;
    };
  }

  /// Where a finding is, with the recovered block and member around it when it has a position.
  ///
  /// @param path the file, or `world.ae` for a finding with no file
  /// @param document the recovered syntax of the file, when it is a captured design file
  /// @param offset the code point offset of the finding's position, zero without one
  /// @param block the top-level block holding the position
  /// @param row the closest declared nested block holding the position
  /// @param member the member of the innermost body whose name or value holds the position
  /// @param token the token at the position
  record Located(
      String path,
      Optional<Document> document,
      int offset,
      Optional<Block> block,
      Optional<NestedQueries.Row> row,
      Optional<Member> member,
      Optional<Token> token) {}

  /// A record of a member of type `RECORDS` that a finding is about, and the fields its member
  /// declares.
  ///
  /// @param member the records member's name
  /// @param fields the fields the author can write here, in declaration order
  /// @param row the block that supplies this record, when it uses the nested spelling
  record RecordContext(
      String member,
      List<EditorResult.Field> fields,
      Optional<NestedQueries.Row> row,
      String phrase) {
    /// What the finding is about, inside a sentence.
    String owner(Block block) {
      if (row.isPresent()) {
        return "the block " + label(row.orElseThrow().block()) + " of " + label(block);
      }
      return phrase + " of " + label(block);
    }

    /// What the finding is about, as the subject that starts a sentence.
    String subject(Block block) {
      return (row.isPresent() ? "T" : "A") + owner(block).substring(1);
    }

    Optional<EditorResult.Field> field(String name) {
      return fields.stream().filter(field -> field.name().equals(name)).findFirst();
    }
  }

  /// The record a finding about a field it misses is about: the finding is placed at the record's
  /// brace, inside the list.
  Optional<RecordContext> recordAtBrace(Located at) {
    return recordContext(at, List.of("["));
  }

  /// The record a finding about a field's name or value is about: the finding is placed inside the
  /// record. A position inside a box that is a field of a record is no field of the record.
  Optional<RecordContext> recordAtField(Located at) {
    return recordContext(at, List.of("[", "{"));
  }

  /// The record of a member of type `RECORDS` that holds the position, when the braces and brackets
  /// open around it are `around`.
  private Optional<RecordContext> recordContext(Located at, List<String> around) {
    if (at.block().isEmpty()) return Optional.empty();
    var block = at.block().orElseThrow();
    if (at.row().isPresent()) return nestedRecord(at, block, around);
    if (at.member().isEmpty()) return Optional.empty();

    Member member = at.member().orElseThrow();
    List<EditorResult.Field> fields =
        queries.recordFields(at.path(), at.block().orElseThrow()).get(member.name().spelling());
    if (fields == null || at.offset() < member.name().end()) return Optional.empty();

    String name = member.name().spelling();
    var facts =
        queries
            .presentation(at.path(), block)
            .map(p -> p.member(name))
            .orElse(EditorResult.MemberPresentation.EMPTY);
    return opening(at, member).shape().equals(around)
        ? Optional.of(
            new RecordContext(
                name,
                fields,
                Optional.empty(),
                org.assemblyengine.engine.language.FieldNames.row(name, facts)))
        : Optional.empty();
  }

  /// A missing row field points at the header. A field value can itself hold a box.
  private Optional<RecordContext> nestedRecord(Located at, Block block, List<String> around) {
    var row = at.row().orElseThrow();
    if (around.size() == 1) {
      if (row.block().kind().start() != at.offset()) return Optional.empty();
    } else {
      if (at.member().isEmpty()) return Optional.empty();
      var value = at.member().orElseThrow().value();
      if (!value.isEmpty()
          && value.getFirst().spelling().equals("{")
          && at.offset() > value.getFirst().start()) return Optional.empty();
    }
    var fields =
        row.fields(kind(at.path(), block).orElseThrow()).stream()
            .filter(field -> !row.inferred(field.name()))
            .toList();
    return Optional.of(new RecordContext(row.word().member().text(), fields, at.row(), ""));
  }

  /// The nearest open delimiter identifies the particular record, even among identical siblings.
  private record Opening(List<String> shape, int index) {}

  /// Find the delimiters in effect just before the token at this position.
  private Opening opening(Located at, Member member) {
    List<Opening> open =
        openings.computeIfAbsent(
            range(at.path(), member.name().start(), member.name().end()),
            _ -> openings(member.value()));
    int before = EditorSyntax.firstIndex(member.value(), token -> at.offset() <= token.start());
    return open.get(before);
  }

  /// The index of the current record's opening brace, once the caller has identified the row.
  int rowStart(Located at, Member member) {
    return opening(at, member).index();
  }

  /// The field that holds a box, at its name for a missing corner or inside its braces for a
  /// written one. The latter has a name and equals sign immediately before the opening brace.
  Optional<String> recordBox(Located at, Cause cause) {
    Member member = at.member().orElseThrow();
    if (cause == Cause.MISSING) {
      return recordAtField(at)
          .flatMap(record -> at.token().flatMap(token -> record.field(token.spelling())))
          .filter(field -> field.type().equals("BOX"))
          .map(EditorResult.Field::name);
    }
    Opening open = opening(at, member);
    if (!open.shape().equals(List.of("[", "{", "{")) || open.index() < 2) return Optional.empty();
    return Optional.of(member.value().get(open.index() - 2).spelling());
  }

  /// The same remaining members apply to every unknown member of this block.
  Map<String, String> remaining(String path, Block block, Map<String, String> declared) {
    return remaining.computeIfAbsent(
        range(path, block.kind().start(), block.end()),
        _ -> {
          var available = new LinkedHashMap<>(declared);
          var rows =
              kind(path, block).map(found -> NestedQueries.rows(found, block)).orElse(List.of());
          EditorQueries.assigned(block.members(), rows).forEach(available::remove);
          return available;
        });
  }

  /// Read only the members of the braces immediately enclosing the finding.
  List<Member> nestedMembers(Located at) {
    Member member = at.member().orElseThrow();
    List<Token> tokens = member.value();
    int start = opening(at, member).index();
    if (start < 0) return List.of();
    int end = EditorSyntax.closing(tokens, start, tokens.size());
    return end < 0 ? List.of() : EditorSyntax.members(tokens, start + 1, end);
  }

  /// Index each member once. The deepest shape a finding needs is the box of a field in a record.
  private static List<Opening> openings(List<Token> value) {
    var open = new ArrayList<Integer>();
    var before = new ArrayList<Opening>(value.size() + 1);
    Opening now = new Opening(List.of(), -1);
    before.add(now);
    for (int i = 0; i < value.size(); i++) {
      String text = value.get(i).spelling();
      boolean opens = text.equals("{") || text.equals("[");
      boolean closes = (text.equals("}") || text.equals("]")) && !open.isEmpty();
      if (opens) open.add(i);
      if (closes) open.removeLast();
      if (opens || closes) {
        List<String> shape =
            open.size() > 3
                ? List.of()
                : open.stream().map(index -> value.get(index).spelling()).toList();
        now = new Opening(shape, open.isEmpty() ? -1 : open.getLast());
      }
      before.add(now);
    }
    return before;
  }

  /// Locates a finding in the captured sources.
  Located locate(Finding finding) {
    return switch (finding.place()) {
      case Place.Position position -> position(position);
      case Place.WholeFile file ->
          new Located(
              file.path(),
              Optional.ofNullable(queries.documents().get(file.path())),
              0,
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty());
      case Place.None _ ->
          new Located(
              Language.SITE_FILE,
              Optional.empty(),
              0,
              Optional.empty(),
              Optional.empty(),
              Optional.empty(),
              Optional.empty());
    };
  }

  /// Locates a line and column, and the block, member and token there.
  private Located position(Place.Position position) {
    Document document = queries.documents().get(position.path());
    if (document == null) {
      return new Located(
          position.path(),
          Optional.empty(),
          0,
          Optional.empty(),
          Optional.empty(),
          Optional.empty(),
          Optional.empty());
    }

    int offset = EditorQueries.offset(document, position);
    // A block without a closer ends where the next starts. The offset they share is the earlier's.
    Optional<Block> block =
        EditorSyntax.firstPassing(document.blocks(), b -> offset <= b.end())
            .filter(b -> b.kind().start() <= offset)
            .map(b -> b.at(offset));
    var row =
        block
            .filter(b -> !b.children().isEmpty())
            .flatMap(b -> nested(position.path(), b).at(b, offset));
    Optional<Member> member =
        block
            .map(b -> row.map(NestedQueries.Row::block).orElse(b))
            .flatMap(b ->
                EditorSyntax.firstPassing(b.members(), m -> offset <= memberEnd(m))
                    .filter(m -> m.name().start() <= offset));
    return new Located(
        position.path(),
        Optional.of(document),
        offset,
        block,
        row,
        member,
        EditorQueries.tokenAt(document, offset));
  }

  /// Reuse the same index for all findings in this element.
  NestedQueries.Index nested(String path, Block block) {
    return nested.computeIfAbsent(
        range(path, block.kind().start(), block.end()),
        _ ->
            new NestedQueries.Index(
                kind(path, block)
                    .map(declaration -> NestedQueries.rows(declaration, block))
                    .orElse(List.of())));
  }

  /// The end of a member: after its value's last token, or its name when it has no value.
  static int memberEnd(Member member) {
    return member.value().isEmpty() ? member.name().end() : member.value().getLast().end();
  }

  // Shared facts about the compile, for the handlers.

  EditorResult result() {
    return result;
  }

  SyntaxTrials trials() {
    return trials;
  }

  /// The finding of `AE3510` of each element that a lowerer's read refused, by the element's name.
  /// A finding names the setting and not the element, so it is matched by the element whose name it
  /// is placed at. An element a rule or a report contributor refused was lowered and kept its
  /// cells, so its finding is no reason for another element to fail and is left out. The map is
  /// made on the first ask and kept, since every dependency asks.
  Map<String, Finding> settingRefusals() {
    Map<String, Finding> found = settingRefusals;
    if (found != null) {
      return found;
    }

    var lowered = new LinkedHashSet<String>();
    result.bound().stream()
        .flatMap(bound -> bound.elements().stream())
        .filter(element -> element.cells().isPresent())
        .forEach(element -> lowered.add(queries.identity(element.name())));
    found = new LinkedHashMap<>();
    for (EditorResult.Diagnostic diagnostic : result.findings()) {
      Finding finding = diagnostic.finding();
      if (finding.code() != Code.SETTING) continue;

      Optional<Block> block = locate(finding).block();
      if (block.isEmpty()) continue;
      String name = queries.identity(block.orElseThrow().instanceName());
      if (!lowered.contains(name)) found.putIfAbsent(name, finding);
    }
    settingRefusals = found;
    return found;
  }

  /// The first finding of lowering that names each element. The map is made on the first ask and
  /// kept, since every dependency asks.
  Map<String, Finding> loweringFindings() {
    Map<String, Finding> found = loweringFindings;
    if (found != null) {
      return found;
    }

    found = new LinkedHashMap<>();
    for (EditorResult.Diagnostic diagnostic : result.findings()) {
      if (diagnostic.finding() instanceof Finding.Named named && named.code() == Code.LOWERING) {
        found.putIfAbsent(queries.identity(named.name()), named);
      }
    }
    loweringFindings = found;
    return found;
  }

  EditorQueries queries() {
    return queries;
  }

  /// The text between two code point offsets of a captured file. The file is held as code points,
  /// since finding an offset in a string that has a character outside Latin-1 reads all of it.
  String slice(String path, int start, int end) {
    int[] text = texts.computeIfAbsent(path, this::codePoints);
    int from = Math.max(0, Math.min(start, text.length));
    int to = Math.max(0, Math.min(end, text.length));
    return new String(text, from, to - from);
  }

  private int[] codePoints(String path) {
    EditorResult.Source source = result.sources().get(path);
    if (source == null) return new int[0];
    return new String(source.bytes(), StandardCharsets.UTF_8).codePoints().toArray();
  }

  /// The one-based line of a code point offset in a captured file.
  int line(String path, int offset) {
    Document document = queries.documents().get(path);
    return document == null ? 1 : document.source().lineColumn(offset).line();
  }

  /// A range in a captured file.
  static EditorQuery.Range range(String path, int start, int end) {
    return new EditorQuery.Range(path, start, end);
  }

  /// A block as a reader names it, such as `` `cells floor` ``.
  static String label(Block block) {
    return "`" + block.kind().spelling() + " " + block.instanceName() + "`";
  }

  /// The block's source text with one range replaced, for an example written with its own names.
  String rewritten(String path, Block block, int start, int end, String replacement) {
    return slice(path, block.kind().start(), start) + replacement + slice(path, end, block.end());
  }

  /// Each top-level element declaration in the captured files, by identity. The map is made on the
  /// first ask and kept, since each finding about a name asks and every design file is read to make
  /// it.
  Map<String, List<EditorQueries.Declaration>> declarations() {
    Map<String, List<EditorQueries.Declaration>> found = declarations;
    if (found != null) {
      return found;
    }

    var byName = new LinkedHashMap<String, List<EditorQueries.Declaration>>();
    for (EditorQueries.Declaration declaration : queries.elementHeaders()) {
      if (!queries.templates().available(declaration)) continue;
      String name = queries.identity(declaration.block().instanceName());
      byName.computeIfAbsent(name, _ -> new ArrayList<>()).add(declaration);
    }
    declarations = byName;
    return byName;
  }

  /// The reported name can be qualified for display. Use the declaration at the finding to
  /// distinguish a qualified element from an invalid dotted local name.
  List<EditorQueries.Declaration> designNames(Located at) {
    if (at.block().isEmpty()) return List.of();
    var groups = designNames;
    if (groups == null) {
      groups = new LinkedHashMap<>();
      for (var entry : queries.documents().entrySet()) {
        String path = entry.getKey();
        if (queries.header(path)) continue;
        for (Block block : entry.getValue().blocks()) {
          String kind = block.kind().spelling();
          if (queries.element(path, block).isEmpty()
              && !kind.equals("view")
              && !kind.equals("protection")) continue;
          String identity = queries.designName(block);
          groups
              .computeIfAbsent(identity, _ -> new ArrayList<>())
              .add(new EditorQueries.Declaration(path, block));
        }
      }
      designNames = groups;
    }
    return groups.getOrDefault(queries.designName(at.block().orElseThrow()), List.of());
  }

  /// A suggested spelling can have several declarations, even when it is the sole nearby name.
  void definition(Draft draft, String name) {
    var matches = declarations().getOrDefault(queries.identity(name), List.of());
    if (matches.size() != 1) return;
    var declaration = matches.getFirst();
    Token token = declaration.block().name();
    draft.related(
        range(declaration.path(), token.start(), token.end()),
        "`" + declaration.block().instanceName() + "` is declared here.");
  }

  /// The declared element names, to compare with a written one.
  Near.Names elementNames() {
    Near.Names found = elementNames;
    if (found == null) {
      found = queries.elementNames(declarations().keySet());
      elementNames = found;
    }
    return found;
  }

  /// The block ids the captured registry lists, or none, to compare with a written one.
  Near.Names blockNames() {
    Near.Names found = blockNames;
    if (found == null) {
      found =
          new Near.Names(result.metadata().map(EditorResult.Metadata::blockIds).orElse(List.of()));
      blockNames = found;
    }
    return found;
  }

  /// The names the list of a member holds, as words or strings. They are kept for the member, since
  /// each unknown name in its list asks. The names a list leaves out are not kept, as that would
  /// take memory for each member and element together.
  Set<String> listed(String path, Member member) {
    return listed.computeIfAbsent(
        range(path, member.name().start(), member.name().end()),
        _ ->
            member.value().stream()
                .map(item -> queries.identity(item.spelling().replace("\"", "")))
                .collect(Collectors.toCollection(LinkedHashSet::new)));
  }

  /// What the reads of this compile could name.
  ReadExplanations.Nameable nameable() {
    ReadExplanations.Nameable found = nameable;
    if (found == null) {
      found = new ReadExplanations.Nameable(this);
      nameable = found;
    }
    return found;
  }

  /// The registered kind a block of a file is, when it is an unambiguous extension kind.
  Optional<EditorResult.Kind> kind(String path, Block block) {
    String name = block.kind().spelling();
    return queries
        .component(path, name)
        .filter(component -> !component.equals("kernel"))
        .flatMap(component ->
            result.metadata().stream()
                .flatMap(metadata -> metadata.kinds().stream())
                .filter(k -> k.component().equals(component) && k.name().equals(name))
                .findFirst());
  }

  /// What a value of a name member or field is called. An open name may name a thing no element
  /// holds, so only a name is asked for there.
  static String nameText(EditorResult.@Nullable LocalNames names) {
    boolean open = names != null && names.use() == EditorResult.NameUse.OPEN;
    return open ? "a name" : "a name of this element";
  }

  /// How a member type is written, for a reader who has to write a value of it.
  ///
  /// @param names the scope and use of a member or field of type `NAME`, and null for another type
  static String typeText(String type, EditorResult.@Nullable LocalNames names) {
    return switch (type) {
      case "BOX" -> "a box, written `{ min = [x, y, z] max = [x, y, z] }`";
      case "POINT" -> "a position, written `[x, y, z]`";
      case "INTEGER" -> "an integer, such as `4`";
      case "NUMBER" -> "an integer, a decimal or a fraction, such as `4`, `6.25` or `1/6`";
      case "RESOURCE_ID" -> "a resource id in quotes, such as `\"minecraft:stone\"`";
      case "ELEMENT" -> "the name of another element, written as a word such as `floor`";
      case "ELEMENTS" -> "a list of element names, written as words such as `[floor, roof]`";
      case "DATA_FILE" -> "the path of a file under `data/` in quotes, such as `\"heights.json\"`";
      case "POSITIONS" -> "a list of positions, such as `[[0, 64, 0], [4, 64, 0]]`";
      case "INTEGERS" -> "a list of integers, such as `[3, 0, 5]`";
      case "CHOICE" -> "one of the words its element kind lists, written without quotes";
      case "RECORDS" ->
          "a list of records in brackets, each written `{ ... }` with the fields its element kind"
              + " lists";
      case "LANGUAGE_VERSION" -> "the language version, `1`";
      case "STRING" -> "a string in quotes";
      case "SLOT" -> "the name of a slot, written as a word such as `left`";
      case "NAME" -> nameText(names) + ", written as a word such as `deck`";
      case "ADOPTION" -> "the word `in_place`";
      case "PROPERTIES" -> "a record of block properties, such as `{ facing = north }`";
      case "LOOK" -> "the word `top` or `iso`";
      case "WORLD_FORMAT" -> "the world format, `2`";
      case "COMPONENT_IDS" -> "a list of component ids in quotes, such as `[\"example.shapes\"]`";
      case "USES" -> "a list of component ids in quotes, such as `[\"example.pulses\"]`";
      case "ROLES" -> "a list of role names in quotes, such as `[\"core:base\"]`";
      default -> "a value of type " + type;
    };
  }

  /// A value of a member type to show in an example, marked as a placeholder where the reader has
  /// to choose it.
  static String exampleValue(String type) {
    return switch (type) {
      case "BOX" -> "{ min = [0, 0, 0] max = [0, 0, 0] }";
      case "POINT" -> "[0, 0, 0]";
      case "INTEGER", "NUMBER" -> "0";
      case "RESOURCE_ID" -> "\"<namespace>:<block>\"";
      case "ELEMENT" -> "<element name>";
      case "DATA_FILE" -> "\"<file under data/>\"";
      case "POSITIONS" -> "[[0, 0, 0]]";
      case "LANGUAGE_VERSION" -> "1";
      case "WORLD_FORMAT" -> "2";
      case "COMPONENT_IDS" -> "[\"example.shapes\"]";
      case "ADOPTION" -> "in_place";
      case "PROPERTIES" -> "{ facing = north }";
      case "LOOK" -> "top";
      case "CHOICE", "SLOT" -> "<word>";
      case "NAME" -> "<name>";
      case "USES", "ROLES", "RECORDS", "ELEMENTS", "INTEGERS" -> "[]";
      default -> "\"<value>\"";
    };
  }
}
