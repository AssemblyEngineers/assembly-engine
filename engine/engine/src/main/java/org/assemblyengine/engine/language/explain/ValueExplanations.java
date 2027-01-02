package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.Binder;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.explain.Explainer.Located;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// Explains findings about the values members hold and the boxes elements cover.
final class ValueExplanations {
  private static final List<String> AXES = List.of("x", "y", "z");
  // The most characters a block state property name or value carries.
  private static final int MAX_PROPERTY_TEXT = 64;
  // The grammar's `Name`, which a word is.
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  private ValueExplanations() {}

  /// Explains a rejected member or record field value (`AE2004` and `AE2500`).
  static void value(Explainer explainer, Draft draft, Located at) {
    var finding = (Finding.Named) draft.finding();
    if (finding.code() == Code.CHOICE && !finding.reason().isEmpty()) {
      draft.fact("member", finding.name()).fact("expected_type", "CHOICE")
          .summary(finding.reason());
      return;
    }
    if (finding.code() == Code.VALUE && !finding.reason().isEmpty()) {
      draft
          .fact("member", finding.name())
          .fact("expected_type", "POINT")
          .summary(finding.message())
          .step(finding.reason());
      return;
    }
    ValueContext value = context(explainer, at, finding.name());
    Cause cause = draft.finding().cause();
    draft.fact("member", value.name()).fact("expected_type", value.type());
    // An inverted box is placed at its member's name, so the token there is not its value.
    if (cause != Cause.INVERTED_BOX) draft.fact("actual", value.actual());

    if (cause == Cause.WRONG_TYPE && inProperties(at)) {
      propertyValue(draft, value);
    } else if (cause == Cause.WRONG_TYPE) {
      wrongType(draft, at, value);
    } else if (cause == Cause.QUOTED_WORD) {
      quotedWord(draft, at, value);
    } else if (cause == Cause.MALFORMED_RESOURCE_ID) {
      resourceId(explainer, draft, at, value.owner(), value.name());
    } else if (cause == Cause.INVERTED_BOX) {
      invertedBox(draft, at, value.owner());
    } else if (cause == Cause.UNSUPPORTED_CHOICE) {
      unsupportedChoice(explainer, draft, at, value);
    } else {
      unsupportedKernelValue(draft, cause, value.actual());
    }
  }

  /// These kernel members have fixed choices outside the extension registry.
  private static void unsupportedKernelValue(Draft draft, Cause cause, String actual) {
    if (cause == Cause.UNSUPPORTED_LANGUAGE) {
      draft
          .summary(
              "`language` asks for version " + actual + ", but this engine reads only version `1`.")
          .step(
              "Write `language = 1`, or use an engine that reads the version this assembly was written"
                  + " for.");
    } else if (cause == Cause.UNSUPPORTED_ADOPTION) {
      draft
          .summary("`adopt` takes only the word `in_place`, but it holds " + actual + ".")
          .step(
              "Write `adopt = in_place` to adopt the cells that already hold what the element"
                  + " sets, or remove `adopt`.");
    } else if (cause == Cause.UNSUPPORTED_LOOK) {
      draft
          .summary("`look` takes the word `top` or `iso`, but it holds " + actual + ".")
          .step("Write `look = top` for a plan view or `look = iso` for an isometric one.");
    }
  }

  /// The value expected by the declaration and what the captured source shows at the finding.
  private record ValueContext(
      String name,
      String owner,
      String type,
      String actual,
      Optional<EditorResult.Field> field,
      Optional<EditorResult.LocalNames> names) {}

  /// Inside a record, the field's declaration supplies the type and any accepted choices.
  private static ValueContext context(Explainer explainer, Located at, String name) {
    // A value inside a record of a list is a field's, and the field's type is the member's own.
    Optional<Explainer.RecordContext> record = explainer.recordAtField(at);
    Optional<EditorResult.Field> field = record.flatMap(context -> context.field(name));
    String owner =
        record.isPresent()
            ? record.orElseThrow().owner(at.block().orElseThrow())
            : at.block().map(Explainer::label).orElse("The block");
    String type =
        field.map(EditorResult.Field::type).orElseGet(() -> expectedType(explainer, at, name));
    Optional<EditorResult.LocalNames> names =
        record.isPresent()
            ? field.flatMap(EditorResult.Field::names)
            : at.block()
                .flatMap(block -> explainer.queries().registered(at.path(), block))
                .map(kind -> kind.names().get(name));
    return new ValueContext(name, owner, type, actual(at), field, names);
  }

