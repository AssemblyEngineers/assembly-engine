package org.assemblyengine.engine.kit;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// The names a kit's references are looked up in. Roles and letters come from the first `roles` and
/// `legend` of its one `kit` entry. Each is empty when that is not a record to read, and then
/// nothing is judged against it.
///
/// @param roles the names of the kit's roles
/// @param letters the keys of the legend, whatever their values are
/// @param paints the word each letter of the legend is given, for the cells of a grid
/// @param braces the names of the braces
/// @param parts the names of the parts
record Declared(
    Optional<Set<String>> roles,
    Optional<Set<String>> letters,
    Map<String, String> paints,
    Set<String> braces,
    Set<String> parts) {
  /// Looks up the names of a kit file's entries without judging any of them.
  ///
  /// @param kits the `kit` entries, of which only the first is read
  static Declared of(List<Block> kits, List<Block> braces, List<Block> parts) {
    Optional<Block> kit = kits.stream().findFirst();
    Optional<List<Member>> roles = kit.flatMap(entry -> record(entry, "roles"));
    Optional<List<Member>> legend = kit.flatMap(entry -> record(entry, "legend"));
    var paints = new LinkedHashMap<String, String>();
    for (Member member : legend.orElse(List.of())) {
      if (member.value() instanceof WordValue word) {
        paints.putIfAbsent(member.name().text(), word.text());
      }
    }

    return new Declared(
        roles.map(Declared::keys), legend.map(Declared::keys), paints, names(braces), names(parts));
  }

  /// Whether a word can be left standing for a role: there is one of that name, or there is no
  /// record of roles to judge it against.
  boolean mayBeRole(String word) {
    return roles.map(names -> names.contains(word)).orElse(true);
  }

  /// The members of the record that the first value of a key is, if it is one.
  private static Optional<List<Member>> record(Block entry, String key) {
    return Judge.written(entry.body()).stream()
        .filter(member -> member.name().text().equals(key))
        .findFirst()
        .flatMap(member ->
            member.value() instanceof RecordValue record
                ? Optional.of(Judge.written(record))
                : Optional.empty());
  }

  private static Set<String> keys(List<Member> members) {
    return members.stream()
        .map(member -> member.name().text())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }

  private static Set<String> names(List<Block> entries) {
    return entries.stream()
        .map(entry -> entry.name().text())
        .collect(Collectors.toCollection(LinkedHashSet::new));
  }
}
