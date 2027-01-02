package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.editor.Explanation.Category;
import org.assemblyengine.engine.language.Binder;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Language;
import org.assemblyengine.engine.language.LibraryPath;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.explain.Explainer.Located;
import org.assemblyengine.engine.language.explain.SyntaxTrials.Change;
import org.assemblyengine.engine.language.explain.SyntaxTrials.Grammar;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.assemblyengine.engine.schema.Forms;

/// Explains the findings of reading and binding design files: syntax, block types, members, element
/// names, `uses` and data files.
final class SourceExplanations {
  private SourceExplanations() {}

  /// `AE1001`: the file cannot be read as the language.
  static void syntax(Explainer explainer, Draft draft, Located at) {
    draft.reference("contracts/language.ebnf");
    Cause cause = draft.finding().cause();
    String expectation = draft.finding() instanceof Finding.Plain plain ? plain.expectation() : "";
    if (!draft.finding().marks().isEmpty()) {
      recovered(explainer, draft, at);
      return;
    }
    if (expectation.equals(Parser.CLOSING_QUOTE_EXPECTATION)) {
      // At EOF the string needs closing before any of the surrounding lists or records.
      draft.step("Add a double quote where the value should end on this line.");
      return;
    }
    if (cause == Cause.INVALID_ENCODING) {
      draft
          .summary(
              "`"
                  + at.path()
                  + "` is not valid UTF-8 at the place shown, so none of it can be read as a"
                  + " design.")
          .fact("file", at.path())
          .step(
              "Save the file as UTF-8. The check reads the file on disk, so an open editor buffer"
                  + " that looks right does not clear this finding until it is saved.");
      return;
    }
    if (at.document().isEmpty()) return;

    Document document = at.document().orElseThrow();
    if (cause == Cause.UNEXPECTED_END || cause == Cause.UNEXPECTED_CHARACTER) {
      grammar(explainer, draft, at, document, expectation);
    } else if (cause == Cause.INTEGER_OUT_OF_RANGE) {
      String spelling = at.token().map(Token::spelling).orElse("the integer");
      draft
          .summary(
              "`"
                  + spelling
                  + "` is too large: integers in a design must fit in 64 bits, from"
                  + " -9223372036854775808 to 9223372036854775807.")
          .fact("integer", spelling)
          .step(
              "Use a value in that range. Coordinates and counts in an assembly are far smaller.");
    }
  }

  /// Recovery places the failure at its cause. The marks supply the primary label and the related
  /// boundary, which the explainer attaches after the handler returns.
  private static void recovered(Explainer explainer, Draft draft, Located at) {
    var marks = draft.finding().marks();
    draft.summary(marks.getFirst().label());
    if (marks.size() == 1) {
      draft.step("Write the missing value or remove the unfinished member.");
      return;
    }
    var block = at.block();
    String name = block.map(Explainer::label).orElse("This block");
    String uncertain =
        name + " is still open. Check its closing brace and those of its nested records.";
    if (at.document().isEmpty()
        || block.isEmpty()
        || block.get().open() != at.offset()
        || !(draft.finding() instanceof Finding.Plain plain)
        || plain.syntaxBlock().isEmpty()) {
      draft.step(uncertain);
      return;
    }
    var document = at.document().orElseThrow();
    var trials = explainer.trials().file(document);
    var interval = failure(explainer, draft, at, trials);
    if (interval.isEmpty() || interval.get().start() != block.get().start()) {
      draft.step(uncertain);
      return;
    }
    var kind = explainer.kind(at.path(), block.get()).orElse(null);
    var place = trials.closingBrace(interval.get(), parsed -> Binder.acceptsTrial(parsed, kind));
    if (place.isEmpty()) {
      draft.step(uncertain);
      return;
    }
    int offset = place.getAsInt();
    var source = document.source();
    var point = source.lineColumn(offset);
    var line = source.line(point.line()).orElseThrow();
    String where =
        line.codePointCount(0, line.length()) == point.column() - 1
            ? "at the end of line " + point.line()
            : "after column " + (point.column() - 1) + " on line " + point.line();
    draft.step("Add a closing `}` " + where + ".");
    draft.related(Explainer.range(at.path(), offset, offset), "Closing brace goes here.");
  }

  /// Use the failing block's tokens for advice when recovery established its extent.
  private static void grammar(
      Explainer explainer, Draft draft, Located at, Document document, String expectation) {
    var trials = explainer.trials().file(document);
    var failure = failure(explainer, draft, at, trials);
    var tokens = failure.map(trials::tokens).orElse(document.tokens());
    var significant = tokens.stream().filter(token -> token.kind() != Tokens.Kind.COMMENT).toList();
    int index = EditorSyntax.firstIndex(significant, token -> token.end() > at.offset());
    var before = significant.subList(0, index);
    if (draft.finding().cause() == Cause.UNEXPECTED_END) {
      unexpectedEnd(explainer, draft, at, document, before);
      if (!expectation.isEmpty()) draft.summary(expectation);
      return;
    }
    if (!expectation.isEmpty()) {
      if (expectation.equals(Parser.CLOSING_BRACKET_EXPECTATION)) {
        unclosedList(explainer, at, significant, index)
            .ifPresent(list -> explainUnclosedList(explainer, draft, at, list));
        wrongCloser(explainer, draft, at, significant, index);
      }
      return;
    }
    unexpectedCharacter(explainer, draft, at, significant, index);
  }

  /// A recovered finding carries the interval determined with the supplying kit's child rules.
  private static Optional<SyntaxTrials.Interval> failure(
      Explainer explainer, Draft draft, Located at, SyntaxTrials.FileTrials trials) {
    if (draft.finding() instanceof Finding.Plain plain && plain.syntaxBlock().isPresent()) {
      var source = explainer.result().sources().get(at.path());
      if (source == null) return Optional.empty();
      return trials.failure(at.offset(), plain.syntaxBlock().orElseThrow(), source::bytes);
    }
    return trials.standalone(at.offset());
  }

  /// `AE1004`: a decimal or a fraction that does not fit, or a fraction with no value.
  static void number(Draft draft, Located at) {
    String spelling = at.token().map(Token::spelling).orElse("the number");
    draft.fact("number", spelling);
    if (draft.finding().cause() == Cause.ZERO_DENOMINATOR) {
      draft
          .summary("A fraction cannot have 0 as its denominator, so it has no value.")
          .step("Write a denominator from 1 up, or write the value as a decimal or an integer.");
      return;
    }

    draft
        .summary(
            "`"
                + spelling
                + "` does not fit: a number in a design must reduce to a numerator and a"
                + " denominator of 64 bits, and none of its parts may have more than 256 digits.")
        .step("Use a number in that range. Coordinates and ratios in an assembly are far smaller.");
  }

  /// The file ends inside a block, a list or a member.
  private static void unexpectedEnd(
      Explainer explainer, Draft draft, Located at, Document document, List<Token> before) {
    Optional<Token> last = before.isEmpty() ? Optional.empty() : Optional.of(before.getLast());
    if (last.isPresent() && last.orElseThrow().spelling().equals("=")) {
      String member = before.size() > 1 ? before.get(before.size() - 2).spelling() : "a member";
      draft
          .summary(
              "`"
                  + at.path()
                  + "` ends right after `"
                  + member
                  + " =`, where the member's value should be.")
          .fact("member", member)
          .step("Write the value of `" + member + "`, or remove the unfinished member.");
      return;
    }

    Deque<Token> open = unclosed(before);
    if (open.isEmpty()) {
      draft
          .summary(
              "`"
                  + at.path()
                  + "` ends in the middle of a block header. A block is written `kind name {"
                  + " ... }`.")
          .step("Finish the header with its name and `{`, and close the block with `}`.");
      return;
    }

    Token outer = open.getLast();
    Optional<Block> block =
        document.blocks().stream().filter(b -> b.open() == outer.start()).findFirst();
    String what = block.map(Explainer::label).orElse("a block");
    int line = explainer.line(at.path(), outer.start());
    draft
        .summary(
            "`"
                + at.path()
                + "` ends before "
                + what
                + " is closed: the `{` on line "
                + line
                + " has no matching `}`.")
        .fact("open_line", String.valueOf(line))
        .fact("unclosed", String.valueOf(open.size()))
        .related(
            Explainer.range(at.path(), outer.start(), outer.end()), "This `{` is never closed.")
        .step(
            "Add the missing `"
                + closer(open.getFirst())
                + "`"
                + (open.size() > 1 ? " and the " + (open.size() - 1) + " after it" : "")
                + " where "
                + what
                + " should end. Only you know where that is, so no edit is offered.");
  }

