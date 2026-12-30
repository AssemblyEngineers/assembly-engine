package org.assemblyengine.engine.language.explain;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

  /// What a name of a kit is a name of.
  enum Sort {
    ROLE,
    BRACE,
    PART,
    LETTER
  }

  /// A name and what it is a name of.
  record Name(Sort sort, String name) {}

  /// Where a name is written, as its declaration or as a use of it, at code point offsets.
  record Occurrence(Name name, int start, int end, boolean declaration) {
    static Occurrence declared(Sort sort, Token token) {
      return new Occurrence(new Name(sort, token.spelling()), token.start(), token.end(), true);
    }

    static Occurrence used(Sort sort, Token token) {
      return new Occurrence(new Name(sort, token.spelling()), token.start(), token.end(), false);
    }
  }

  private final Document document;

  KitOutline(Document document) {
    this.document = document;
  }

  /// Every declaration and use of a role, a brace, a part and a letter, in the order of the file. A
  /// word that names nothing the kit declares is none.
  List<Occurrence> occurrences() {
    var found = new ArrayList<Occurrence>();
    roles().values().forEach(role -> found.add(Occurrence.declared(Sort.ROLE, role.name())));
    named("brace")
        .values()
        .forEach(brace -> found.add(Occurrence.declared(Sort.BRACE, brace.name())));
    named("part").values().forEach(part -> found.add(Occurrence.declared(Sort.PART, part.name())));
    letters().values().forEach(key -> found.add(Occurrence.declared(Sort.LETTER, key.name())));
    paints(found);
    partUses(found);
    rowLetters(found);

    found.sort(Comparator.comparingInt(Occurrence::start));
    return List.copyOf(found);
  }

  /// The roles and braces that the legend's letters name.
  private void paints(List<Occurrence> found) {
    Set<String> roles = roles().keySet();
    Set<String> braces = named("brace").keySet();
    for (Member surface : kitRecord("surfaces").map(Braced::members).orElse(List.of())) {
      if (roles.contains(surface.name().spelling())) {
        found.add(Occurrence.used(Sort.ROLE, surface.name()));
      }
    }
    for (Member letter : kitRecord("legend").map(Braced::members).orElse(List.of())) {
      if (letter.name().spelling().length() != 1) continue;
      word(letter.value())
          .ifPresent(paint -> {
            if (roles.contains(paint.spelling())) {
              found.add(Occurrence.used(Sort.ROLE, paint));
            } else if (braces.contains(paint.spelling())) {
              found.add(Occurrence.used(Sort.BRACE, paint));
            }
          });
    }
  }

  /// The roles that cells name and the parts that `else` words name.
  private void partUses(List<Occurrence> found) {
    Set<String> roles = roles().keySet();
    Set<String> parts = named("part").keySet();
    for (Block part : entries("part")) {
      for (Member member : part.members()) {
        if (member.name().spelling().equals("cells")) {
          records(member.value()).stream()
              .flatMap(cell -> cell.members().stream())
              .filter(field -> field.name().spelling().equals("role"))
              .flatMap(field -> word(field.value()).stream())
              .filter(role -> roles.contains(role.spelling()))
              .forEach(role -> found.add(Occurrence.used(Sort.ROLE, role)));
        }
        if (member.name().spelling().equals("else")) {
          word(member.value())
              .filter(other -> parts.contains(other.spelling()))
              .ifPresent(other -> found.add(Occurrence.used(Sort.PART, other)));
        }
      }
    }
  }

  /// The letters of the legend where the rows of sections draw them.
  private void rowLetters(List<Occurrence> found) {
    Set<String> letters = letters().keySet();
    entries("section").stream()
        .flatMap(section -> section.members().stream())
        .filter(member -> member.name().spelling().equals("rows"))
        .flatMap(member -> member.value().stream())
        .filter(token -> token.kind() == Tokens.Kind.STRING)
        .forEach(row -> {
          int[] glyphs = row.spelling().codePoints().toArray();
          for (int i = 1; i < glyphs.length; i++) {
            String glyph = Character.toString(glyphs[i]);
            if (letters.contains(glyph)) {
              int start = row.start() + i;
              found.add(new Occurrence(new Name(Sort.LETTER, glyph), start, start + 1, false));
            }
          }
        });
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
    int close = EditorSyntax.closing(value, 0, value.size());
    int limit = close < 0 ? value.size() : close;
    int end = close < 0 ? document.source().length() : value.get(close).start();
    return Optional.of(new Braced(value.getFirst(), end, EditorSyntax.members(value, 1, limit)));
  }

  /// The records that stand directly in a value that opens a list, as the cells of a part do. A
  /// cell holds no braces, so one whose braces are still open ends where the next one starts rather
  /// than reading that one's keys as its own.
  List<Braced> records(List<Token> value) {
    var records = new ArrayList<Braced>();
    if (value.isEmpty() || !value.getFirst().spelling().equals("[")) return records;

    int[] closings = closings(value);
    for (int i = 1; i < value.size(); i++) {
      if (!value.get(i).spelling().equals("{")) continue;
      if (closings[i] >= 0) {
        braced(value.subList(i, closings[i] + 1)).ifPresent(records::add);
        i = closings[i];
        continue;
      }

      int next = i + 1;
      while (next < value.size() && !value.get(next).spelling().equals("{")) next++;
      int end = next < value.size() ? value.get(next).start() : document.source().length();
      List<Token> open = value.subList(i, next);
      records.add(new Braced(open.getFirst(), end, EditorSyntax.members(open, 1, open.size())));
      i = next - 1;
    }

    return records;
  }

  /// Where each opening delimiter closes, as [EditorSyntax#closing] finds it from that delimiter,
  /// and -1 for any other token and for one it finds no end of. One pass answers for all of them,
  /// since a closer of the wrong kind fails every delimiter open at it. Asking for each cell that
  /// is still open would go through the rest of the value every time.
  private static int[] closings(List<Token> tokens) {
    var closings = new int[tokens.size()];
    Arrays.fill(closings, -1);
    var open = new ArrayDeque<Integer>();
    for (int i = 0; i < tokens.size(); i++) {
      String text = tokens.get(i).spelling();
      if (text.equals("{") || text.equals("[")) open.addLast(i);
      if (text.equals("}") || text.equals("]")) {
        String expected = text.equals("}") ? "{" : "[";
        if (!open.isEmpty() && tokens.get(open.getLast()).spelling().equals(expected)) {
          closings[open.removeLast()] = i;
        } else {
          open.clear();
        }
      }
    }
    return closings;
  }

  /// The word a value is, when it is one.
  static Optional<Token> word(List<Token> value) {
    return value.size() == 1 && value.getFirst().kind() == Tokens.Kind.NAME
        ? Optional.of(value.getFirst())
        : Optional.empty();
  }
}
