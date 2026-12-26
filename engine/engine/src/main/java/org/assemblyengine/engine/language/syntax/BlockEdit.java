package org.assemblyengine.engine.language.syntax;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Comment;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;

/// Rewrites a parsed block while keeping comments nested in a replaced value.
public final class BlockEdit {
  private BlockEdit() {}

  /// The canonical block and the canonical value, when a value was set.
  public record Result(String block, Optional<String> value) {}

  /// Replaces or removes a member, or appends it after the block's existing entries.
  public static Result edit(Block block, String name, List<Value> replacement) {
    var entries = new ArrayList<Entry>();
    boolean found = false;
    Member inserted = null;
    for (Entry entry : block.body().entries()) {
      if (entry instanceof Member member && member.name().text().equals(name)) {
        found = true;
        comments(member.value(), entries);
        if (!replacement.isEmpty()) {
          inserted = new Member(member.name(), replacement.getFirst());
          entries.add(inserted);
        }
      } else {
        entries.add(entry);
      }
    }
    if (!found && !replacement.isEmpty()) {
      inserted = new Member(new Syntax.Name(0, name), replacement.getFirst());
      entries.add(inserted);
    }
    var body = new RecordValue(block.body().offset(), entries);
    var rewritten = new Block(block.type(), block.name(), body, block.end());
    return new Result(
        text(rewritten),
        inserted == null ? Optional.empty() : Optional.of(Canonical.valueText(inserted)));
  }

  /// The block with items added at the end of the list that a member holds. What the list already
  /// holds, its comments included, stays where it is.
  public static Block appended(Block block, String name, List<Value> items) {
    var entries = block.body().entries().stream().map(entry -> longer(entry, name, items)).toList();
    var body = new RecordValue(block.body().offset(), entries);
    return new Block(block.type(), block.name(), body, block.end());
  }

  /// The canonical text of a block, without the newline that ends a file.
  public static String text(Block block) {
    String text = Canonical.of(new Syntax.FileTree(List.of(block)));
    return text.substring(0, text.length() - 1);
  }

  /// The entry with the items added, when it is the member of the name and holds a list.
  private static Entry longer(Entry entry, String name, List<Value> items) {
    if (!(entry instanceof Member member
        && member.name().text().equals(name)
        && member.value() instanceof ListValue list)) {
      return entry;
    }
    var all = new ArrayList<>(list.entries());
    all.addAll(items);
    return new Member(member.name(), new ListValue(list.offset(), all));
  }

  /// Collects nested comments in their original traversal order.
  private static void comments(Value value, List<Entry> out) {
    switch (value) {
      case RecordValue record -> {
        for (Entry entry : record.entries()) {
          if (entry instanceof Comment comment) {
            out.add(comment);
          } else if (entry instanceof Member member) {
            comments(member.value(), out);
          }
        }
      }
      case ListValue list -> {
        for (var entry : list.entries()) {
          if (entry instanceof Comment comment) {
            out.add(comment);
          } else if (entry instanceof Value item) {
            comments(item, out);
          }
        }
      }
      case Syntax.Scalar _, Syntax.NumberValue _ -> {}
    }
  }
}
