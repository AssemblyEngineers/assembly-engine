package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The cases of the settings fixtures as the conformance tests read them: the components and groups
/// of a case's `kinds.txt`, as the registry would be given them.
public final class SettingsCases {
  /// The settings cases in the generated fixture tree.
  public static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "settings");

  private SettingsCases() {}

  /// Who uses a component: the site and the site's libraries, only a library, or no file.
  public enum Usage {
    /// Both the site's `uses` and the library's `uses` list it.
    SITE,
    /// Only the library's `uses` lists it.
    LIBRARY,
    /// The lock holds it and nothing lists it.
    LOCKED
  }

  /// A setting of a group, or a field of one, as `kinds.txt` writes it.
  ///
  /// @param name the name
  /// @param type the `Member.Type` name
  /// @param optional whether the presence is `optional`
  /// @param words the words of a choice
  /// @param fields the fields of a setting of type `RECORDS`
  public record Setting(
      String name, String type, boolean optional, List<String> words, List<Setting> fields) {
    /// The member the API declares for it.
    public Member member() {
      var name = new Name(this.name);
      Member member =
          switch (type) {
            case "CHOICE" -> Member.choice(name, words.toArray(String[]::new));
            case "RECORDS" ->
                Member.records(name, fields.stream().map(Setting::member).toArray(Member[]::new));
            default -> new Member(name, Member.Type.valueOf(type));
          };

      return optional ? Member.optional(member) : member;
    }
  }

  /// A group a component made a `settings` call for.
  ///
  /// @param name the group's name
  /// @param settings its settings, in the order written
  public record Group(String name, List<Setting> settings) {
    /// The declaration the component registers.
    public SettingsDeclaration declaration() {
      return new SettingsDeclaration(
          new Name(name), settings.stream().map(Setting::member).toList());
    }
  }

  /// An element kind a component registers, which declares no member.
  ///
  /// @param name the kind's name
  /// @param empty whether its elements set no cell
  public record Kind(String name, boolean empty) {}

  /// A component of a case.
  ///
  /// @param id the component's id
  /// @param usage who uses it
  /// @param groups its `settings` calls, in order
  /// @param kinds its element kinds, in order
  public record Component(String id, Usage usage, List<Group> groups, List<Kind> kinds) {
    /// The last segment of the id, which names its roles.
    public String segment() {
      return id.substring(id.lastIndexOf('.') + 1);
    }
  }

  /// Every case directory, in name order.
  public static List<Path> all() throws IOException {
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      return entries.filter(Files::isDirectory).sorted().toList();
    }
  }

  /// The text of a file of a case.
  public static String text(Path directory, String file) throws IOException {
    return Files.readString(directory.resolve(file), StandardCharsets.UTF_8);
  }

  /// The lines of a file of a case, or none when it has none.
  public static List<String> lines(Path directory, String file) throws IOException {
    return Files.exists(directory.resolve(file))
        ? Files.readAllLines(directory.resolve(file), StandardCharsets.UTF_8)
        : List.of();
  }

  /// The components of a case's `kinds.txt`, in the order written.
  public static List<Component> components(Path directory) throws IOException {
    var components = new ArrayList<Component>();
    String id = "";
    Usage usage = Usage.SITE;
    var groups = new ArrayList<Group>();
    var kinds = new ArrayList<Kind>();
    var settings = new ArrayList<Setting>();
    String group = null;
    for (String line : lines(directory, "kinds.txt")) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "component" -> {
          if (group != null) {
            groups.add(new Group(group, List.copyOf(settings)));
            group = null;
          }
          if (!id.isEmpty()) {
            components.add(new Component(id, usage, List.copyOf(groups), List.copyOf(kinds)));
          }
          id = fields.get(1);
          usage =
              fields.size() > 2
                  ? Usage.valueOf(fields.get(2).toUpperCase(Locale.ROOT))
                  : Usage.SITE;
          groups = new ArrayList<>();
          kinds = new ArrayList<>();
          settings = new ArrayList<>();
        }
        case "group" -> {
          if (group != null) {
            groups.add(new Group(group, List.copyOf(settings)));
          }
          group = fields.get(1);
          settings = new ArrayList<>();
        }
        case "setting" -> settings.add(setting(fields, new ArrayList<>()));
        case "field" -> {
          Setting records = settings.removeLast();
          var held = new ArrayList<>(records.fields());
          held.add(setting(fields, new ArrayList<>()));
          settings.add(
              new Setting(
                  records.name(), records.type(), records.optional(), records.words(), held));
        }
        case "kind" -> kinds.add(new Kind(fields.get(1), fields.size() > 2));
        default -> throw new AssertionError(line);
      }
    }

    if (group != null) {
      groups.add(new Group(group, List.copyOf(settings)));
    }
    if (!id.isEmpty()) {
      components.add(new Component(id, usage, List.copyOf(groups), List.copyOf(kinds)));
    }

    return components;
  }

  private static Setting setting(List<String> fields, List<Setting> nested) {
    return new Setting(
        fields.get(1),
        fields.get(2),
        fields.get(3).equals("optional"),
        List.copyOf(fields.subList(4, fields.size())),
        nested);
  }
}
