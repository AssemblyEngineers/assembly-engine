package org.assemblyengine.engine.language.syntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Recovery.Trace;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Call;
import org.assemblyengine.engine.language.syntax.Syntax.Comment;
import org.assemblyengine.engine.language.syntax.Syntax.DecimalValue;
import org.assemblyengine.engine.language.syntax.Syntax.Declaration;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.FileItem;
import org.assemblyengine.engine.language.syntax.Syntax.FileTree;
import org.assemblyengine.engine.language.syntax.Syntax.FractionValue;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListEntry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.ParameterEntry;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Scalar;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.jspecify.annotations.Nullable;

/// The grammar step of the syntax stage: matches a file against the symbol `file` of the language
/// grammar, written out one method to a production. A record entry reads its first name and the
/// following space before choosing a member or a block. A descent that fails at the first code
/// point no continuation accepts fails exactly where a syntax finding belongs: at the first code
/// point at which the file stops being the start of a sentence of the grammar.
///
/// A list holds scalars and lists of scalars, or records, and a comment may stand among the items
/// of an outer list.
///
/// Lists and records, including nested block bodies, nest at most [#NESTING_LIMIT] deep. The parser
/// and everything that walks its tree recurse once for each level, so it stops at the first list or
/// record that is too deep and never descends into it.
///
/// Every parse method returns empty once the parser has failed, and the failure is the offset it
/// recorded first, so the parser never reports a later offset for the same file.
public final class Parser {
  /// A string reached a line break or end of file between characters, outside an escape.
  public static final String CLOSING_QUOTE_EXPECTATION = "Expected a closing double quote.";

  /// The record around a list, or the file, ends where the list goes on or closes.
  public static final String CLOSING_BRACKET_EXPECTATION = "Expected `]` to close the list.";

  /// The most lists and records that may stand one inside another, the value of a block's member
  /// being the first.
  public static final int NESTING_LIMIT = 64;

  /// A list or a record stands deeper than [#NESTING_LIMIT].
  public static final String NESTING_EXPECTATION =
      "Lists and records nest at most " + NESTING_LIMIT + " deep.";

  private static final int END = -1;

  /// A bracketed input also allows numeric items for position checking.
  private enum ListDepth {
    OUTER,
    INNER,
    INPUT
  }

  /// A declaration can omit a default, while an argument must supply a value.
  private enum ParametersKind {
    DECLARATIONS,
    ARGUMENTS
  }

  /// The words and any declarations read before a block's optional call and body.
  private record Header(Name type, Name name, Optional<Declaration> declaration) {}

  /// What the items of a list are: scalars and lists of scalars, or records.
  private enum Items {
    SCALARS,
    RECORDS
  }

  private final SourceText source;
  private final int limit;
  private boolean assemblyDesign;
  private boolean inDefinition;
  private int pos;
  private int failure = -1;
  private String expectation = "";
  private boolean tooDeep;
  // The lists and records open around the current offset, a block's own record among them.
  private int open;
  private @Nullable Trace trace;

  private Parser(SourceText source) {
    this(source, source.length());
  }

  private Parser(SourceText source, int limit) {
    this.source = source;
    this.limit = limit;
  }

  /// The outcome of parsing: a tree, or the first place at which the file cannot be read. For a
  /// grammar failure that is the offset of the first code point no sentence continues with, which
  /// is the file's length when the file ends too soon.
  public sealed interface Result {
    /// The file matches the grammar.
    record Matched(FileTree tree) implements Result {}

    /// The first grammar failure, with precise wording when a delimiter is missing.
    record Failed(int offset, String expectation) implements Result {}

    /// A list or a record stands too deep, before any grammar failure the file may hold. The offset
    /// is that of its opening bracket or brace.
    record TooDeep(int offset) implements Result {}
  }

  /// Parses a whole file against the language grammar and the nesting limit.
  public static Result parse(SourceText source) {
    return new Parser(source).result();
  }

  /// Designs admit templates and keep dotted candidates intact for binding.
  public static Result parseDesign(SourceText source) {
    var parser = new Parser(source);
    parser.assemblyDesign = true;
    return parser.result();
  }

  /// Only recovery reads a single production at an original source offset.
  static Parser designAt(SourceText source, int offset) {
    return designAt(source, offset, source.length());
  }

  /// Check an editor's candidate declaration against the grammar without reading its neighbors.
  public static boolean matchesDesignBlock(SourceText source, int start, int end) {
    return designAt(source, start, end).result() instanceof Result.Matched;
  }