  /// A character the grammar does not allow where it stands.
  private static void unexpectedCharacter(
      Explainer explainer, Draft draft, Located at, List<Token> tokens, int index) {
    var before = tokens.subList(0, index);
    String written = explainer.slice(at.path(), at.offset(), at.offset() + 1);
    int codePoint = written.isEmpty() ? 0 : written.codePointAt(0);
    String shown = visible(codePoint) ? "`" + written + "`" : codePointName(codePoint);
    Optional<Token> previous = before.isEmpty() ? Optional.empty() : Optional.of(before.getLast());
    Context context = context(before);
    draft.fact("character", shown).fact("expected", context.expected());

    if (context == Context.MEMBER) {
      if (written.equals(":") && previous.isPresent()) {
        memberColon(explainer, draft, at, previous.orElseThrow().spelling());
        return;
      }
      if (written.equals(";") || written.equals(",")) {
        memberSeparator(explainer, draft, at, tokens, index, shown);
        return;
      }
    }
    if (written.equals("'")) {
      draft
          .summary(
              "Strings are written in double quotes, such as `\"minecraft:stone\"`; `'` is not a"
                  + " quote here.")
          .step("Replace both single quotes of the string with double quotes.");
      return;
    }

    Optional<UnclosedList> list = unclosedList(explainer, at, tokens, index);
    if (list.isPresent()) {
      UnclosedList left = list.orElseThrow();
      int line = explainer.line(at.path(), left.brackets().getFirst().start());
      draft.summary("The list that starts on line " + line + " has no closing `]`.");
      explainUnclosedList(explainer, draft, at, left);
      return;
    }

    if (context == Context.ITEM && missingComma(explainer, draft, at, tokens, index)) return;
    if (wrongCloser(explainer, draft, at, tokens, index)) return;

    String after =
        previous
            .map(token -> " after `" + token.spelling() + "`")
            .orElse(" at the start of the file");
    draft
        .summary(
            shown
                + " cannot appear here"
                + after
                + ": the language expects "
                + context.expected()
                + ".")
        .step(
            visible(codePoint)
                ? "Remove or replace " + shown + "."
                : "Delete the invisible character "
                    + shown
                    + "; it often arrives by copying text.");
  }

  /// Advice also applies to an incomplete list whose block end cannot be proven for editing.
  private static Optional<UnclosedList> unclosedList(
      Explainer explainer, Located at, List<Token> tokens, int index) {
    return UnclosedList.at(tokens, index)
        .filter(list -> startsOnLineOfFailure(explainer, at, list))
        .filter(list -> plausibleEnd(at, tokens, list));
  }

  /// A name on an earlier line can be the last item of the list, in front of a block that lacks its
  /// own name. A `]` before it would take the item out of the list.
  private static boolean startsOnLineOfFailure(Explainer explainer, Located at, UnclosedList list) {
    return explainer.line(at.path(), list.next().start()) == explainer.line(at.path(), at.offset());
  }

  /// A list must already have an item. An unfinished number or a comment inside a scalar sublist
  /// can fail before the member that appears to follow it.
  private static boolean plausibleEnd(Located at, List<Token> tokens, UnclosedList list) {
    int index = tokens.indexOf(list.next()) - (list.comma().isPresent() ? 2 : 1);
    if (index < 0 || !endsItem(tokens.get(index))) return false;
    if (list.brackets().size() == 1) return true;
    int start = list.brackets().getLast().start();
    var all = at.document().orElseThrow().tokens();
    int first = EditorSyntax.firstIndex(all, token -> token.start() >= start);
    int end = EditorSyntax.firstIndex(all, token -> token.start() >= list.next().start());
    return all.subList(first, end).stream().noneMatch(token -> token.kind() == Tokens.Kind.COMMENT);
  }

  /// Marks where the list starts. No edit is offered, since an item can be missing as well.
  private static void explainUnclosedList(
      Explainer explainer, Draft draft, Located at, UnclosedList list) {
    int line = explainer.line(at.path(), list.brackets().getFirst().start());
    draft.fact("open_line", String.valueOf(line));
    for (Token bracket : list.brackets()) {
      draft.related(
          Explainer.range(at.path(), bracket.start(), bracket.end()), "This `[` is never closed.");
    }
    draft.step(list.repair());
  }

  /// The strict trial must confirm that the equals sign belongs to a member.
  private static void memberColon(Explainer explainer, Draft draft, Located at, String member) {
    draft.summary(
        "Members are written with `=`, so `" + member + ":` should be `" + member + " =`.");
    var colon =
        new Change(
            at.offset(),
            at.offset() + 1,
            "=",
            "Write `" + member + " =` instead of `" + member + ":`",
            "Only the separator changes; the member and its value stay as written.",
            true);
    if (!offer(explainer, draft, at, colon)) draft.step("Replace `:` with `=`.");
  }

  /// Inside a list, a comma can separate records once the first record is closed.
  private static void memberSeparator(
      Explainer explainer, Draft draft, Located at, List<Token> tokens, int index, String shown) {
    Deque<Token> open = unclosed(tokens.subList(0, index));
    open.pop();
    var next = tokens.subList(index + 1, Math.min(index + 3, tokens.size()));
    if (shown.equals("`,`") && !open.isEmpty() && open.getFirst().spelling().equals("[")) {
      if (!next.isEmpty() && next.getFirst().spelling().equals("{")) {
        draft
            .summary("The comma is inside an open record.")
            .step("Check whether the record needs a closing `}` before the comma.");
        var close =
            new Change(
                at.offset(),
                at.offset(),
                " }",
                "Close the record before `,`",
                "The next record becomes a separate list item.",
                false);
        offer(explainer, draft, at, close);
        return;
      }
      if (!continuesRecord(next)) {
        draft
            .summary("The comma may be extra, or the row may need a closing `}` before it.")
            .step("Check whether another row follows this one.");
        return;
      }
    }
    draft.summary(
        shown + " does not separate members. Members of a block are separated by line breaks.");
    var remove =
        new Change(
            at.offset(),
            at.offset() + 1,
            "",
            "Remove " + shown,
            "Nothing else changes; the members stay as written.",
            true);
    if (!continuesRecord(next) || !offer(explainer, draft, at, remove)) {
      draft.step("Remove " + shown + ".");
    }
  }

  /// Adjacent list items need a separator. Require a gap and a complete token on each side, so an
  /// incomplete number or a word followed by an assignment cannot become a new item.
  private static boolean missingComma(
      Explainer explainer, Draft draft, Located at, List<Token> tokens, int index) {
    if (index == 0 || index >= tokens.size()) return false;
    var previous = tokens.get(index - 1);
    var next = tokens.get(index);
    if (previous.end() >= next.start() || next.start() != at.offset() || !endsItem(previous)) {
      return false;
    }
    if (!scalar(next) && !next.spelling().equals("[") && !next.spelling().equals("{")) return false;
    if (index + 1 < tokens.size() && tokens.get(index + 1).spelling().equals("=")) return false;
    var comma =
        new Change(
            previous.end(),
            previous.end(),
            ",",
            "Separate the list items with `,`",
            "The two written values become separate items.",
            false);
    if (!offer(explainer, draft, at, comma)) return false;
    draft.summary("List items need a comma between them.");
    return true;
  }

  private static boolean endsItem(Token token) {
    return scalar(token) || token.spelling().equals("]") || token.spelling().equals("}");
  }