  /// Whether the position is inside the braces of the `properties` member of a `cells` block, where
  /// each entry is a block property rather than a member of the block.
  static boolean inProperties(Located at) {
    if (at.block().isEmpty() || at.member().isEmpty()) return false;
    var member = at.member().orElseThrow();
    return at.block().orElseThrow().kind().spelling().equals("cells")
        && member.name().spelling().equals("properties")
        && !member.value().isEmpty()
        && member.value().getFirst().spelling().equals("{")
        && at.offset() > member.value().getFirst().start();
  }

  /// A property of a `properties` member holds a word, or for its value a whole number, of at most
  /// 64 characters, which is what a block state can carry.
  private static void propertyValue(Draft draft, ValueContext value) {
    if (value.name().length() > MAX_PROPERTY_TEXT) {
      // The finding is at the name, so the advice is about the name and does not repeat it.
      draft
          .summary(
              "A property name in the `properties` of "
                  + value.owner()
                  + " is "
                  + value.name().length()
                  + " characters long, but a block state carries at most "
                  + MAX_PROPERTY_TEXT
                  + ".")
          .step(
              "Use the name the block's property has, which is at most "
                  + MAX_PROPERTY_TEXT
                  + " characters.");
      return;
    }
    draft
        .summary(
            "`"
                + value.name()
                + "` in the `properties` of "
                + value.owner()
                + " must be a word, or a whole number for its value, of at most 64 characters, but"
                + " it is "
                + value.actual()
                + ".")
        .step(
            "Write `"
                + value.name()
                + " = north` with the word or the number the block property takes, without quotes"
                + " or brackets.");
  }

  /// Examples with placeholders require a choice before they can be used as a replacement.
  private static void wrongType(Draft draft, Located at, ValueContext value) {
    String example = Explainer.exampleValue(value.type());
    draft
        .summary(
            "`"
                + value.name()
                + "` of "
                + value.owner()
                + " must be "
                + Explainer.typeText(value.type(), value.names().orElse(null))
                + ", but it is "
                + value.actual()
                + ".")
        .step(
            "Write `"
                + value.name()
                + " = "
                + example.replace("\n", " ").replaceAll(" +", " ")
                + "`"
                + (example.contains("<")
                    ? ", choosing the parts in angle brackets."
                    : ", with the values you mean."));
    quoteWord(draft, at, value.type());
  }

  /// A quoted word only gets an edit when the unquoted spelling is a grammatical name.
  private static void quotedWord(Draft draft, Located at, ValueContext value) {
    draft
        .summary(
            "`"
                + value.name()
                + "` of "
                + value.owner()
                + " takes a word, which is written without quotes, but it holds "
                + value.actual()
                + ".")
        .step("Write the value without quotes.");
    unquoteWord(draft, at);
  }

  /// Choice advice uses the field's own vocabulary inside a record, in declaration order.
  private static void unsupportedChoice(
      Explainer explainer, Draft draft, Located at, ValueContext value) {
    if (at.block().isEmpty()) return;
    List<String> words =
        value
            .field()
            .map(EditorResult.Field::choices)
            .orElseGet(() ->
                explainer
                    .queries()
                    .choices(at.path(), at.block().orElseThrow())
                    .getOrDefault(value.name(), List.of()));
    if (words.isEmpty()) return;
    String written = at.token().orElseThrow().spelling();
    String listed = FieldAdvice.values(written, words);
    draft
        .summary(
            "`"
                + value.name()
                + "` of "
                + value.owner()
                + " takes "
                + listed
                + (words.size() <= 8 ? ", but it holds " : ". It holds ")
                + value.actual()
                + ".")
        .step(
            FieldAdvice.step(
                written,
                words,
                words.size() > 8
                    ? "Choose an accepted value from completion."
                    : "Write `" + value.name() + " = ` and one of those words."));
    if (words.size() > 8) {
      draft.detail("The choices in declaration order are " + quoted(words) + ".");
    }
  }