  /// A proven sibling ends the preceding production even when its text also parses as a child.
  static Parser designAt(SourceText source, int offset, int limit) {
    var parser = new Parser(source, limit);
    parser.assemblyDesign = true;
    parser.pos = offset;
    return parser;
  }

  /// A restart needs a complete header through the start of its call or record.
  Optional<Recovery.Identity> candidateHeader() {
    var header = header();
    skipSpace();
    if (failed() || (peek() != '{' && peek() != '=')) return Optional.empty();
    return header.map(Parser::identity);
  }

  /// A row can have inputs, and a child cannot declare a template or use a qualified name.
  Optional<Recovery.Identity> childHeader() {
    var type = name();
    if (type.isEmpty() || !requireSpace()) return Optional.empty();
    var name = name();
    if (name.isEmpty()) return Optional.empty();
    skipSpace();
    boolean row = type.get().text().equals("each") && peek() != '=';
    if (row) {
      parameters(ParametersKind.ARGUMENTS);
      skipSpace();
    }
    if (failed() || (peek() != '{' && peek() != '=')) return Optional.empty();
    return Optional.of(new Recovery.Identity(type.get(), name.get(), false, row));
  }

  private static Recovery.Identity identity(Header header) {
    return new Recovery.Identity(
        header.type(), header.name(), header.declaration().isPresent(), false);
  }

  /// Parse one block for recovery and retain the first failure on the original source.
  Optional<Block> diagnosticBlock(Trace trace) {
    this.trace = trace;
    var block = block();
    if (!failed() && peek() != END && skipGap(new ArrayList<>()) == 0) fail();
    if (failed()) {
      trace.failure = new Result.Failed(failure, expectation);
      trace.tooDeep = tooDeep;
      return Optional.empty();
    }
    return block;
  }

  /// Stop at the first failed production, including the nesting limit.
  private Result result() {
    FileTree tree = file();
    if (tooDeep) {
      return new Result.TooDeep(failure);
    }
    return failed() ? new Result.Failed(failure, expectation) : new Result.Matched(tree);
  }

  /// Whether the complete spelling is one numeric token without surrounding layout.
  public static boolean numberSpelling(String spelling) {
    var source = new SourceText("", spelling.codePoints().toArray());
    var parser = new Parser(source);
    return parser.number().isPresent() && !parser.failed() && parser.pos == source.length();
  }

  private boolean failed() {
    return failure >= 0;
  }

  private void fail() {
    fail("");
  }

  /// Records the first grammar failure and its optional wording.
  private void fail(String message) {
    if (!failed()) {
      failure = pos;
      expectation = message;
    }
  }

  private int peek() {
    return pos < limit ? source.at(pos) : END;
  }

  /// Takes the bracket or brace that is next, which opens a list or a record, unless what it opens
  /// would stand too deep. The block's own record is not counted, so the value of a member is the
  /// first level.
  private boolean enter() {
    if (open > NESTING_LIMIT) {
      tooDeep = !failed();
      fail();
      return false;
    }
    open++;
    pos++;
    return true;
  }

  /// Matches a file of blocks and definitions separated by gaps.
  ///
  /// A comment that runs to the end of the file is taken by the gap, as the file's last `Comment`.
  /// Inside a record it leaves the end of the file where a member or a brace must be, so it fails
  /// there, at the same offset.
  private FileTree file() {
    var items = new ArrayList<FileItem>();
    skipGap(items);

    while (!failed() && peek() != END) {
      block().ifPresent(items::add);
      if (failed()) {
        break;
      }
      int gap = skipGap(items);
      if (!failed() && gap == 0 && peek() != END) {
        fail();
      }
    }

    return new FileTree(items);
  }

  /// A third word after `template` distinguishes a definition from the ordinary kind.
  private Optional<Block> block() {
    return header().flatMap(this::block);
  }

  /// Read a block or definition header, leaving its body or call for the next production.
  private Optional<Header> header() {
    inDefinition = false;
    Optional<Name> type = name();
    if (type.isEmpty() || !requireSpace()) {
      return Optional.empty();
    }

    Optional<Name> second = candidate();
    if (second.isEmpty()) return Optional.empty();
    int space = skipSpace();
    if (assemblyDesign
        && type.get().text().equals("template")
        && !second.get().text().contains(".")
        && space > 0
        && isNameStart(peek())) {
      inDefinition = true;
      return name()
          .flatMap(name -> {
            var declaration = new Declaration(type.get(), parameters(ParametersKind.DECLARATIONS));
            return Optional.of(new Header(second.get(), name, Optional.of(declaration)));
          });
    }
    return Optional.of(new Header(type.get(), second.get(), Optional.empty()));
  }