  /// A mismatched closer can also be an extra token. Compare that reading with replacing it,
  /// keeping both alternatives subject to the same block and number checks.
  private static boolean wrongCloser(
      Explainer explainer, Draft draft, Located at, List<Token> tokens, int index) {
    if (index == 0 || index >= tokens.size() || !endsItem(tokens.get(index - 1))) return false;
    var token = tokens.get(index);
    if (token.start() != at.offset()) return false;
    var open = unclosed(tokens.subList(0, index));
    if (open.size() < 2) return false;
    String written = token.spelling();
    String expected = closer(open.getFirst());
    if ((!written.equals("}") && !written.equals("]")) || written.equals(expected)) return false;
    var replace =
        new Change(
            token.start(),
            token.end(),
            expected,
            "Replace `" + written + "` with `" + expected + "`",
            "The inner " + (expected.equals("]") ? "list" : "record") + " ends here.",
            false);
    var remove =
        new Change(
            token.start(),
            token.end(),
            "",
            "Remove the extra `" + written + "`",
            "The next closing delimiter ends the inner value.",
            false);
    var choices = new ArrayList<>(List.of(replace, remove));
    if (expected.equals("]") && compactList(at, tokens, index, open.getFirst())) {
      int end = tokens.get(index - 1).end();
      choices.add(
          new Change(
              end,
              end,
              "]",
              "Close the list before `}`",
              "The written brace closes the block.",
              false));
    }
    return offer(explainer, draft, at, choices);
  }

  /// A compact list of several items has a visible separator pattern. A lone item could instead be
  /// a scalar with a stray opening bracket, so leave that choice to the author.
  private static boolean compactList(Located at, List<Token> tokens, int index, Token opening) {
    var source = at.document().orElseThrow().source();
    if (source.lineColumn(opening.start()).line() != source.lineColumn(at.offset()).line()) {
      return false;
    }
    int start = tokens.indexOf(opening);
    if (index - start < 4) return false;
    for (int item = start + 1; item < index; item++) {
      var token = tokens.get(item);
      if ((item - start) % 2 == 1 ? !scalar(token) : !token.spelling().equals(",")) return false;
    }
    return true;
  }

  /// A lone minus sign cannot establish the layout of a scalar list.
  private static boolean scalar(Token token) {
    return switch (token.kind()) {
      case INTEGER, NUMBER -> !token.spelling().equals("-");
      case STRING, NAME, PLACEHOLDER -> true;
      case PUNCTUATION, COMMENT, OTHER -> false;
    };
  }

  private static boolean offer(Explainer explainer, Draft draft, Located at, Change change) {
    return offer(explainer, draft, at, List.of(change));
  }

  /// Offer only a unique tested edit in an editable design file.
  private static boolean offer(Explainer explainer, Draft draft, Located at, List<Change> choices) {
    String path = at.path();
    if (!Language.editorDesign("", List.of(), path)
        || path.endsWith("/assembly.ae")
        || EditorQueries.isLibraryFile(path)) return false;
    var trials = explainer.trials().file(at.document().orElseThrow());
    var grammar =
        explainer.result().sources().containsKey(Language.SITE_FILE)
            ? Grammar.LEGACY
            : Grammar.DESIGN;
    var fix =
        failure(explainer, draft, at, trials)
            .flatMap(slip -> trials.tryEdits(slip, choices, grammar));
    fix.ifPresent(draft::fix);
    return fix.isPresent();
  }

  /// A closing brace ends the record, and a name followed by `=` starts another member of it.
  private static boolean continuesRecord(List<Token> next) {
    return !next.isEmpty()
        && (next.getFirst().spelling().equals("}")
            || (next.size() == 2
                && next.getFirst().kind() == Tokens.Kind.NAME
                && next.getLast().spelling().equals("=")));
  }

  /// What the grammar expects after the tokens read so far.
  private enum Context {
    TOP("a block header such as `cells floor {`"),
    MEMBER("a member such as `block = \"minecraft:stone\"`, or `}` to close the block"),
    VALUE("a value: an integer, a string in double quotes, a list `[...]` or a record `{...}`"),
    ITEM("a list item, `,` or `]`");

    private final String expected;

    Context(String expected) {
      this.expected = expected;
    }

    String expected() {
      return expected;
    }
  }

  /// Judges the context from the open brackets and the last token before the position.
  private static Context context(List<Token> before) {
    if (!before.isEmpty() && before.getLast().spelling().equals("=")) return Context.VALUE;
    Deque<Token> open = unclosed(before);
    if (open.isEmpty()) return Context.TOP;
    return open.getFirst().spelling().equals("[") ? Context.ITEM : Context.MEMBER;
  }

  /// The brackets still open after the tokens, innermost first.
  private static Deque<Token> unclosed(List<Token> tokens) {
    Deque<Token> open = new ArrayDeque<>();
    for (Token token : tokens) {
      switch (token.spelling()) {
        case "{", "[" -> open.push(token);
        case "}", "]" -> {
          if (!open.isEmpty()) open.pop();
        }
        default -> {}
      }
    }
    return open;
  }

  private static String closer(Token open) {
    return open.spelling().equals("[") ? "]" : "}";
  }

  private static boolean visible(int codePoint) {
    return codePoint > 0x20 && codePoint < 0x7f;
  }

  /// A code point as `U+00A0`, so an invisible character can be found and named.
  private static String codePointName(int codePoint) {
    String hex = Integer.toHexString(codePoint).toUpperCase(Locale.ROOT);
    return "the character U+" + "0".repeat(Math.max(0, 4 - hex.length())) + hex;
  }

  /// `AE2001`: `site.ae` is missing, empty of a site block, or holds several.
  static void siteFile(Explainer explainer, Draft draft, Located at) {
    String example =
        "site hall {\n  language = 1\n  dimension = \"minecraft:overworld\"\n  bounds = {\n"
            + "    min = [0, 0, 0]\n    max = [15, 15, 15]\n  }\n}";
    Cause cause = draft.finding().cause();
    if (cause == Cause.MISSING) {
      draft
          .summary(
              "The original files have no `site.ae`. Conversion needs the site block that gives"
                  + " its language version, dimension and bounds.")
          .step("Restore the original `site.ae` with one site block.", example);
    } else if (cause == Cause.NO_SITE_BLOCK) {
      draft
          .summary(
              "`site.ae` holds no site block, so the original dimension and bounds are missing.")
          .step("Add one site block to `site.ae`.", example);
    } else if (cause == Cause.SEVERAL_SITE_BLOCKS) {
      draft
          .summary(
              "`site.ae` holds more than one site block. The engine"
                  + " cannot tell which bounds apply.")
          .step("Keep the site block you mean and delete the others.");
    }
  }

  /// `AE2007`: a header-specific rule that binding a design block cannot check.
  static void header(Draft draft, Located at) {
    String kind = at.path().equals("world.ae") ? "world" : "assembly";
    String file = "`" + at.path() + "`";
    Cause cause = draft.finding().cause();
    if (cause == Cause.MISSING_BLOCK) {
      draft
          .summary(file + " has no `" + kind + "` block.")
          .step("Add one `" + kind + "` block to " + file + ".");
    } else if (cause == Cause.REPEATED_BLOCK) {
      draft
          .summary(file + " has more than one `" + kind + "` block.")
          .step("Keep the `" + kind + "` block you mean and delete the others.");
    } else if (cause == Cause.UNSUPPORTED_FORMAT) {
      draft
          .summary("This engine reads world format 2.")
          .step("For a format 2 world, write `format = 2` in `world.ae`.");
    } else if (cause == Cause.MALFORMED_COMPONENT_ID) {
      draft
          .summary("This string in `uses` is not a component ID.")
          .step(
              "Use a component ID such as `\"example.shapes\"` with lowercase names separated by"
                  + " dots.");
    } else if (cause == Cause.DIRECTORY_MISMATCH) {
      draft
          .summary("The assembly name must match its directory. The name `shared` is reserved.")
          .step("Check the name after `assembly` in " + file + " against its directory.");
    }
  }

