package org.assemblyengine.engine.language.syntax;

import java.util.List;

/// The parse tree of a file that matches the language grammar. Layout is gone and comments remain,
/// in the order they were written, because canonical form keeps them. Every offset is an index into
/// the file's code points.
public final class Syntax {
  private Syntax() {}

  /// A name: a block type, a block name or a member name.
  public record Name(int offset, String text) {}

  /// A value: an integer, a decimal, a fraction, a string, a word, a list or a record.
  public sealed interface Value extends ListEntry
      permits Scalar, NumberValue, ListValue, RecordValue {
    /// Where the value's first character is.
    int offset();
  }

  /// What a list holds: an item or a comment.
  public sealed interface ListEntry permits Value, Comment {}

  /// A value that is one token.
  public sealed interface Scalar extends Value permits IntegerValue, StringValue, WordValue {}

  /// A word: a name written as a value, without quotes.
  public record WordValue(int offset, String text) implements Scalar {}

  /// An integer, spelled as the file spells it.
  public record IntegerValue(int offset, String text) implements Scalar {}

  /// A decimal or a fraction. Neither is a scalar, because only the value of a member may be one,
  /// so a list never holds it.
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
  public sealed interface Entry permits Member, Block, Comment {}

  /// What a file holds: a block or a comment.
  public sealed interface FileItem permits Block, Comment {}

  /// A comment, from its `#` to the last character that is not a space or a tab.
  record Comment(int offset, String text) implements Entry, FileItem, ListEntry {}

  /// `name = value`.
  public record Member(Name name, Value value) implements Entry {}

  /// `type name { ... }`.
  public record Block(Name type, Name name, RecordValue body, int end) implements FileItem, Entry {}

  /// A whole file.
  public record FileTree(List<FileItem> items) {
    /// Copies the items.
    public FileTree {
      items = List.copyOf(items);
    }
  }
}