  /// A call can omit its body. Leave the gap after a bodyless call for the enclosing production.
  private Optional<Block> block(Header header) {
    Name type = header.type();
    Name name = header.name();
    var declaration = header.declaration();
    skipSpace();
    recordHeader(header);
    Optional<Call> call = Optional.empty();
    if (assemblyDesign && peek() == '=') {
      pos++;
      skipSpace();
      call = candidate().map(target -> new Call(target, parameters(ParametersKind.ARGUMENTS)));
      if (failed()) return Optional.empty();
      int end = pos;
      skipSpace();
      if (peek() != '{') {
        pos = end;
        var body = new RecordValue(end, List.of());
        return Optional.of(new Block(type, name, body, end, declaration, call, false));
      }
    }
    if (failed()) return Optional.empty();
    if (isNameStart(peek())) {
      fail("Expected `{` after `" + name.text() + "`.");
      return Optional.empty();
    }

    var tracking = trace;
    if (tracking != null && open == 0 && peek() == '{') tracking.opening = pos;
    Optional<RecordValue> body = recordValue(name.text());
    if (body.isEmpty()) return Optional.empty();
    return Optional.of(new Block(type, name, body.get(), pos, declaration, call, true));
  }

  /// A name can reserve an identity only once the grammar reaches the start of its body or call.
  private void recordHeader(Header header) {
    var tracking = trace;
    if (tracking == null || failed() || (peek() != '{' && peek() != '=')) return;
    if (open == 0) {
      tracking.identity = identity(header);
      tracking.headerEnd = pos;
    } else if (open == 1 && tracking.opening >= 0) {
      tracking.nested.add(identity(header));
    }
  }

  /// Parentheses are optional. A gap belongs to the following production when they are absent.
  private Optional<Parameters> parameters(ParametersKind kind) {
    int before = pos;
    skipSpace();
    if (peek() != '(') {
      pos = before;
      return Optional.empty();
    }
    int start = pos++;
    var entries = new ArrayList<ParameterEntry>();
    skipGap(entries);
    if (peek() != ')') {
      while (!failed()) {
        Optional<Parameter> parameter = parameter(kind);
        if (parameter.isEmpty()) return Optional.empty();
        entries.add(parameter.get());
        skipGap(entries);
        if (peek() != ',') break;
        pos++;
        skipGap(entries);
      }
    }
    if (failed() || !expect(')')) return Optional.empty();
    return Optional.of(new Parameters(start, entries, pos));
  }

  /// Only declarations can omit the equals sign and value.
  private Optional<Parameter> parameter(ParametersKind kind) {
    Optional<Name> name = name();
    if (name.isEmpty()) return Optional.empty();
    skipSpace();
    if (kind == ParametersKind.DECLARATIONS && peek() != '=') {
      return Optional.of(new Parameter(name.get(), Optional.empty()));
    }
    if (!assignment(name.get())) return Optional.empty();
    skipSpace();
    // A default must be literal even when it contains a list or a record.
    boolean definition = inDefinition;
    inDefinition = definition && kind == ParametersKind.ARGUMENTS;
    // A top-level header has the same depth allowance as a member in its block's body.
    int enclosing = open;
    open = Math.max(1, open);
    Optional<Value> value =
        peek() == '[' ? list(ListDepth.INPUT).map(item -> item) : value(name.get());
    open = enclosing;
    inDefinition = definition;
    return value.map(item -> new Parameter(name.get(), Optional.of(item)));
  }

  /// A record holds members and nested blocks separated by gaps.
  private Optional<RecordValue> recordValue(String owner) {
    int start = pos;
    if (peek() != '{') {
      fail();
      return Optional.empty();
    }
    if (!enter()) {
      return Optional.empty();
    }

    var entries = new ArrayList<Entry>();
    skipGap(entries);
    while (!failed() && peek() != '}') {
      recordEntryAt(start);
      Optional<Entry> entry = entry();
      if (entry.isEmpty()) {
        return Optional.empty();
      }
      entries.add(entry.get());
      int gap = skipGap(entries);
      if (!failed() && peek() != '}') {
        if (peek() == END) {
          recordEntryAt(start);
          fail(
              owner.isEmpty()
                  ? "Expected `}` to close the record."
                  : "Expected `}` to close `" + owner + "`.");
        } else if (gap == 0) {
          fail();
        }
      }
    }

    if (failed()) {
      return Optional.empty();
    }
    pos++;
    open--;
    return Optional.of(new RecordValue(start, entries));
  }

