package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The `kinds.txt` of an integer lists case as the registration calls a component would make: each
/// element kind, part kind and group of settings in the order written, with its members, features,
/// record fields and the presentation facts of each member.
public final class IntegerListsKinds {
  /// What a declaration registers as.
  public enum Role {
    /// An element kind.
    KIND,
    /// A part kind.
    PART,
    /// A group of settings.
    GROUP
  }

  /// One element kind, part kind or group of settings.
  ///
  /// @param role what it registers as
  /// @param name its name
  /// @param members its members, in the order written
  /// @param features its features, in the order written
  /// @param presentation the facts of each member that has any
  public record Declaration(
      Role role,
      String name,
      List<Member> members,
      List<Member> features,
      MemberPresentation.Kind presentation) {
    /// The element kind a component registers, whose lowerer gives no form.
    public ElementKind elementKind() {
      return new ElementKind(new Name(name), members, features, List.of(), _ -> List.of())
          .withPresentation(presentation);
    }

    /// The part kind a component registers, whose lowerer gives no form.
    public PartKind partKind() {
      return new PartKind(new Name(name), members, _ -> Map.of()).withPresentation(presentation);
    }

    /// The group of settings a component registers.
    public SettingsDeclaration group() {
      return new SettingsDeclaration(new Name(name), members).withPresentation(presentation);
    }
  }

  private IntegerListsKinds() {}

  /// The declarations of a case's `kinds.txt`, in the order written.
  public static List<Declaration> read(Path directory) throws IOException {
    var declarations = new ArrayList<Declaration>();
    Open open = null;
    for (String line : Files.readAllLines(directory.resolve("kinds.txt"), StandardCharsets.UTF_8)) {
      List<String> words = List.of(line.split(" ", -1));
      switch (words.getFirst()) {
        case "kind", "part", "group" -> {
          if (open != null) declarations.add(open.close());
          open = new Open(Role.valueOf(words.getFirst().toUpperCase(Locale.ROOT)), words);
        }
        case "member" -> Objects.requireNonNull(open, line).members.add(new Written(words));
        case "feature" -> Objects.requireNonNull(open, line).features.add(new Written(words));
        case "field" -> Objects.requireNonNull(open, line).field(words);
        default -> throw new AssertionError(line);
      }
    }
    if (open != null) declarations.add(open.close());
    return declarations;
  }

  /// Registers each declaration in a recorder for the component `fixture`, in the order written,
  /// and ends its registration.
  static Recorder register(List<Declaration> declarations) {
    var recorder = new Recorder("fixture");
    for (Declaration declaration : declarations) {
      switch (declaration.role()) {
        case KIND -> recorder.elementKind(declaration.elementKind());
        case PART -> recorder.partKind(declaration.partKind());
        case GROUP -> recorder.settings(declaration.group());
      }
    }
    recorder.close();
    return recorder;
  }

  /// A declaration whose lines are still being read.
  private static final class Open {
    final Role role;
    final String name;
    final List<Written> members = new ArrayList<>();
    final List<Written> features = new ArrayList<>();

    Open(Role role, List<String> words) {
      this.role = role;
      this.name = words.get(1);
    }

    /// Adds `field <member> <name> <type> <presence>` to the records member it names.
    void field(List<String> words) {
      members.stream()
          .filter(member -> member.name.equals(words.get(1)))
          .findFirst()
          .orElseThrow()
          .fields
          .add(new Written(words.subList(1, words.size())));
    }

    Declaration close() {
      var presented = new ArrayList<MemberPresentation.Declaration>();
      for (Written member : members) {
        member
            .facts()
            .ifPresent(facts ->
                presented.add(
                    new MemberPresentation.Declaration(member.member(), facts, List.of())));
      }

      return new Declaration(
          role,
          name,
          members.stream().map(Written::member).toList(),
          features.stream().map(Written::member).toList(),
          new MemberPresentation.Kind(presented, List.of()));
    }
  }

  /// A `member`, `feature` or `field` line: `<word> <name> <type> <presence> [<fact> <value>]...`.
  private static final class Written {
    final String name;
    final Member.Type type;
    final boolean optional;
    final List<String> facts;
    final List<Written> fields = new ArrayList<>();

    Written(List<String> words) {
      this.name = words.get(1);
      this.type = Member.Type.valueOf(words.get(2));
      this.optional = words.get(3).equals("optional");
      this.facts = words.subList(4, words.size());
    }

    Member member() {
      var member =
          new Member(
              new Name(name),
              type,
              Member.Presence.REQUIRED,
              List.of(),
              fields.stream().map(Written::member).toList());
      return optional ? Member.optional(member) : member;
    }

    /// The presentation facts the line gives, none when it gives no fact.
    Optional<MemberPresentation> facts() {
      if (facts.isEmpty()) return Optional.empty();

      var builder = MemberPresentation.builder();
      for (int i = 0; i < facts.size(); i += 2) {
        String value = facts.get(i + 1);
        switch (facts.get(i)) {
          case "minimum" -> {
            if (value.contains("/")) builder.minimum(fraction(value));
            else builder.minimum(Long.parseLong(value));
          }
          case "maximum" -> {
            if (value.contains("/")) builder.maximum(fraction(value));
            else builder.maximum(Long.parseLong(value));
          }
          case "unit" -> builder.unit(value);
          case "singular" -> builder.singular(value);
          case "default" -> builder.defaultValue(Long.parseLong(value));
          case "coordinate" ->
              builder.coordinate(
                  MemberPresentation.Coordinate.valueOf(value.toUpperCase(Locale.ROOT)));
          case "inherits" -> builder.inherits(new Name(value));
          default -> throw new AssertionError(String.join(" ", facts));
        }
      }
      return Optional.of(builder.build());
    }

    private static Rational fraction(String value) {
      int slash = value.indexOf('/');
      return new Rational(
          Long.parseLong(value.substring(0, slash)), Long.parseLong(value.substring(slash + 1)));
    }
  }
}