  /// `AE2002`: a block type the file does not accept.
  static void blockType(Explainer explainer, Draft draft, Located at) {
    String type = ((Finding.Named) draft.finding()).name();
    draft.fact("block_type", type).fact("file", at.path());
    // A library's design files use what its `library.json` lists, not what the site does.
    boolean library = explainer.queries().library(at.path()).isPresent();
    if (draft.finding().cause() == Cause.AMBIGUOUS) {
      List<String> owners = registeredBy(explainer, type, explainer.queries().used(at.path()));
      draft
          .summary(
              "`"
                  + type
                  + "` is registered by "
                  + String.join(" and ", quoted(owners))
                  + (library ? ", which the library uses" : ", which the world uses")
                  + " together, so no single kind can be chosen for it.")
          .fact("components", String.join(", ", owners))
          .step(
              "Keep only one of "
                  + String.join(", ", quoted(owners))
                  + " in `uses` in `world.ae`,"
                  + " or move the blocks that need the other into a library that uses it.");
      return;
    }

    if (explainer.queries().header(at.path()) && !at.path().equals(Language.SITE_FILE)) {
      wrongHeaderBlock(draft, at.path(), type);
      return;
    }
    if (at.path().equals(Language.SITE_FILE)) {
      draft
          .summary("`site.ae` holds only the site block, so a `" + type + "` block cannot be here.")
          .step(
              "Move this block to a design file, such as `"
                  + at.block().map(b -> b.name().spelling()).orElse(type)
                  + ".ae`.");
      return;
    }
    if (type.equals("site") && explainer.queries().worldHeader().equals(Language.SITE_FILE)) {
      draft
          .summary("The site block belongs in `site.ae`, not in a design file.")
          .step("Move it to `site.ae`, or remove it if `site.ae` already has one.");
      return;
    }

    List<String> unused = registeredBy(explainer, type, List.of());
    unused.removeAll(explainer.queries().used(at.path()));
    if (!unused.isEmpty()) {
      if (library) unusedByLibrary(draft, type, unused.getFirst());
      else unusedComponent(explainer, draft, type, unused);
      return;
    }

    Set<String> visible = visibleKinds(explainer, at.path());
    Optional<String> near = Near.single(type, visible);
    draft.summary(
        "`"
            + type
            + "` is not a block type here: it is neither a kernel block type nor a kind of a"
            + " component this file uses.");
    draft.fact("visible_block_types", String.join(", ", visible));
    if (near.isPresent() && at.block().isPresent()) {
      Token kind = at.block().orElseThrow().kind();
      String fixed = near.orElseThrow();
      draft
          .summary("`" + type + "` is not a block type here. Did you mean `" + fixed + "`?")
          .step("Change `" + type + "` to `" + fixed + "`.")
          .fix(
              new Explanation.Fix(
                  "Change `" + type + "` to `" + fixed + "`",
                  "The block becomes a `" + fixed + "` block, with the members that type declares.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(at.path(), kind.start(), kind.end()), fixed)),
                  true));
    }
    draft.step(
        "Use one of the block types this file accepts: "
            + String.join(", ", quoted(List.copyOf(visible)))
            + ". A kind of another component becomes available once its id is in `uses` in"
            + " `world.ae` and the component is locked in `world.lock`.");
  }

  /// The block's kind belongs to a component the library does not list, which no file of the site
  /// can change.
  private static void unusedByLibrary(Draft draft, String type, String component) {
    draft
        .summary(
            "`"
                + type
                + "` is a kind of `"
                + component
                + "`, which is not in the `uses` of this file's library, so this file cannot use"
                + " it.")
        .fact("component", component);
  }

  /// The block's kind belongs to a locked component that the file does not use.
  private static void unusedComponent(
      Explainer explainer, Draft draft, String type, List<String> unused) {
    String component = unused.getFirst();
    draft
        .summary(
            "`"
                + type
                + "` is a kind of `"
                + component
                + "`, which is locked but not in the world's `uses`, so this file cannot use it.")
        .fact("component", component);
    Optional<Block> site = siteBlock(explainer);
    Optional<Member> uses =
        site.flatMap(block ->
            block.members().stream()
                .filter(m -> m.name().spelling().equals(Language.USES))
                .findFirst());
    String header = explainer.queries().worldHeader();
    String step = "Add `\"" + component + "\"` to `uses` in `" + header + "`.";
    if (unused.size() > 1) {
      draft.step(
          step.replace("`\"" + component + "\"`", "one of " + String.join(", ", quoted(unused)))
              + " Several locked components register `"
              + type
              + "`, so choose the one you mean.");
      return;
    }
    draft.step(step);
    if (uses.isPresent() && !uses.orElseThrow().value().isEmpty()) {
      Token close = uses.orElseThrow().value().getLast();
      boolean empty = uses.orElseThrow().value().size() == 2;
      draft.fix(
          new Explanation.Fix(
              "Add `" + component + "` to the world's uses",
              "Every design file of the assembly can then use the kinds `"
                  + component
                  + "` registers.",
              List.of(
                  new Explanation.Edit(
                      Explainer.range(header, close.start(), close.start()),
                      (empty ? "" : ", ") + "\"" + component + "\"")),
              true));
    }
  }

  /// The recovered header that declares the components in use.
  private static Optional<Block> siteBlock(Explainer explainer) {
    String path = explainer.queries().worldHeader();
    Document site = explainer.queries().documents().get(path);
    if (site == null) return Optional.empty();
    String kind = path.equals(Language.SITE_FILE) ? "site" : "world";
    return site.blocks().stream().filter(b -> b.kind().spelling().equals(kind)).findFirst();
  }

  /// The components that register a kind, optionally among a set of components.
  private static List<String> registeredBy(Explainer explainer, String kind, List<String> among) {
    var owners = new ArrayList<String>();
    explainer.result().metadata().stream()
        .flatMap(metadata -> metadata.kinds().stream())
        .filter(k -> k.name().equals(kind))
        .map(EditorResult.Kind::component)
        .filter(component -> among.isEmpty() || among.contains(component))
        .distinct()
        .forEach(owners::add);
    return owners;
  }

  /// The block types a file accepts: the kernel's, then those of the components it uses, each group
  /// in code point order.
  private static Set<String> visibleKinds(Explainer explainer, String path) {
    var kernel = new TreeSet<String>(CodePointOrder.INSTANCE);
    kernel.addAll(Binder.editorKinds(path));
    var components = new TreeSet<String>(CodePointOrder.INSTANCE);
    if (!path.equals(Language.SITE_FILE)) {
      List<String> used = explainer.queries().used(path);
      explainer.result().metadata().stream()
          .flatMap(metadata -> metadata.kinds().stream())
          .filter(kind -> used.contains(kind.component()))
          .forEach(kind -> components.add(kind.name()));
    }
    var visible = new LinkedHashSet<String>(kernel);
    visible.addAll(components);
    return visible;
  }

  /// `AE2003`: a member that is unknown, missing or repeated.
  static void member(Explainer explainer, Draft draft, Located at) {
    String name = ((Finding.Named) draft.finding()).name();
    draft.fact("member", name);
    if (at.block().isEmpty()) return;

    Block block = at.block().orElseThrow();
    Cause kind = draft.finding().cause();
    if (nestedBox(explainer, draft, at, block, name, kind)) return;
    if (nestedSpelling(explainer, draft, at, block, name, kind)) return;
    Optional<Explainer.RecordContext> record =
        kind == Cause.MISSING ? explainer.recordAtBrace(at) : explainer.recordAtField(at);
    if (record.isPresent()) {
      recordField(explainer, draft, at, record.orElseThrow(), name, kind);
      return;
    }

    if (ValueExplanations.inProperties(at) && kind == Cause.DUPLICATE) {
      duplicateNestedMember(
          explainer,
          draft,
          at,
          block,
          "The `properties` of " + Explainer.label(block) + " give",
          name);
      return;
    }

    Map<String, String> fields = explainer.queries().members(at.path(), block);
    Optional<String> box = boxName(explainer, at, kind, fields);
    boolean inBox = box.isPresent();
    Map<String, String> declared = inBox ? Binder.editorBoxMembers() : fields;
    String owner =
        inBox
            ? "The box `" + box.orElseThrow() + "` of " + Explainer.label(block)
            : Explainer.label(block);
    draft
        .fact("block", Explainer.label(block).replace("`", ""))
        .fact("declared_members", describe(declared));

    Map<String, EditorResult.LocalNames> names =
        explainer.kind(at.path(), block).map(EditorResult.Kind::names).orElse(Map.of());
    if (kind == Cause.UNKNOWN) {
      if (inBox) {
        unknownBox(explainer, draft, at, owner, name);
        return;
      }
      var available = explainer.remaining(at.path(), block, declared);
      unknownMember(
          draft,
          at,
          owner,
          name,
          declared,
          available,
          names,
          explainer.queries().choices(at.path(), block));
    } else if (inBox) {
      boxCorner(explainer, draft, at, block, owner, name, kind);
    } else if (kind == Cause.MISSING) {
      missingMember(explainer, draft, at, block, owner, name, declared);
    } else if (kind == Cause.DUPLICATE) {
      duplicateMember(explainer, draft, at, block, owner, name);
    }
  }

