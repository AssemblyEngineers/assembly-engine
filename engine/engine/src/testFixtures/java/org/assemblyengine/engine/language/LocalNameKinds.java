package org.assemblyengine.engine.language;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;

/// What a `kinds.txt` of the local names fixtures declares, as the extension API declares it.
///
/// @param kinds the members of each element kind, by name
/// @param features the features of each element kind that declares any, by name
/// @param groups the settings of each group, by name
public record LocalNameKinds(
    Map<String, List<Member>> kinds,
    Map<String, List<Member>> features,
    Map<String, List<Member>> groups) {

  /// The lines of one kind or group, members and features in the order written, and the field lines
  /// of each records member.
  private record Lines(
      Map<String, List<String>> members,
      Map<String, List<List<String>>> fields,
      List<List<String>> features) {
    private Lines() {
      this(new LinkedHashMap<>(), new LinkedHashMap<>(), new ArrayList<>());
    }
  }

  /// Reads one `kinds.txt`.
  public static LocalNameKinds read(Path file) throws IOException {
    var kinds = new LinkedHashMap<String, Lines>();
    var groups = new LinkedHashMap<String, Lines>();
    Lines current = null;

    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      List<String> words = List.of(line.split(" ", -1));
      switch (words.getFirst()) {
        case "kind", "group" -> {
          current = new Lines();
          (words.getFirst().equals("kind") ? kinds : groups).put(words.get(1), current);
        }
        case "member" ->
            Objects.requireNonNull(current)
                .members()
                .put(words.get(1), words.subList(1, words.size()));
        case "field" ->
            Objects.requireNonNull(current)
                .fields()
                .computeIfAbsent(words.get(1), _ -> new ArrayList<>())
                .add(words.subList(2, words.size()));
        case "feature" ->
            Objects.requireNonNull(current).features().add(words.subList(1, words.size()));
        default -> throw new AssertionError(line);
      }
    }

    var features = new LinkedHashMap<String, List<Member>>();
    kinds.forEach((name, lines) -> {
      if (!lines.features().isEmpty()) {
        features.put(
            name, lines.features().stream().map(words -> member(words, List.of())).toList());
      }
    });
    return new LocalNameKinds(members(kinds), features, members(groups));
  }

  private static Map<String, List<Member>> members(Map<String, Lines> declarations) {
    var members = new LinkedHashMap<String, List<Member>>();
    declarations.forEach((name, lines) ->
        members.put(
            name,
            lines.members().values().stream()
                .map(words -> member(words, lines.fields().getOrDefault(words.get(0), List.of())))
                .toList()));
    return members;
  }

  /// A member or a field from `name type presence`, followed by the words of a choice or the use
  /// and scope of a name.
  private static Member member(List<String> words, List<List<String>> fields) {
    var name = new Name(words.get(0));
    Member member =
        switch (words.get(1)) {
          case "NAME" -> local(name, words.get(3), new Name(words.get(4)));
          case "CHOICE" ->
              Member.choice(name, words.subList(3, words.size()).toArray(String[]::new));
          case "RECORDS" ->
              Member.records(
                  name,
                  fields.stream().map(field -> member(field, List.of())).toArray(Member[]::new));
          default -> new Member(name, Member.Type.valueOf(words.get(1)));
        };
    return words.get(2).equals("optional") ? Member.optional(member) : member;
  }

  private static Member local(Name name, String use, Name scope) {
    return switch (use) {
      case "defines" -> Member.definesName(name, scope);
      case "refers" -> Member.refersToName(name, scope);
      case "open" -> Member.openName(name, scope);
      default -> throw new AssertionError(use);
    };
  }
}
