package org.assemblyengine.engine.language.syntax;

import java.util.List;
import java.util.Optional;

/// The parse tree of a file that matches the language grammar. Layout is gone and comments remain,
/// in the order they were written, because canonical form keeps them. Every offset is an index into
/// the file's code points.
public final class Syntax {
  private Syntax() {}

  /// A name: a block type, a block name or a member name.
  public record Name(int offset, String text) {}

  /// A value, including an input reference in a template.
  public sealed interface Value extends ListEntry
      permits Scalar, NumberValue, ListValue, RecordValue {
    /// Where the value's first character is.
    int offset();
  }

  /// What a list holds: an item or a comment.
  public sealed interface ListEntry permits Value, Comment {}

  /// A value that is one token.
  public sealed interface Scalar extends Value
      permits IntegerValue, StringValue, WordValue, Placeholder {}

  /// A whole value supplied by an input. The offset includes the dollar sign, the name does not.
  public record Placeholder(int offset, String text) implements Scalar {}

  /// A word: a name written as a value, without quotes.
  public record WordValue(int offset, String text) implements Scalar {}

  /// An integer, spelled as the file spells it.
  public record IntegerValue(int offset, String text) implements Scalar {}

  /// A decimal or a fraction. An ordinary list never holds one. A bracketed input may hold
  /// one so binding can identify the supplied value that fails a position check.
  public sealed interface NumberValue extends Value permits DecimalValue, FractionValue {
    /// The number as the file spells it.
    String text();
  }

  /// A decimal, spelled as the file spells it.
  public record DecimalValue(int offset, String text) implements NumberValue {}

  /// A fraction, spelled as the file spells it.
  public record FractionValue(int offset, String text) implements NumberValue {
    /// Where the denominator's first character is. The spelling is ASCII, so a character is a code
    /// point.
    public int denominatorOffset() {
      return offset + text.indexOf('/') + 1;
    }
  }

  /// A string, spelled as the file spells it, quotes and escapes included.
  public record StringValue(int offset, String spelling) implements Scalar {
    /// The characters between the quotes, with escapes as written.
    public String inner() {
      return spelling.substring(1, spelling.length() - 1);
    }

    /// The characters the string holds, each escape replaced by the character it stands for.
    public String text() {
      var text = new StringBuilder();
      String inner = inner();
      int i = 0;
      while (i < inner.length()) {
        // The grammar allows a backslash only before a quote or a backslash.
        if (inner.charAt(i) == '\\') {
          i++;
        }
        text.append(inner.charAt(i));
        i++;
      }

      return text.toString();
    }
  }

  /// A list of scalars and lists of scalars, or of records, with the comments written among them.
  public record ListValue(int offset, List<ListEntry> entries) implements Value {
    /// Copies the entries.
    public ListValue {
      entries = List.copyOf(entries);
    }

    /// The items of the list, without its comments.
    public List<Value> items() {
      return entries.stream().filter(Value.class::isInstance).map(Value.class::cast).toList();
    }
  }

  /// Braces around members, nested blocks and comments.
  public record RecordValue(int offset, List<Entry> entries) implements Value {
    /// Copies the entries.
    public RecordValue {
      entries = List.copyOf(entries);
    }
  }

  /// What a record holds: a member, a nested block or a comment.
  public sealed interface Entry permits Member, Block, Each, Comment {}

  /// What a file holds: a block or a comment.
  public sealed interface FileItem permits Block, Comment {}

  /// A comment, from its `#` to the last character that is not a space or a tab.
  record Comment(int offset, String text) implements Entry, FileItem, ListEntry, ParameterEntry {}

  /// `name = value`.
  public record Member(Name name, Value value) implements Entry {}

  /// An input declaration or an argument, with the comments around it kept in source order.
  public sealed interface ParameterEntry permits Parameter, Comment {}

  /// A declaration may omit its default. An argument always supplies a value.
  public record Parameter(Name name, Optional<Value> value) implements ParameterEntry {}

  /// The half-open range includes both parentheses. Omitted parentheses have no range.
  public record Parameters(int offset, List<ParameterEntry> entries, int end) {
    /// Copies the entries.
    public Parameters {
      entries = List.copyOf(entries);
    }

    /// The declarations or arguments, in written order.
    public List<Parameter> items() {
      return entries.stream()
          .filter(Parameter.class::isInstance)
          .map(Parameter.class::cast)
          .toList();
    }
  }

  /// A definition's keyword and optional input declarations.
  public record Declaration(Name keyword, Optional<Parameters> parameters) {}

  /// The template name and optional arguments following the equals sign.
  public record Call(Name name, Optional<Parameters> parameters) {}

  /// A reserved named row. The keyword marks the place to refuse it until rows are available.
  public record Each(
      Name keyword, Name name, Optional<Parameters> parameters, RecordValue body, int end)
      implements Entry {}

  /// A block, possibly a definition, a call or both. A call without braces has an empty body
  /// at its end for traversal. Only a written body has a source range.
  public record Block(
      Name type,
      Name name,
      RecordValue body,
      int end,
      Optional<Declaration> declaration,
      Optional<Call> call,
      boolean hasBody)
      implements FileItem, Entry {
    /// An ordinary block always has a written body.
    public Block(Name type, Name name, RecordValue body, int end) {
      this(type, name, body, end, Optional.empty(), Optional.empty(), true);
    }
  }

  /// A whole file.
  public record FileTree(List<FileItem> items) {
    /// Copies the items.
    public FileTree {
      items = List.copyOf(items);
    }
  }
}