  private void recordEntryAt(int start) {
    var tracking = trace;
    if (tracking != null && open == 1 && tracking.opening == start) tracking.entries.add(pos);
  }

  /// A second word starts a nested block. An equals sign starts a member's value.
  private Optional<Entry> entry() {
    Optional<Name> name = name();
    if (name.isEmpty()) {
      return Optional.empty();
    }

    int space = skipSpace();
    if (!failed() && space > 0 && isNameStart(peek())) {
      return name().flatMap(child -> nested(name.get(), child));
    }
    if (failed() || !assignment(name.get())) {
      return Optional.empty();
    }
    skipSpace();
    if (failed()) {
      return Optional.empty();
    }
    int start = pos;
    var value = value(name.get());
    var tracking = trace;
    if (tracking != null) tracking.member(name.get(), start, pos, peek(), value.orElse(null));
    return value.map(item -> new Member(name.get(), item));
  }

  /// Reserve the row syntax separately from an ordinary member or a call of kind `each`.
  private Optional<Entry> nested(Name type, Name name) {
    skipSpace();
    if (assemblyDesign && type.text().equals("each") && peek() != '=') {
      Optional<Parameters> arguments = parameters(ParametersKind.ARGUMENTS);
      skipSpace();
      var tracking = trace;
      if (tracking != null && open == 1 && tracking.opening >= 0 && !failed() && peek() == '{') {
        tracking.nested.add(new Recovery.Identity(type, name, false, true));
      }
      return recordValue(name.text()).map(body -> new Each(type, name, arguments, body, pos));
    }
    return block(new Header(type, name, Optional.empty())).map(block -> block);
  }

  /// Reads the member's separator, distinguishing a missing separator from unexpected punctuation.
  private boolean assignment(Name member) {
    int next = peek();
    if (next == '=') {
      pos++;
      return true;
    }
    if ((next >= '0' && next <= '9') || next == '-' || next == '"' || next == '[' || next == '{') {
      fail("Expected `=` after `" + member.text() + "`.");
    } else {
      fail();
    }
    return false;
  }

  /// Matches `value ::= Integer | Decimal | Fraction | String | Word | list | record`. A word is
  /// one token, so the code point after it tells the next member from the rest of the value.
  private Optional<Value> value(Name member) {
    if (inDefinition && peek() == '$') return placeholder().map(value -> value);
    if (isNameStart(peek())) {
      return word().map(value -> value);
    }
    return switch (peek()) {
      case '{' -> recordValue(member.text()).map(value -> value);
      case '[' -> list(ListDepth.OUTER).map(value -> value);
      case '"' -> string().map(value -> value);
      default -> number();
    };
  }

  private Optional<Placeholder> placeholder() {
    int start = pos++;
    return name().map(name -> new Placeholder(start, name.text()));
  }

  /// A design's second word and word values may carry one assembly qualifier.
  private Optional<Name> candidate() {
    Optional<Name> first = name();
    if (!assemblyDesign || first.isEmpty() || peek() != '.') return first;
    pos++;
    int start = first.orElseThrow().offset();
    return name().map(segment -> new Name(start, source.spelling(start, pos)));
  }

  /// Matches a word, preserving its source spelling for typed binding.
  private Optional<WordValue> word() {
    return candidate().map(name -> new WordValue(name.offset(), name.text()));
  }

  /// Matches `Integer | Decimal | Fraction`. The sign belongs to the first digits, and the minus
  /// sign of a zero is allowed only before the point of a decimal that is not zero.
  private Optional<Value> number() {
    int start = pos;
    boolean negative = peek() == '-';
    if (negative) {
      pos++;
    }
    if (negative && peek() == '0') {
      return negativeZeroDecimal(start);
    }

    if (peek() == '0') {
      pos++;
    } else if (peek() >= '1' && peek() <= '9') {
      digits();
    } else {
      fail();
      return Optional.empty();
    }

    return switch (peek()) {
      case '.' -> decimalPoint(start);
      case '/' -> denominator(start);
      default -> Optional.of(new IntegerValue(start, source.spelling(start, pos)));
    };
  }