  /// Missing and repeated corners belong to the box, not to the members of the element.
  private static void boxCorner(
      Explainer explainer,
      Draft draft,
      Located at,
      Block block,
      String owner,
      String name,
      Cause kind) {
    if (kind == Cause.MISSING) {
      draft
          .summary(owner + " is missing `" + name + "`, a position written `[x, y, z]`.")
          .fact("expected_type", "POINT")
          .step(
              "Add `"
                  + name
                  + " = [x, y, z]` inside the box, using the coordinates of that corner.");
    } else if (kind == Cause.DUPLICATE) {
      duplicateNestedMember(explainer, draft, at, block, owner + " gives", name);
    }
  }

  /// A missing corner is placed at the box member's name. A written corner has its own position.
  private static Optional<String> boxName(
      Explainer explainer, Located at, Cause cause, Map<String, String> fields) {
    if (at.member().isEmpty()) return Optional.empty();
    Member member = at.member().orElseThrow();
    String name = member.name().spelling();
    if ("RECORDS".equals(fields.get(name))) {
      return explainer.recordBox(at, cause);
    }
    if (cause == Cause.MISSING)
      return "BOX".equals(fields.get(name)) ? Optional.of(name) : Optional.empty();
    return at.offset() >= member.name().end()
            && member.value().stream().anyMatch(t -> t.spelling().equals("{"))
        ? Optional.of(name)
        : Optional.empty();
  }

  /// A missing corner is reported at the box field's name, an unknown one inside its braces.
  private static boolean nestedBox(
      Explainer explainer, Draft draft, Located at, Block block, String name, Cause cause) {
    if (at.row().isEmpty() || at.member().isEmpty()) return false;
    var member = at.member().orElseThrow();
    if (member.value().isEmpty() || !member.value().getFirst().spelling().equals("{")) return false;
    if (cause != Cause.MISSING && at.offset() <= member.name().end()) return false;
    var row = at.row().orElseThrow();
    String field = member.name().spelling();
    var fields = row.fields(explainer.kind(at.path(), block).orElseThrow());
    if (fields.stream().noneMatch(f -> f.name().equals(field) && f.type().equals("BOX"))) {
      return false;
    }
    var corners = Binder.editorBoxMembers();
    String owner = "The box `" + field + "` of " + Explainer.label(row.block());
    draft.fact("declared_members", describe(corners));
    if (cause == Cause.MISSING) {
      String type = corners.getOrDefault(name, "");
      draft
          .summary(owner + " is missing `" + name + "`, " + Explainer.typeText(type, null) + ".")
          .fact("expected_type", type)
          .step(
              "Add `"
                  + name
                  + " = "
                  + Explainer.exampleValue(type)
                  + "` inside the box, with the position you mean.");
    } else if (cause == Cause.UNKNOWN) {
      unknownBox(explainer, draft, at, owner, name);
    } else if (cause == Cause.DUPLICATE) {
      draft
          .summary(owner + " gives `" + name + "` more than once.")
          .step("Keep the `" + name + "` you mean and delete the others.");
    }
    return true;
  }

  /// A mixed spelling is reported at the later list name or block word.
  private static boolean nestedSpelling(
      Explainer explainer, Draft draft, Located at, Block block, String name, Cause cause) {
    if (block.children().isEmpty()) return false;
    if (cause == Cause.UNKNOWN && at.member().isEmpty() && at.offset() != block.kind().start()) {
      draft
          .summary(
              "The block word `" + name + "` cannot stand here in " + Explainer.label(block) + ".")
          .step("Remove the block or move it to a position its declaration permits.");
      return true;
    }
    if (cause != Cause.DUPLICATE) return false;
    if (at.row().isPresent() && at.row().orElseThrow().block().kind().start() != at.offset()) {
      return false;
    }
    String list = at.row().map(row -> row.word().member().text()).orElse(name);
    if (!explainer.nested(at.path(), block).supplies(list)) return false;
    if (block.members().stream().noneMatch(member -> member.name().spelling().equals(list))) {
      return false;
    }
    draft
        .summary(Explainer.label(block) + " writes `" + list + "` both as a list and as blocks.")
        .step("Keep the list or the blocks for `" + list + "`, and remove the other spelling.");
    return true;
  }

  /// A field of a record in a list that is unknown, missing or repeated. The record is the one the
  /// finding is placed in, and its fields are the ones its member declares.
  private static void recordField(
      Explainer explainer,
      Draft draft,
      Located at,
      Explainer.RecordContext record,
      String name,
      Cause cause) {
    Block block = at.block().orElseThrow();
    var declared = new LinkedHashMap<String, String>();
    record.fields().forEach(field -> declared.put(field.name(), field.type()));
    String owner = record.subject(block);
    if (cause == Cause.DUPLICATE && record.row().filter(row -> row.inferred(name)).isPresent()) {
      draft
          .summary(owner + " already supplies `" + name + "` from its header.")
          .step("Remove the explicit `" + name + "` assignment in that block.");
      return;
    }
    draft
        .fact("block", Explainer.label(block).replace("`", ""))
        .fact("declared_fields", describe(declared));

    if (cause == Cause.UNKNOWN) {
      unknownField(explainer, draft, at, record, owner, name, declared);
    } else if (cause == Cause.MISSING) {
      String type = declared.getOrDefault(name, "");
      draft
          .summary(
              owner
                  + " is missing `"
                  + name
                  + "`, "
                  + Explainer.typeText(
                      type, record.field(name).flatMap(EditorResult.Field::names).orElse(null))
                  + ".")
          .fact("expected_type", type)
          .step(
              "Add `"
                  + name
                  + " = "
                  + Explainer.exampleValue(type).replace("\n", " ").replaceAll(" +", " ")
                  + (record.row().isPresent() ? "` to that block" : "` to the record")
                  + ", with the value you mean.");
    } else if (cause == Cause.DUPLICATE) {
      draft
          .summary(
              owner
                  + " gives `"
                  + name
                  + "` more than once, so it does not say which value applies.")
          .step("Keep the `" + name + "` you mean in the record and delete the others.");
    }
  }

  /// The type in a header is fixed even if a component declares a kind with that spelling.
  private static void wrongHeaderBlock(Draft draft, String path, String type) {
    String kind = path.equals("world.ae") ? "world" : "assembly";
    draft
        .summary(
            "`"
                + path
                + "` holds only a `"
                + kind
                + "` block, so a `"
                + type
                + "` block cannot be here.")
        .step("Keep just one `" + kind + "` block in this file.");
  }

  /// A box's remaining corners depend only on the assignments inside its own braces.
  private static void unknownBox(
      Explainer explainer, Draft draft, Located at, String owner, String name) {
    var declared = Binder.editorBoxMembers();
    var available = new LinkedHashMap<>(declared);
    var supplied = EditorQueries.assigned(explainer.nestedMembers(at), List.of());
    if (supplied.contains("min") || supplied.contains("max")) {
      available.keySet().removeAll(List.of("at", "size"));
    } else if (supplied.contains("at") || supplied.contains("size")) {
      available.keySet().removeAll(List.of("min", "max"));
    }
    supplied.forEach(available::remove);
    unknownMember(draft, at, owner, name, declared, available, Map.of(), Map.of());
  }

  /// Exclude both written assignments and fields already supplied by a nested spelling.
  private static void unknownField(
      Explainer explainer,
      Draft draft,
      Located at,
      Explainer.RecordContext record,
      String owner,
      String name,
      Map<String, String> declared) {
    var available = new LinkedHashMap<>(declared);
    var members =
        record.row().map(row -> row.block().members()).orElseGet(() -> explainer.nestedMembers(at));
    EditorQueries.assigned(members, List.of()).forEach(available::remove);
    var nearest = Near.single(name, available.keySet());
    if (nearest.isPresent()) {
      String field = nearest.orElseThrow();
      draft.summary(owner + " has no field `" + name + "`. Did you mean `" + field + "`?");
      var words = record.field(field).map(EditorResult.Field::choices).orElse(List.of());
      var value =
          members.stream()
              .filter(member -> member.name().spelling().equals(name))
              .findFirst()
              .map(Member::value)
              .orElse(List.of());
      writeField(draft, field, words, value);
    } else {
      unknownSpelling(draft, owner, name, "field", declared, available);
    }
  }

