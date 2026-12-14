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
    String text = Canonical.of(new Syntax.FileTree(List.of(rewritten)));
    return new Result(
        text.substring(0, text.length() - 1),
        inserted == null ? Optional.empty() : Optional.of(Canonical.valueText(inserted)));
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