  /// Matches the rest of `Decimal` after its whole part: a point and one or more digits.
  private Optional<Value> decimalPoint(int start) {
    pos++;
    if (peek() < '0' || peek() > '9') {
      fail();
      return Optional.empty();
    }
    digits();
    return Optional.of(new DecimalValue(start, source.spelling(start, pos)));
  }

  /// Matches `'-0.' [0-9]* [1-9] [0-9]*`, the one decimal whose whole part has a sign and is zero,
  /// from the minus sign's offset. The digits after the point must hold one that is not zero, since
  /// a zero has no sign.
  private Optional<Value> negativeZeroDecimal(int start) {
    pos++;
    if (!expect('.')) {
      return Optional.empty();
    }

    boolean nonZero = false;
    while (peek() >= '0' && peek() <= '9') {
      nonZero |= peek() != '0';
      pos++;
    }
    if (!nonZero) {
      fail();
      return Optional.empty();
    }
    return Optional.of(new DecimalValue(start, source.spelling(start, pos)));
  }

  /// Matches the rest of `Fraction` after its numerator: a slash and an unsigned integer.
  private Optional<Value> denominator(int start) {
    pos++;
    if (peek() == '0') {
      pos++;
    } else if (peek() >= '1' && peek() <= '9') {
      digits();
    } else {
      fail();
      return Optional.empty();
    }
    return Optional.of(new FractionValue(start, source.spelling(start, pos)));
  }

  /// Takes the digits that are next, which may be none.
  private void digits() {
    while (peek() >= '0' && peek() <= '9') {
      pos++;
    }
  }

  /// Matches a list, allowing scalar lists as items only at the outer level. An outer list is of
  /// records when its first item is one, and may hold comments wherever layout may stand.
  private Optional<ListValue> list(ListDepth depth) {
    int start = pos;
    var entries = new ArrayList<ListEntry>();
    if (!enter()) {
      return Optional.empty();
    }

    layout(depth, entries);
    Items items = depth != ListDepth.INNER && peek() == '{' ? Items.RECORDS : Items.SCALARS;
    boolean more = !failed() && peek() != ']';
    while (more) {
      Optional<? extends Value> item = item(depth, items);
      if (item.isEmpty()) {
        return Optional.empty();
      }
      entries.add(item.get());
      layout(depth, entries);
      more = !failed() && peek() == ',';
      if (more) {
        pos++;
        layout(depth, entries);
      }
    }

    if (failed()) {
      return Optional.empty();
    }
    if (peek() == '}' || peek() == END) {
      fail(CLOSING_BRACKET_EXPECTATION);
      return Optional.empty();
    }
    if (!expect(']')) {
      return Optional.empty();
    }
    open--;
    return Optional.of(new ListValue(start, entries));
  }

  /// Matches one item of a list, which fails at its first code point when the item is not of the
  /// kind the list's first item set.
  private Optional<? extends Value> item(ListDepth depth, Items items) {
    if (items == Items.RECORDS) {
      return recordValue("");
    }
    if (depth != ListDepth.INNER && peek() == '[') return list(ListDepth.INNER);
    if (inDefinition && peek() == '$') return placeholder();
    if (depth == ListDepth.INPUT && peek() != '"' && !isNameStart(peek())) return number();
    return scalar();
  }

  /// Matches the layout between the parts of a list: a gap, which can hold comments, in an outer
  /// list, and a space in an inner one.
  private void layout(ListDepth depth, List<ListEntry> entries) {
    if (depth != ListDepth.INNER) {
      skipGap(entries);
    } else {
      skipSpace();
    }
  }

  /// Matches `scalar ::= Integer | String | Word`.
  private Optional<Scalar> scalar() {
    if (peek() == '"') {
      return string().map(string -> string);
    }
    if (isNameStart(peek())) {
      return word().map(word -> word);
    }
    return integer().map(integer -> integer);
  }

  /// Matches `Integer ::= '0' | '-'? [1-9] [0-9]*`.
  private Optional<IntegerValue> integer() {
    int start = pos;
    if (peek() == '0') {
      pos++;
    } else {
      if (peek() == '-') {
        pos++;
      }
      if (peek() < '1' || peek() > '9') {
        fail();
        return Optional.empty();
      }
      while (peek() >= '0' && peek() <= '9') {
        pos++;
      }
    }

    return Optional.of(new IntegerValue(start, source.spelling(start, pos)));
  }