  /// The member types that take a string, where a word is the wrong spelling and quotes are the
  /// fix.
  private static final List<String> STRING_TYPES =
      List.of(
          "STRING",
          "RESOURCE_ID",
          "DATA_FILE",
          "SOLVED",
          "SOLVED_DATA_FILE",
          "USES",
          "ROLES",
          "COMPONENT_IDS");

  /// The member types whose value is a list of strings, where a word is fixed only as an item.
  private static final List<String> LIST_TYPES = List.of("USES", "ROLES", "COMPONENT_IDS");

  /// Offers the catalog's fix that adds the quotes around a word that stands where a string
  /// belongs. A word in a member that takes no text has none, since quotes would not fix it, and
  /// neither has a word that is the whole value of a member that takes a list, since the quoted
  /// string is still not a list.
  private static void quoteWord(Draft draft, Located at, String type) {
    Optional<FindingCatalog.Fix> fix = FindingCatalog.fix(Code.VALUE, Cause.WRONG_TYPE);
    if (fix.isEmpty()
        || !STRING_TYPES.contains(type)
        || (LIST_TYPES.contains(type) && wholeValue(at))
        || at.token().filter(token -> token.kind() == Tokens.Kind.NAME).isEmpty()) {
      return;
    }

    Token word = at.token().orElseThrow();
    draft.fix(
        new Explanation.Fix(
            fix.orElseThrow().title(),
            fix.orElseThrow().effect(),
            List.of(
                new Explanation.Edit(
                    Explainer.range(at.path(), word.start(), word.end()),
                    "\"" + word.spelling() + "\"")),
            true));
  }

  /// Whether the member's value is the one token the finding is at, rather than a list holding it.
  private static boolean wholeValue(Located at) {
    return at.member()
        .map(member ->
            member.value().stream().filter(token -> token.kind() != Tokens.Kind.COMMENT).count()
                == 1)
        .orElse(false);
  }

  /// Offers the catalog's fix that removes the quotes of a string whose characters are a name.
  private static void unquoteWord(Draft draft, Located at) {
    Optional<FindingCatalog.Fix> fix = FindingCatalog.fix(Code.VALUE, Cause.QUOTED_WORD);
    Optional<Token> string = stringAt(at);
    if (fix.isEmpty()
        || string.isEmpty()
        || !NAME.matcher(EditorQueries.string(string.orElseThrow())).matches()) {
      return;
    }

    Token quoted = string.orElseThrow();
    draft.fix(
        new Explanation.Fix(
            fix.orElseThrow().title(),
            fix.orElseThrow().effect(),
            List.of(
                new Explanation.Edit(
                    Explainer.range(at.path(), quoted.start(), quoted.end()),
                    EditorQueries.string(quoted))),
            true));
  }