  /// Give a spelling correction alone only when the value already fits the choice declaration.
  private static boolean writeField(
      Draft draft, String fixed, List<String> words, List<Token> value) {
    String written = value.isEmpty() ? "" : value.getFirst().spelling();
    if (!words.isEmpty() && !words.contains(written)) {
      draft.step("Write `" + fixed + "` and choose " + FieldAdvice.values(written, words) + ".");
      return false;
    }
    draft.step("Write `" + fixed + "`.");
    return true;
  }

  /// Keep declared fields in the facts, but suggest only the ones still available to write.
  private static void unknownSpelling(
      Draft draft,
      String owner,
      String name,
      String word,
      Map<String, String> declared,
      Map<String, String> available) {
    String missing = owner + " has no " + word + " `" + name + "`";
    if (available.isEmpty()) {
      String reason =
          declared.isEmpty() ? "it takes no " + word + "s" : "all its " + word + "s are supplied";
      draft.summary(missing + "; " + reason + ".").step("Remove `" + name + "`.");
      return;
    }
    draft
        .summary(missing + "; the available " + word + "s are " + describe(available) + ".")
        .step("Remove `" + name + "`, or rename it to one of the available " + word + "s.");
  }

  /// A member the block's type does not declare.
  private static void unknownMember(
      Draft draft,
      Located at,
      String owner,
      String name,
      Map<String, String> declared,
      Map<String, String> available,
      Map<String, EditorResult.LocalNames> names,
      Map<String, List<String>> choices) {
    Optional<String> near = Near.single(name, available.keySet());
    draft.detail(
        "An unknown member is refused rather than ignored, so a misspelled name cannot silently"
            + " leave out part of a design.");
    if (near.isPresent() && at.token().isPresent()) {
      Token token = at.token().orElseThrow();
      String fixed = near.orElseThrow();
      var words = choices.getOrDefault(fixed, List.of());
      var value = at.member().map(Member::value).orElse(List.of());
      draft.summary(owner + " has no member `" + name + "`. Did you mean `" + fixed + "`?");
      if (words.isEmpty()) {
        draft.step("Rename `" + name + "` to `" + fixed + "`.");
      } else if (!writeField(draft, fixed, words, value)) {
        return;
      }
      draft
          .summary(
              owner
                  + " has no member `"
                  + name
                  + "`. Did you mean `"
                  + fixed
                  + "`, "
                  + Explainer.typeText(declared.getOrDefault(fixed, ""), names.get(fixed))
                  + "?")
          .fix(
              new Explanation.Fix(
                  "Rename `" + name + "` to `" + fixed + "`",
                  "The value written for `" + name + "` becomes the value of `" + fixed + "`.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(at.path(), token.start(), token.end()), fixed)),
                  true));
      return;
    }
    unknownSpelling(draft, owner, name, "member", declared, available);
  }

  /// A required member the block leaves out.
  private static void missingMember(
      Explainer explainer,
      Draft draft,
      Located at,
      Block block,
      String owner,
      String name,
      Map<String, String> declared) {
    String type = declared.getOrDefault(name, "");
    Optional<EditorResult.Kind> kind = explainer.kind(at.path(), block);
    EditorResult.LocalNames names = kind.map(found -> found.names().get(name)).orElse(null);
    draft
        .summary(owner + " is missing `" + name + "`, " + Explainer.typeText(type, names) + ".")
        .fact("expected_type", type);
    Optional<Member> misspelled =
        block.members().stream()
            .filter(m -> !declared.containsKey(m.name().spelling()))
            .filter(m ->
                Near.single(
                        m.name().spelling(),
                        explainer.remaining(at.path(), block, declared).keySet())
                    .equals(Optional.of(name)))
            .filter(m -> {
              var choices =
                  explainer.queries().choices(at.path(), block).getOrDefault(name, List.of());
              return choices.isEmpty()
                  || (!m.value().isEmpty() && choices.contains(m.value().getFirst().spelling()));
            })
            .findFirst();
    if (misspelled.isPresent()) {
      misspelledMember(explainer, draft, at, owner, name, misspelled.orElseThrow());
      return;
    }
    kind.flatMap(EditorResult.Kind::docs)
        .map(docs -> docs.members().get(name))
        .ifPresent(text -> draft.detail("`" + name + "`: " + text));
    String example =
        explainer.slice(at.path(), block.kind().start(), block.end() - 1).stripTrailing()
            + "\n  "
            + name
            + " = "
            + Explainer.exampleValue(type)
            + "\n}";
    draft.step(
        "Add `"
            + name
            + "` with the value you mean. The value shown is a placeholder: no edit is"
            + " offered because only you know what it should be.",
        example);
  }

  /// A missing member that the block does hold, misspelled: the unknown member is the root cause,
  /// and renaming it clears both findings.
  private static void misspelledMember(
      Explainer explainer, Draft draft, Located at, String owner, String name, Member typo) {
    String written = typo.name().spelling();
    int line = explainer.line(at.path(), typo.name().start());
    draft
        .summary(
            owner
                + " is missing `"
                + name
                + "`, and `"
                + written
                + "` on line "
                + line
                + " looks like `"
                + name
                + "` misspelled.")
        .fact("misspelled_as", written)
        .step(
            "Rename `"
                + written
                + "` to `"
                + name
                + "`; that clears this finding and the one on `"
                + written
                + "`.")
        .fix(
            new Explanation.Fix(
                "Rename `" + written + "` to `" + name + "`",
                "The value written for `" + written + "` becomes the value of `" + name + "`.",
                List.of(
                    new Explanation.Edit(
                        Explainer.range(at.path(), typo.name().start(), typo.name().end()), name)),
                true));
    explainer.result().findings().stream()
        .map(EditorResult.Diagnostic::finding)
        .filter(f ->
            f.code() == Code.MEMBER
                && f.cause() == Cause.UNKNOWN
                && f instanceof Finding.Named named
                && named.name().equals(written))
        .findFirst()
        .ifPresent(draft::root);
  }

  /// A repeated property or box corner. Count only names immediately inside the member's braces.
  private static void duplicateNestedMember(
      Explainer explainer, Draft draft, Located at, Block block, String subject, String name) {
    List<Token> names =
        explainer.nestedMembers(at).stream()
            .map(Member::name)
            .filter(token -> token.spelling().equals(name))
            .toList();

    var lines = new ArrayList<String>();
    for (Token occurrence : names) {
      lines.add("line " + explainer.line(at.path(), occurrence.start()));
      if (occurrence.start() != at.offset()) {
        draft.related(
            Explainer.range(at.path(), occurrence.start(), occurrence.end()),
            "`" + name + "` is also given here.");
      }
    }
    draft
        .fact("block", Explainer.label(block).replace("`", ""))
        .fact("occurrences", String.valueOf(names.size()))
        .summary(
            subject
                + " `"
                + name
                + "` "
                + names.size()
                + " times ("
                + String.join(", ", lines)
                + "), so the design does not say which value applies.")
        .step(
            "Keep the `"
                + name
                + "` you mean and delete the others. This is your choice, so no edit is offered.");
  }

  /// A member written more than once.
  private static void duplicateMember(
      Explainer explainer, Draft draft, Located at, Block block, String owner, String name) {
    List<Member> all =
        block.members().stream().filter(m -> m.name().spelling().equals(name)).toList();
    var lines = new ArrayList<String>();
    for (Member member : all) {
      int line = explainer.line(at.path(), member.name().start());
      String value =
          member.value().isEmpty()
              ? "nothing"
              : explainer.slice(
                  at.path(), member.value().getFirst().start(), Explainer.memberEnd(member));
      lines.add("line " + line + " says `" + value.replace("\n", " ") + "`");
      if (member.name().start() != at.offset()) {
        draft.related(
            Explainer.range(at.path(), member.name().start(), member.name().end()),
            "`" + name + "` is also given here.");
      }
    }
    draft
        .summary(
            owner
                + " gives `"
                + name
                + "` "
                + all.size()
                + " times, so the design does not say which value applies: "
                + String.join("; ", lines)
                + ".")
        .fact("occurrences", String.valueOf(all.size()))
        .step(
            "Keep the `"
                + name
                + "` you mean and delete the others. This is your choice, so no edit is offered.");
  }