  /// Matches `String ::= '"' ( StringChar | '\' '"' | '\' '\' )* '"'`.
  private Optional<StringValue> string() {
    int start = pos;
    pos++;
    while (peek() != '"') {
      int next = peek();
      if (next == '\\') {
        pos++;
        if (peek() != '"' && peek() != '\\') {
          fail();
          return Optional.empty();
        }
      } else if (!isStringChar(next)) {
        // A carriage return on its own is an invalid character, even at the end of the file.
        boolean lineBreak = next == '\n' || (next == '\r' && source.at(pos + 1) == '\n');
        fail(next == END || lineBreak ? CLOSING_QUOTE_EXPECTATION : "");
        return Optional.empty();
      }
      pos++;
    }
    pos++;
    return Optional.of(new StringValue(start, source.spelling(start, pos)));
  }

  /// Matches `Name ::= [a-z] [a-z0-9_]*`.
  private Optional<Name> name() {
    int start = pos;
    if (!isNameStart(peek())) {
      fail();
      return Optional.empty();
    }
    pos++;
    while (isNameChar(peek())) {
      pos++;
    }

    return Optional.of(new Name(start, source.spelling(start, pos)));
  }

  /// Takes the code point if it is next, and fails at it if it is not.
  private boolean expect(int codePoint) {
    if (peek() != codePoint) {
      fail();
      return false;
    }
    pos++;
    return true;
  }

  /// Matches `S?`, where `S ::= ( #x20 | #x9 | Newline )+`, and returns how many code points it
  /// took. A newline is a line feed or a carriage return and a line feed. A carriage return that no
  /// line feed follows is a prefix of a line end, so the failure is at the code point after it.
  private int skipSpace() {
    int start = pos;
    while (!failed()) {
      int c = peek();
      if (c == ' ' || c == '\t' || c == '\n') {
        pos++;
      } else if (c == '\r') {
        pos++;
        if (!expect('\n')) {
          break;
        }
      } else {
        break;
      }
    }

    return pos - start;
  }

  /// Matches `S`, failing when no layout is there.
  private boolean requireSpace() {
    if (skipSpace() == 0) {
      fail();
    }
    return !failed();
  }

  /// Matches `Gap?`, where `Gap ::= ( #x20 | #x9 | Newline | Comment Newline )+`, adding each
  /// comment to `into`, and returns how many code points it took.
  private int skipGap(List<? super Comment> into) {
    int start = pos;
    while (!failed()) {
      if (peek() == '#') {
        comment(into);
      } else if (skipSpace() == 0) {
        break;
      }
    }

    return pos - start;
  }

  /// Matches a `Comment` and the newline that ends it, which is the end of the file for the file's
  /// last comment, and adds the comment to `into` without its trailing spaces and tabs.
  private void comment(List<? super Comment> into) {
    int start = pos;
    pos++;
    while (isCommentChar(peek())) {
      pos++;
    }
    int end = pos;

    if (peek() == '\r') {
      pos++;
      expect('\n');
    } else if (peek() == '\n') {
      pos++;
    } else if (peek() != END) {
      fail();
    }
    if (failed()) {
      return;
    }

    int last = end;
    while (last > start && (source.at(last - 1) == ' ' || source.at(last - 1) == '\t')) {
      last--;
    }
    into.add(new Comment(start, source.spelling(start, last)));
  }

  static boolean isNameStart(int c) {
    return c >= 'a' && c <= 'z';
  }

  static boolean isNameChar(int c) {
    return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
  }

  /// Whether a code point matches `StringChar`.
  static boolean isStringChar(int c) {
    return (c >= 0x20 && c <= 0x21)
        || (c >= 0x23 && c <= 0x5B)
        || (c >= 0x5D && c <= 0x7E)
        || isAboveAscii(c);
  }

  /// Whether a code point is one a `Comment` holds.
  static boolean isCommentChar(int c) {
    return c == '\t' || (c >= 0x20 && c <= 0x7E) || isAboveAscii(c);
  }

  /// Whether a code point is one that `StringChar` and `Comment` both take above ASCII: everything
  /// from U+00A0 except surrogates, U+FFFE and U+FFFF.
  private static boolean isAboveAscii(int c) {
    return (c >= 0xA0 && c <= 0xD7FF)
        || (c >= 0xE000 && c <= 0xFFFD)
        || (c >= 0x10000 && c <= 0x10FFFF);
  }
}