  /// A resource id that is too long, without a namespace or with characters it may not hold.
  private static void resourceId(
      Explainer explainer, Draft draft, Located at, String owner, String name) {
    Optional<Token> token = stringAt(at);
    String written = token.map(EditorQueries::string).orElse("");
    // The string is not repeated, and no other id is near enough to one so long to be offered.
    if (written.length() > ResourceLocation.MAX_LENGTH) {
      draft.summary(
          "`"
              + name
              + "` of "
              + owner
              + " holds a string of "
              + written.length()
              + " characters, which is not a resource id: a resource id has at most "
              + ResourceLocation.MAX_LENGTH
              + " characters, its namespace and colon included.");
      draft.step(
          "Write the id of the thing you mean, which is shorter than what the string holds.");
      return;
    }
    draft.summary(
        "`"
            + name
            + "` of "
            + owner
            + " holds `\""
            + written
            + "\"`, which is not a resource id: a resource id is a namespace, a colon and a path,"
            + " all lower case, such as `\"minecraft:stone\"`.");
    if (token.isEmpty() || name.equals("dimension")) return;

    Near.Names blocks = explainer.blockNames();
    Optional<String> candidate =
        blocks.contains("minecraft:" + written)
            ? Optional.of("minecraft:" + written)
            : blocks.single(written);
    if (candidate.isPresent()) {
      String fixed = candidate.orElseThrow();
      draft
          .summary(draft.summaryText() + " The selected registry lists `" + fixed + "`.")
          .fix(
              new Explanation.Fix(
                  "Use `" + fixed + "`",
                  "`"
                      + name
                      + "` names the block `"
                      + fixed
                      + "`, which the selected registry lists.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(
                              at.path(), token.orElseThrow().start(), token.orElseThrow().end()),
                          "\"" + fixed + "\"")),
                  true));
      return;
    }
    if (blocks.isEmpty()) {
      draft.step(
          "Write the id with its namespace, such as `\"minecraft:"
              + written
              + "\"` for a vanilla"
              + " block. With a registry selected, the editor can check that the block exists.");
    } else {
      draft.step("Write the id of a block the registry lists, with its namespace.");
    }
  }

  /// A box whose `min` is above its `max` on some axis.
  private static void invertedBox(Draft draft, Located at, String owner) {
    Optional<Corners> corners = corners(at);
    if (corners.isEmpty()) return;
    Corners box = corners.orElseThrow();
    var axes = new ArrayList<String>();
    var edits = new ArrayList<Explanation.Edit>();
    for (int axis = 0; axis < 3; axis++) {
      Token low = box.min().get(axis);
      Token high = box.max().get(axis);
      if (Long.parseLong(low.spelling()) > Long.parseLong(high.spelling())) {
        axes.add(AXES.get(axis) + " (min " + low.spelling() + ", max " + high.spelling() + ")");
        edits.add(
            new Explanation.Edit(
                Explainer.range(at.path(), low.start(), low.end()), high.spelling()));
        edits.add(
            new Explanation.Edit(
                Explainer.range(at.path(), high.start(), high.end()), low.spelling()));
      }
    }
    draft
        .summary(
            "The box of "
                + owner
                + " is inverted on "
                + String.join(" and ", axes)
                + ". A box's `min` must be at or below its `max` on every axis.")
        .fact("inverted_axes", String.join(", ", axes))
        .step(
            "Swap `min` and `max` on "
                + (axes.size() == 1 ? "that axis" : "those axes")
                + " if the corners are right but in the wrong order, or correct the number that is"
                + " wrong.")
        .fix(
            new Explanation.Fix(
                "Swap min and max on the inverted " + (axes.size() == 1 ? "axis" : "axes"),
                "The box then covers the cells between the two corners as written. If one number"
                    + " is a typo instead, correct that number rather than swapping.",
                edits,
                false));
  }

  /// The integer tokens of a box's `min` and `max`.
  private record Corners(List<Token> min, List<Token> max) {
    private Corners {
      min = List.copyOf(min);
      max = List.copyOf(max);
    }
  }

  /// Reads the corners of the box value the position is in.
  private static Optional<Corners> corners(Located at) {
    if (at.member().isEmpty()) return Optional.empty();
    List<Token> value = at.member().orElseThrow().value();
    List<Token> min = integersAfter(value, "min");
    List<Token> max = integersAfter(value, "max");
    return min.size() == 3 && max.size() == 3
        ? Optional.of(new Corners(min, max))
        : Optional.empty();
  }

  /// The integers of the list that follows a name in a value's tokens.
  private static List<Token> integersAfter(List<Token> tokens, String name) {
    var integers = new ArrayList<Token>();
    for (int i = 0; i < tokens.size(); i++) {
      if (tokens.get(i).spelling().equals(name)) {
        for (int j = i + 1; j < tokens.size() && !tokens.get(j).spelling().equals("]"); j++) {
          if (tokens.get(j).kind() == Tokens.Kind.INTEGER) integers.add(tokens.get(j));
        }
        return integers;
      }
    }
    return integers;
  }

  /// The type the finding's member is declared with.
  private static String expectedType(Explainer explainer, Located at, String name) {
    if (at.block().isEmpty()) return "";
    String declared = explainer.queries().members(at.path(), at.block().orElseThrow()).get(name);
    if (declared != null) return declared;
    // A member a design may not write, such as a solved one, still has the type a word is wrong in.
    String held =
        explainer
            .queries()
            .registered(at.path(), at.block().orElseThrow())
            .map(kind -> kind.members().get(name))
            .orElse(null);
    if (held != null) return held;
    return Binder.editorBoxMembers().getOrDefault(name, "");
  }

  /// What the value at the position is, as a reader would call it.
  private static String actual(Located at) {
    if (at.token().isEmpty()) return "missing";
    Token token = at.token().orElseThrow();
    return switch (token.kind()) {
      case INTEGER -> "the integer `" + token.spelling() + "`";
      case NUMBER -> "the number `" + token.spelling() + "`";
      case STRING -> "the string `" + token.spelling() + "`";
      case NAME -> "the word `" + token.spelling() + "`";
      case PUNCTUATION ->
          token.spelling().equals("[")
              ? "a list"
              : token.spelling().equals("{") ? "a record" : "`" + token.spelling() + "`";
      case COMMENT, PLACEHOLDER, OTHER -> "`" + token.spelling() + "`";
    };
  }

  /// The complete string token at the position.
  private static Optional<Token> stringAt(Located at) {
    return at.token().filter(EditorQueries::completeString);
  }

  /// `AE3001`: an element whose box reaches outside the site's bounds.
  static void outsideBounds(Explainer explainer, Draft draft, Located at) {
    Optional<long[]> bounds = siteBounds(explainer);
    Optional<long[]> box = elementBox(explainer, at);
    String owner = at.block().map(Explainer::label).orElse("The element");
    if (bounds.isEmpty() || box.isEmpty()) return;

    String header = explainer.queries().assemblyHeader();
    long[] site = bounds.orElseThrow();
    long[] element = box.orElseThrow();
    var outside = new ArrayList<String>();
    for (int axis = 0; axis < 3; axis++) {
      if (element[axis] < site[axis] || element[axis + 3] > site[axis + 3]) {
        outside.add(
            AXES.get(axis)
                + ": it covers "
                + element[axis]
                + " to "
                + element[axis + 3]
                + ", the assembly "
                + site[axis]
                + " to "
                + site[axis + 3]);
      }
    }
    draft
        .summary(
            owner
                + " reaches outside the assembly's bounds on "
                + String.join("; ", outside)
                + ". A plan may only set cells inside the bounds in `"
                + header
                + "`.")
        .fact("outside", String.join("; ", outside))
        .step(
            "Move or shrink the element so it fits, or widen `bounds` in `"
                + header
                + "` if the assembly"
                + " really is larger.");
  }

  /// The assembly's bounds as min x, y, z then max x, y, z, when the header spells them.
  private static Optional<long[]> siteBounds(Explainer explainer) {
    String path = explainer.queries().assemblyHeader();
    Document site = explainer.queries().documents().get(path);
    if (site == null) return Optional.empty();
    String kind = path.equals(Language.SITE_FILE) ? "site" : "assembly";
    return site.blocks().stream()
        .filter(block -> block.kind().spelling().equals(kind))
        .flatMap(block -> block.members().stream())
        .filter(member -> member.name().spelling().equals("bounds"))
        .findFirst()
        .flatMap(ValueExplanations::box);
  }

  /// An element's box: a kernel block's `box`, or the cells an extension element was lowered to.
  private static Optional<long[]> elementBox(Explainer explainer, Located at) {
    if (at.block().isEmpty()) return Optional.empty();
    Block block = at.block().orElseThrow();
    Optional<long[]> written =
        block.members().stream()
            .filter(member -> member.name().spelling().equals("box"))
            .findFirst()
            .flatMap(ValueExplanations::box);
    if (written.isPresent()) return written;
    return explainer.result().bound().stream()
        .flatMap(bound -> bound.elements().stream())
        .filter(element -> element.name().equals(block.name().spelling()))
        .flatMap(element -> element.box().stream())
        .findFirst()
        .map(b -> new long[] {b.minX(), b.minY(), b.minZ(), b.maxX(), b.maxY(), b.maxZ()});
  }

  /// The six integers of a box value.
  private static Optional<long[]> box(Member member) {
    List<Token> min = integersAfter(member.value(), "min");
    List<Token> max = integersAfter(member.value(), "max");
    if (min.size() != 3 || max.size() != 3) return Optional.empty();
    long[] box = new long[6];
    for (int axis = 0; axis < 3; axis++) {
      box[axis] = Long.parseLong(min.get(axis).spelling());
      box[axis + 3] = Long.parseLong(max.get(axis).spelling());
    }
    return Optional.of(box);
  }

  /// `AE5001`: cells that cannot be planned.
  static void planCells(Explainer explainer, Draft draft, Located at) {
    if (at.block().isEmpty()) return;
    if (draft.finding().cause() == Cause.UNLISTED_BLOCK) unlistedBlock(explainer, draft, at);
    if (draft.finding().cause() == Cause.INVALID_STATE) invalidState(explainer, draft, at);
  }

  /// A property written in a `properties` member and the token of its value.
  private record Pair(Token name, Token value) {}

  /// The properties a `cells` block sets, when the registry dump lists its block and says which
  /// properties the dump's blocks have. The catalog explanation stands when any of this is missing.
  private static void invalidState(Explainer explainer, Draft draft, Located at) {
    Block block = at.block().orElseThrow();
    if (!block.kind().spelling().equals("cells")) return;
    Optional<String> id = EditorQueries.blockId(block);
    Optional<Member> properties =
        block.members().stream().filter(m -> m.name().spelling().equals("properties")).findFirst();
    Optional<EditorResult.Metadata> metadata = explainer.result().metadata();
    if (id.isEmpty() || properties.isEmpty() || metadata.isEmpty()) return;
    if (!metadata.get().blockIds().contains(id.get())) return;
    if (metadata.get().blockStates().properties().isEmpty()) return;

    Map<String, List<String>> states = metadata.get().blockStates().of(id.get()).orElse(Map.of());
    List<Pair> offending =
        pairs(properties.get()).stream().filter(pair -> !accepted(states, pair)).toList();
    if (offending.isEmpty()) return;

    Pair first = offending.getFirst();
    draft
        .category(Category.SOURCE)
        .fact("block", id.get())
        .fact("property", first.name().spelling());
    if (states.isEmpty()) {
      stateless(draft, at, Explainer.label(block), id.get(), first);
    } else if (!states.containsKey(first.name().spelling())) {
      unknownProperty(draft, at, Explainer.label(block), id.get(), states, first);
    } else {
      unacceptedValue(draft, at, Explainer.label(block), id.get(), states, first);
    }
    if (offending.size() > 1) {
      int more = offending.size() - 1;
      draft.summary(
          draft.summaryText()
              + (more == 1
                  ? " It sets 1 more property the block does not accept."
                  : " It sets " + more + " more properties the block does not accept."));
    }
  }

  /// Whether the block takes the pair: it has the property and lists the value for it.
  private static boolean accepted(Map<String, List<String>> states, Pair pair) {
    List<String> values = states.get(pair.name().spelling());
    return values != null && values.contains(pair.value().spelling());
  }

  /// The `name = value` pairs at the top level of a `properties` value, in source order. A pair
  /// whose value is not a word or a whole number is left out, since binding reports it.
  private static List<Pair> pairs(Member properties) {
    var pairs = new ArrayList<Pair>();
    List<Token> tokens = properties.value();
    int depth = 0;
    for (int i = 0; i < tokens.size(); i++) {
      String text = tokens.get(i).spelling();
      if (text.equals("{") || text.equals("[")) depth++;
      if (text.equals("}") || text.equals("]")) depth--;
      if (depth == 1
          && tokens.get(i).kind() == Tokens.Kind.NAME
          && i + 2 < tokens.size()
          && tokens.get(i + 1).spelling().equals("=")
          && (tokens.get(i + 2).kind() == Tokens.Kind.NAME
              || tokens.get(i + 2).kind() == Tokens.Kind.INTEGER)) {
        pairs.add(new Pair(tokens.get(i), tokens.get(i + 2)));
      }
    }
    return pairs;
  }

  private static String quoted(List<String> items) {
    return items.stream().map(item -> "`" + item + "`").collect(Collectors.joining(", "));
  }

  /// The block has no properties at all.
  private static void stateless(Draft draft, Located at, String label, String block, Pair pair) {
    String name = pair.name().spelling();
    draft
        .summary(
            label + " sets the property `" + name + "`, but `" + block + "` has no properties.")
        .related(
            Explainer.range(at.path(), pair.name().start(), pair.name().end()),
            "The property the block does not have.")
        .step("Remove the `properties` member, since the block takes no state.");
  }

  /// The block has properties, and the pair names one it does not.
  private static void unknownProperty(
      Draft draft,
      Located at,
      String label,
      String block,
      Map<String, List<String>> states,
      Pair pair) {
    String name = pair.name().spelling();
    List<String> names = List.copyOf(states.keySet());
    String has =
        names.size() == 1
            ? " It has the property " + quoted(names) + "."
            : " It has the properties " + quoted(names) + ".";
    draft
        .summary(
            label + " sets the property `" + name + "`, which `" + block + "` does not have." + has)
        .related(
            Explainer.range(at.path(), pair.name().start(), pair.name().end()),
            "The property the block does not have.");
    Optional<String> near = Near.single(name, names);
    if (near.isEmpty()) {
      draft.step(
          "Set only properties the block has, or leave a property out to keep the block's"
              + " default.");
      return;
    }
    draft
        .summary(draft.summaryText() + " Did you mean `" + near.get() + "`?")
        .fix(
            replacement(
                at,
                pair.name(),
                near.get(),
                "The element sets `" + near.get() + "`, which `" + block + "` has."));
  }

  /// The block has the property, and the pair gives it a value the dump does not list.
  private static void unacceptedValue(
      Draft draft,
      Located at,
      String label,
      String block,
      Map<String, List<String>> states,
      Pair pair) {
    String name = pair.name().spelling();
    String value = pair.value().spelling();
    List<String> values = states.getOrDefault(name, List.of());
    draft
        .fact("value", value)
        .summary(
            label
                + " sets `"
                + name
                + "` to `"
                + value
                + "`, which `"
                + block
                + "` does not accept for it. It accepts one of "
                + quoted(values)
                + ".")
        .related(
            Explainer.range(at.path(), pair.value().start(), pair.value().end()),
            "The value the block does not accept for `" + name + "`.");
    Optional<String> near = Near.single(value, values);
    if (near.isEmpty()) {
      draft.step(
          "Set `"
              + name
              + "` to one of the values the registry dump lists for it, or leave it out to keep"
              + " the block's default.");
      return;
    }
    draft
        .summary(draft.summaryText() + " Did you mean `" + near.get() + "`?")
        .fix(
            replacement(
                at,
                pair.value(),
                near.get(),
                "The element sets `"
                    + name
                    + "` to `"
                    + near.get()
                    + "`, which `"
                    + block
                    + "` accepts."));
  }

  /// The preferred fix that writes a word over one token.
  private static Explanation.Fix replacement(Located at, Token token, String word, String effect) {
    return new Explanation.Fix(
        "Use `" + word + "`",
        effect,
        List.of(new Explanation.Edit(Explainer.range(at.path(), token.start(), token.end()), word)),
        true);
  }

  /// `AE5001` for a block id the selected registry does not list.
  private static void unlistedBlock(Explainer explainer, Draft draft, Located at) {
    Block block = at.block().orElseThrow();
    Optional<Member> member =
        block.members().stream().filter(m -> m.name().spelling().equals("block")).findFirst();
    Optional<Token> value =
        member.flatMap(m -> m.value().stream().filter(EditorQueries::completeString).findFirst());
    if (value.isEmpty()) return;

    String written = EditorQueries.string(value.orElseThrow());
    draft
        .category(Category.SOURCE)
        .summary(
            Explainer.label(block)
                + " sets `"
                + written
                + "`, which the selected registry does not list, so the server would not know"
                + " the block.")
        .fact("block", written)
        .related(
            Explainer.range(at.path(), value.orElseThrow().start(), value.orElseThrow().end()),
            "The block id the registry does not list.");
    Optional<String> near = explainer.blockNames().single(written);
    if (near.isPresent()) {
      draft
          .summary(draft.summaryText() + " Did you mean `" + near.orElseThrow() + "`?")
          .fix(
              new Explanation.Fix(
                  "Use `" + near.orElseThrow() + "`",
                  "The element sets `" + near.orElseThrow() + "`, which the registry lists.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(
                              at.path(), value.orElseThrow().start(), value.orElseThrow().end()),
                          "\"" + near.orElseThrow() + "\"")),
                  true));
      return;
    }
    draft.step(
        "Use a block the server registers. If the block comes from a mod, select a registry dump"
            + " fetched from a server with that mod.");
  }
}
