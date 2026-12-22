package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.language.explain.EditorSyntax.Block;
import org.assemblyengine.engine.language.explain.EditorSyntax.Document;
import org.assemblyengine.engine.language.explain.EditorSyntax.Member;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;

/// The entries, records and names of a kit's open text, read from the recovered syntax of a design,
/// so that a kit the reader refuses still answers. A repeated key or name is declared by its first,
/// as it is for the reader.
final class KitOutline {
  /// A `{ ... }` value with the members read from between its braces. The end is the offset of the
  /// closing brace, or of the end of the file while the braces are still open.
  record Braced(Token open, int end, List<Member> members) {
    /// Whether an offset lies between the braces.
    boolean holds(int offset) {
      return offset >= open.end() && offset <= end;
    }
  }

  private final Document document;

  KitOutline(Document document) {
    this.document = document;
  }

  Document document() {
    return document;
  }

  /// The entries of one type, in the order of the file.
  List<Block> entries(String type) {
    return document.blocks().stream()
        .filter(block -> block.kind().spelling().equals(type))
        .toList();
  }

  /// The value of a key of the file's `kit` entry, when it is a record.
  private Optional<Braced> kitRecord(String key) {
    return entries("kit").stream()
        .findFirst()
        .flatMap(kit -> member(kit.members(), key))
        .flatMap(member -> braced(member.value()));
  }

  /// The roles the kit declares, each by the first member of its name.
  Map<String, Member> roles() {
    return firsts(kitRecord("roles").map(Braced::members).orElse(List.of()));
  }

  /// The letters the legend declares, each by the first member of its name.
  Map<String, Member> letters() {
    Map<String, Member> letters =
        firsts(kitRecord("legend").map(Braced::members).orElse(List.of()));
    letters.keySet().removeIf(name -> name.length() != 1);
    return letters;
  }

  /// The entries of one type by name, each name by its first entry.
  Map<String, Block> named(String type) {
    var named = new LinkedHashMap<String, Block>();
    entries(type).forEach(block -> named.putIfAbsent(block.name().spelling(), block));
    return named;
  }

  private static Map<String, Member> firsts(List<Member> members) {
    var firsts = new LinkedHashMap<String, Member>();
    members.forEach(member -> firsts.putIfAbsent(member.name().spelling(), member));
    return firsts;
  }

  /// The first member of a name.
  static Optional<Member> member(List<Member> members, String name) {
    return members.stream().filter(member -> member.name().spelling().equals(name)).findFirst();
  }

  /// A value that opens a record.
  Optional<Braced> braced(List<Token> value) {
    if (value.isEmpty() || !value.getFirst().spelling().equals("{")) return Optional.empty();
    int close = EditorSyntax.closing(value, 0);
    int limit = close < 0 ? value.size() : close;
    int end = close < 0 ? document.source().length() : value.get(close).start();
    return Optional.of(new Braced(value.getFirst(), end, EditorSyntax.members(value, 1, limit)));
  }

  /// The records that stand directly in a value that opens a list.
  List<Braced> records(List<Token> value) {
    var records = new ArrayList<Braced>();
    if (value.isEmpty() || !value.getFirst().spelling().equals("[")) return records;

    for (int i = 1; i < value.size(); i++) {
      if (!value.get(i).spelling().equals("{")) continue;
      List<Token> rest = value.subList(i, value.size());
      braced(rest).ifPresent(records::add);
      int close = EditorSyntax.closing(rest, 0);
      i = close < 0 ? value.size() : i + close;
    }

    return records;
  }

  /// The word a value is, when it is one.
  static Optional<Token> word(List<Token> value) {
    return value.size() == 1 && value.getFirst().kind() == Tokens.Kind.NAME
        ? Optional.of(value.getFirst())
        : Optional.empty();
  }
}