  /// `AE2005`: one finding for all blocks that share a name.
  static void duplicateElement(Explainer explainer, Draft draft, Located at) {
    String name = ((Finding.Named) draft.finding()).name();
    List<EditorQueries.Declaration> all = explainer.designNames(at);
    draft.label("This name is used more than once.");
    if (all.size() < 2) return;
    var places = new ArrayList<String>();
    for (EditorQueries.Declaration declaration : all) {
      Token token = declaration.block().name();
      places.add(
          Explainer.label(declaration.block())
              + " in `"
              + declaration.path()
              + "` line "
              + explainer.line(declaration.path(), token.start()));
      if (!(declaration.path().equals(at.path()) && token.start() == at.offset())) {
        draft.related(
            Explainer.range(declaration.path(), token.start(), token.end()),
            "Also named `" + token.spelling() + "`.");
      }
    }
    draft
        .summary(
            "More than one block is named `"
                + name
                + "`"
                + (places.isEmpty() ? "" : ": " + String.join(" and ", places))
                + ". Element names are shared by all design files, so a reference to `"
                + name
                + "` would be ambiguous.")
        .fact("name", name)
        .step(
            "Rename all but one of them, and update any member that names the renamed element."
                + " The new name is your choice, so no edit is offered.");
  }

  /// `AE2006`: a component in `uses` that is repeated or not locked.
  static void uses(Explainer explainer, Draft draft, Located at) {
    String id = ((Finding.Named) draft.finding()).name();
    draft.fact("component", id).reference("contracts/schemas/lock.schema.json");
    if (draft.finding().cause() == Cause.DUPLICATE) {
      draft
          .summary("`" + id + "` is listed in `uses` more than once.")
          .step("Remove the repeated `\"" + id + "\"` from `uses`.");
      return;
    }

    List<String> locked =
        explainer.result().metadata().stream()
            .flatMap(metadata -> metadata.kinds().stream())
            .map(EditorResult.Kind::component)
            .distinct()
            .toList();
    draft
        .category(Category.ENVIRONMENT)
        .summary(
            "The world uses `"
                + id
                + "`, but `world.lock` does not lock it, so its jar is never loaded and its kinds"
                + " are unavailable.")
        .fact("locked_components", String.join(", ", locked));
    Optional<String> near = Near.single(id, locked);
    if (near.isPresent() && at.token().isPresent()) {
      Token token = at.token().orElseThrow();
      draft
          .category(Category.SOURCE)
          .summary(
              "The world uses `"
                  + id
                  + "`, which `world.lock` does not lock. Did you mean `"
                  + near.orElseThrow()
                  + "`, which it does?")
          .fix(
              new Explanation.Fix(
                  "Use `" + near.orElseThrow() + "` instead of `" + id + "`",
                  "The world uses the locked component `" + near.orElseThrow() + "` and its kinds.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(at.path(), token.start(), token.end()),
                          "\"" + near.orElseThrow() + "\"")),
                  true));
      return;
    }
    draft.step(
        "Lock the component: run `ae component add --file <"
            + id
            + ".jar>` with its jar, or `ae component add "
            + id
            + " --distribution <file>`. If you did not mean to use it, remove it from `uses`.");
  }

  /// `AE2490`: a name in `allows` that no element has. It may be misspelled or its element gone,
  /// and changing it to another element's name lets that element write in the box, so no fix is
  /// preferred. The finding names the protection, so the name at fault is read from the token the
  /// finding is at.
  static void allowedElement(Explainer explainer, Draft draft, Located at) {
    if (draft.finding().cause() != Cause.UNKNOWN_ELEMENT
        || at.block().isEmpty()
        || at.member().isEmpty()
        || at.token().isEmpty()) return;
    Token token = at.token().orElseThrow();
    String name = token.spelling();
    String identity = explainer.queries().identity(name);
    List<Token> list = at.member().orElseThrow().value();
    draft
        .summary(
            Explainer.label(at.block().orElseThrow())
                + " lets `"
                + name
                + "` through, but no design file declares an element of that name. The name may be"
                + " misspelled, or the element may be gone.")
        .fact("element", identity);

    // A name written as a string is in the list too, and proposing it would repeat it.
    Set<String> listed = explainer.listed(at.path(), at.member().orElseThrow());
    Optional<String> near = explainer.elementNames().single(identity, listed);
    near.ifPresent(other -> explainer.definition(draft, other));
    near.ifPresent(other -> renamedAllowance(draft, at.path(), token, other));
    removedAllowance(draft, at.path(), list, token);
    if (near.isEmpty()) {
      draft.step(Prose.catalog(draft.finding().code()).remedy());
    }
  }

  /// Offers the other element's name in place of the written one, saying what the change lets it
  /// do.
  private static void renamedAllowance(Draft draft, String path, Token name, String other) {
    String title = "Change `" + name.spelling() + "` to `" + other + "`";
    draft
        .step(
            "If `"
                + other
                + "` is the element meant, change the name to it, which lets `"
                + other
                + "` write in the protection's box.")
        .fix(
            new Explanation.Fix(
                title,
                "The element `" + other + "`, which the list does not name, may write in the box.",
                List.of(
                    new Explanation.Edit(Explainer.range(path, name.start(), name.end()), other)),
                false));
  }

  /// Offers to take the name and one comma beside it out of the list. Only those two tokens go, so
  /// the comments and line breaks around them stay and the list still parses. The removal of an
  /// only name is left to the reader, since an empty list is refused.
  private static void removedAllowance(Draft draft, String path, List<Token> list, Token name) {
    int index = Collections.binarySearch(list, name, Comparator.comparingInt(Token::start));
    Token before = list.get(index - 1);
    Token after = list.get(index + 1);
    if (before.spelling().equals("[") && after.spelling().equals("]")) {
      draft.step(
          "`"
              + name.spelling()
              + "` is the only name, and `allows` cannot be empty. Name the element that may build"
              + " there, remove `allows` so that nothing may, or remove the protection if it is not"
              + " needed.");
      return;
    }

    Token comma = after.spelling().equals(",") ? after : before;
    draft
        .step("If the element is gone, remove `" + name.spelling() + "` from `allows`.")
        .fix(
            new Explanation.Fix(
                "Remove `" + name.spelling() + "` from `allows`",
                "No element gains or loses a way into the protection's box.",
                Stream.of(name, comma)
                    .sorted(Comparator.comparingInt(Token::start))
                    .map(gone ->
                        new Explanation.Edit(Explainer.range(path, gone.start(), gone.end()), ""))
                    .toList(),
                false));
  }

  /// `AE2320` and `AE2470`: an `owns` or `downgrade` block that names no element.
  static void namedElement(Explainer explainer, Draft draft, Located at) {
    if (draft.finding().cause() != Cause.UNKNOWN_ELEMENT) return;
    String name = ((Finding.Named) draft.finding()).name();
    String identity = explainer.queries().identity(name);
    Optional<String> near = explainer.elementNames().single(identity);
    String block = at.block().map(Explainer::label).orElse("This block");
    draft
        .summary(
            block + " names `" + name + "`, but no design file declares an element of that name.")
        .fact("name", identity);
    if (near.isPresent() && at.block().isPresent()) {
      Token token = at.block().orElseThrow().name();
      explainer.definition(draft, near.orElseThrow());
      draft
          .summary(
              block
                  + " names `"
                  + name
                  + "`, which no design file declares. Did you mean `"
                  + near.orElseThrow()
                  + "`?")
          .fix(
              new Explanation.Fix(
                  "Change `" + name + "` to `" + near.orElseThrow() + "`",
                  "The block applies to the element `" + near.orElseThrow() + "`.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(at.path(), token.start(), token.end()),
                          near.orElseThrow())),
                  true));
    }
  }

  /// `AE2340`: a data file that is missing, named by a malformed string, of a library the lock does
  /// not name or not the kit its member names, and a kit with findings.
  static void dataFile(Explainer explainer, Draft draft, Located at) {
    String path = ((Finding.Named) draft.finding()).name();
    draft.fact("data_file", path);
    if (draft.finding().cause() == Cause.UNREADABLE_KIT) {
      unreadableKit(explainer, draft, at, path);
      return;
    }
    if (draft.finding().cause() == Cause.NOT_A_KIT) {
      draft
          .summary(
              "`"
                  + path
                  + "` is not a kit. This member names a kit, a file under `data/` whose name ends"
                  + " in `.aekit`.")
          .step("Name a kit file, whose name ends in `.aekit`.");
      return;
    }
    if (draft.finding().cause() == Cause.MALFORMED_PATH) {
      malformedPath(draft, path);
      return;
    }
    Optional<LibraryPath> library = LibraryPath.read(path);
    if (library.isPresent()) {
      libraryDataFile(explainer, draft, at, library.orElseThrow());
      return;
    }
    Optional<String> owner = explainer.queries().library(at.path());
    if (owner.isPresent()) {
      missingOwnFile(explainer, draft, at, path, owner.orElseThrow());
      return;
    }

    List<String> present =
        captured(explainer, draft, at, explainer.queries().dataDirectory(at.path()));
    draft
        .category(Category.ENVIRONMENT)
        .summary("`" + path + "` names `data/" + path + "`, which does not exist.")
        .fact("data_files", String.join(", ", present));
    Optional<String> near = Near.single(path, present);
    if (near.isPresent() && at.token().isPresent()) {
      Token token = at.token().orElseThrow();
      draft
          .category(Category.SOURCE)
          .summary(
              "`data/"
                  + path
                  + "` does not exist. Did you mean `"
                  + near.orElseThrow()
                  + "`, which does?")
          .fix(
              new Explanation.Fix(
                  "Use `" + near.orElseThrow() + "`",
                  "The element reads `data/" + near.orElseThrow() + "`.",
                  List.of(
                      new Explanation.Edit(
                          Explainer.range(at.path(), token.start(), token.end()),
                          "\"" + near.orElseThrow() + "\"")),
                  true));
      return;
    }
    draft.step(
        "Create `data/" + path + "` in the assembly, or name a file that exists under `data/`.");
  }

  /// A string that is neither a path nor a library's id, a colon and a path.
  private static void malformedPath(Draft draft, String written) {
    if (LibraryPath.meant(written)) {
      draft
          .summary(
              "`"
                  + written
                  + "` does not name a library's file. A string with a colon is a library's id, one"
                  + " colon and a path under that library's `data/`, such as"
                  + " `\"example.tiles:kits/blue.aekit\"`, all in lower case.")
          .step("Write the library's id, one colon and the path under its `data/`.");
      return;
    }

    draft
        .summary(
            "`"
                + written
                + "` is not a data file path. A path names a file under `data/` with lower case"
                + " segments joined by `/`, such as `\"terrain/heights.json\"`, with no `..`, no"
                + " leading `/` and no hidden segment.")
        .step("Write the path relative to `data/`.");
  }

  /// A regular file may have a name that the member cannot take. Filter before listing or ranking
  /// the paths, so an invalid spelling cannot hide the closest usable file.
  private static List<String> captured(
      Explainer explainer, Draft draft, Located at, String prefix) {
    var paths = draft.diagnostic().dataPaths().stream();
    if (draft.diagnostic().dataPaths().isEmpty()) {
      paths =
          explainer.result().inputs().orElse(List.of()).stream()
              .filter(input -> input.kind().equals("data") && input.digest().isPresent())
              .map(EditorResult.Input::path);
    }
    boolean kit = kitMember(explainer, at);
    return paths
        .filter(path -> path.startsWith(prefix))
        .map(path -> path.substring(prefix.length()))
        .filter(path -> Forms.DATA_PATH.matcher(path).matches())
        .filter(path -> !kit || Formatter.isKit(path))
        .toList();
  }

  /// Only the declared kind distinguishes a kit member from a raw data member naming a kit.
  private static boolean kitMember(Explainer explainer, Located at) {
    if (at.block().isEmpty() || at.member().isEmpty()) return false;
    String member = at.member().orElseThrow().name().spelling();
    return explainer
        .kind(at.path(), at.block().orElseThrow())
        .map(kind -> kind.kits().contains(member))
        .orElse(false);
  }

  /// A string that names a library's file: one of a library the lock does not name, or of a file
  /// that is not there for another file to read.
  private static void libraryDataFile(
      Explainer explainer, Draft draft, Located at, LibraryPath named) {
    String written = named.library() + ":" + named.path();
    Optional<String> directory = libraryDirectory(explainer, named);
    if (directory.isEmpty()) {
      draft
          .category(Category.ENVIRONMENT)
          .summary(
              "`"
                  + written
                  + "` names a file of the library `"
                  + named.library()
                  + "`, which `world.lock` does not lock.")
          .step(
              "Add `" + named.library() + "` under `libraries` in `world.lock`, or correct the id.")
          .stepIfLocked("Add `" + named.library() + "` under `libraries` in `world.lock`.");
      return;
    }
    if (named.file(directory.orElseThrow()).isEmpty()) {
      draft
          .category(Category.ENVIRONMENT)
          .summary(
              "`"
                  + written
                  + "` names a solved file or a store of the library, which no other file can"
                  + " read.")
          .step("Name another file that the library ships under `data/`.");
      return;
    }

    missingLibraryFile(explainer, draft, at, named, directory.orElseThrow());
  }

  /// A file the library does not ship, with the one it ships under the closest path.
  private static void missingLibraryFile(
      Explainer explainer, Draft draft, Located at, LibraryPath named, String directory) {
    List<String> present =
        captured(explainer, draft, at, directory + "/data/").stream()
            .filter(path -> new LibraryPath(named.library(), path).file(directory).isPresent())
            .toList();
    String file = "`data/" + named.path() + "` of the library `" + named.library() + "`";
    draft
        .category(Category.ENVIRONMENT)
        .summary(file + " does not exist.")
        .fact("data_files", String.join(", ", present));
    Optional<String> near = Near.single(named.path(), present);
    if (near.isEmpty() || at.token().isEmpty()) {
      draft.step("Name a file that the library `" + named.library() + "` ships under `data/`.");
      return;
    }

    Token token = at.token().orElseThrow();
    String other = named.library() + ":" + near.orElseThrow();
    draft
        .category(Category.SOURCE)
        .summary(file + " does not exist. Did you mean `" + near.orElseThrow() + "`, which does?")
        .fix(
            new Explanation.Fix(
                "Use `" + other + "`",
                "The element reads `data/" + near.orElseThrow() + "` of the library.",
                List.of(
                    new Explanation.Edit(
                        Explainer.range(at.path(), token.start(), token.end()),
                        "\"" + other + "\"")),
                true));
  }

  /// A path in a library's design names a file under that library's `data/`, so only the files the
  /// library ships are suggested.
  private static void missingOwnFile(
      Explainer explainer, Draft draft, Located at, String path, String directory) {
    List<String> present = captured(explainer, draft, at, directory + "/data/");
    String file = "`data/" + path + "` of this file's library";
    draft
        .category(Category.ENVIRONMENT)
        .summary(
            Near.single(path, present)
                .map(near -> file + " does not exist. Did you mean `" + near + "`, which does?")
                .orElseGet(() -> "`" + path + "` names " + file + ", which does not exist."))
        .fact("data_files", String.join(", ", present));
  }

  /// The directory of the library a string names, when the lock names it.
  private static Optional<String> libraryDirectory(Explainer explainer, LibraryPath named) {
    return explainer
        .result()
        .metadata()
        .map(metadata -> metadata.libraryIds().get(named.library()));
  }

  /// A kit with findings of its own. The first of them leads from the member that names the kit to
  /// what to fix.
  private static void unreadableKit(Explainer explainer, Draft draft, Located at, String named) {
    String kit = explainer.queries().namedFile(at.path(), named).orElse("data/" + named);
    draft
        .category(Category.ENVIRONMENT)
        .summary(
            "`"
                + named
                + "` names the kit `"
                + kit
                + "`, which has findings of its own, so nothing is built from the design.")
        .fact("kit", kit)
        .step("Fix the findings in `" + kit + "`.");
    explainer.result().findings().stream()
        .map(EditorResult.Diagnostic::finding)
        .filter(
            finding -> finding.place() instanceof Place.Position place && place.path().equals(kit))
        .findFirst()
        .ifPresent(draft::root);
  }

  /// Members as `name` (type), in declaration order.
  private static String describe(Map<String, String> declared) {
    var parts = new ArrayList<String>();
    declared.forEach((name, type) -> parts.add("`" + name + "` (" + type + ")"));
    return String.join(", ", parts);
  }

  private static List<String> quoted(List<String> names) {
    return names.stream().map(name -> "`" + name + "`").toList();
  }
}
