package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.build.findings.Finding;

/// The declarations a session case of the `ae serve` fixtures is bound against, read from its
/// `kinds.txt`: the components the site uses, the element kinds and groups of settings each
/// registers, and the members of each with their fields. The kernel's `cells` element is declared
/// here too, with the types the contract gives its members, and so is the presentation the kernel
/// gives those members and a part's `on` and `slot`.
final class ServeKinds {
  static final String KERNEL = "kernel";
  static final Set<String> TYPES =
      Set.of(
          "BOX",
          "INTEGER",
          "RESOURCE_ID",
          "ELEMENT",
          "DATA_FILE",
          "POSITIONS",
          "CHOICE",
          "RECORDS",
          "ELEMENTS",
          "NUMBER",
          "SLOT");

  /// A field of a records member: its name, type, presence and, for a choice, its words.
  record Field(String name, String type, boolean required, List<String> words) {}

  /// A member of a kind or a group: its name, type, whether it is required, and its words and
  /// fields, each empty when the type has none.
  record Member(
      String name, String type, boolean required, List<String> words, List<Field> fields) {}

  /// The declaration that owns the members, including the kernel's cells element.
  enum Owner {
    ELEMENT,
    PART,
    SETTINGS,
    CELLS
  }

  /// An element kind or a group of settings of a component, with its members in the order declared.
  record Declaration(String component, String name, Owner owner, List<Member> members) {}

  /// The label and description the kernel gives one of its declarations or choice words.
  record Text(String label, String description) {}

  /// A choice word with the kernel's text for it.
  record Choice(String word, Text text) {}

  /// The kernel's presentation of one of its declarations: its text and, for a choice, its words.
  record Presentation(Text text, List<Choice> choices) {}

  /// What a `kinds.txt` declares, and its problems.
  record Declared(List<Declaration> kinds, List<Declaration> groups, List<Finding> problems) {
    Optional<Declaration> kind(String name) {
      if (name.equals("cells")) {
        return Optional.of(CELLS);
      }
      return kinds.stream().filter(k -> k.name().equals(name)).findFirst();
    }

    Optional<Declaration> group(String name) {
      return groups.stream().filter(g -> g.name().equals(name)).findFirst();
    }
  }

  // The kernel's `cells` element as a form sees it.
  static final Declaration CELLS =
      new Declaration(
          KERNEL,
          "cells",
          Owner.CELLS,
          List.of(
              new Member("box", "BOX", true, List.of(), List.of()),
              new Member("block", "RESOURCE_ID", true, List.of(), List.of()),
              new Member("adopt", "CHOICE", false, List.of("in_place"), List.of()),
              new Member("properties", "PROPERTIES", false, List.of(), List.of())));

  /// The presentation the kernel supplies for a member of `cells` or for a part's `on` and `slot`,
  /// empty for a member an extension declares.
  static Optional<Presentation> kernelPresentation(Declaration kind, String member) {
    if (kind.owner() == Owner.CELLS) {
      return switch (member) {
        case "box" -> plain("Box", "Inclusive corners of the volume to fill.");
        case "block" -> plain("Block", "Block that fills the volume.");
        case "properties" ->
            plain(
                "Properties",
                "Block state, such as which way a door faces. A property left out keeps the"
                    + " block's default.");
        case "adopt" ->
            Optional.of(
                new Presentation(
                    new Text(
                        "Adoption",
                        "Whether to take ownership of matching blocks already in place."),
                    List.of(
                        new Choice(
                            "in_place",
                            new Text(
                                "In place", "Adopt matching blocks without replacing them.")))));
        default -> Optional.empty();
      };
    }
    if (kind.owner() != Owner.PART) return Optional.empty();

    return switch (member) {
      case "on" -> plain("Host element", "Element whose sweep carries this part.");
      case "slot" -> plain("Slot", "Slot on the host sweep where this part is placed.");
      default -> Optional.empty();
    };
  }

  private static Optional<Presentation> plain(String label, String description) {
    return Optional.of(new Presentation(new Text(label, description), List.of()));
  }

  private ServeKinds() {}

  /// Reads `kinds.txt`, one declaration to a line with fields separated by single spaces.
  static Declared read(String path, List<String> lines) {
    var reading = new Reading(path);
    for (int i = 0; i < lines.size(); i++) {
      reading.line(i + 1, lines.get(i));
    }
    reading.close();
    return new Declared(
        List.copyOf(reading.kinds), List.copyOf(reading.groups), List.copyOf(reading.problems));
  }

  private static final class Reading {
    private final String path;
    private final List<Declaration> kinds = new ArrayList<>();
    private final List<Declaration> groups = new ArrayList<>();
    private final List<Finding> problems = new ArrayList<>();
    private String component;
    private String owner;
    private Owner ownerType = Owner.ELEMENT;
    private List<Member> members = new ArrayList<>();
    private Member records;
    private List<Field> fields = new ArrayList<>();

    Reading(String path) {
      this.path = path;
    }

    void line(int number, String line) {
      String[] parts = line.split(" ", -1);
      switch (parts[0]) {
        case "component" -> component(number, parts);
        case "kind" -> owner(number, parts, Owner.ELEMENT);
        case "part" -> owner(number, parts, Owner.PART);
        case "group" -> owner(number, parts, Owner.SETTINGS);
        case "member" -> member(number, parts);
        case "field" -> field(number, parts);
        default ->
            problems.add(
                new Finding(
                    path, number, "is not a component, kind, part, group, member or field line"));
      }
    }

    private void component(int number, String[] parts) {
      if (parts.length != 2 || parts[1].isEmpty()) {
        problems.add(new Finding(path, number, "a component line is `component <id>`"));
        return;
      }
      close();
      component = parts[1];
      owner = null;
    }

    private void owner(int number, String[] parts, Owner type) {
      if (parts.length != 2 || component == null || !parts[1].matches("[a-z][a-z0-9_]*")) {
        problems.add(
            new Finding(
                path,
                number,
                "a kind, part or group line is `" + parts[0] + " <name>` after a component"));
        return;
      }
      close();
      owner = parts[1];
      ownerType = type;
    }

    private void member(int number, String[] parts) {
      if (parts.length < 4
          || owner == null
          || !TYPES.contains(parts[2])
          || !Set.of("required", "optional").contains(parts[3])) {
        problems.add(
            new Finding(
                path,
                number,
                "a member line is `member <name> <TYPE> <required|optional> [<word>...]` after a kind or a group"));
        return;
      }
      closeRecords();
      List<String> words = List.of(parts).subList(4, parts.length);
      if (!words.isEmpty() != parts[2].equals("CHOICE")) {
        problems.add(new Finding(path, number, "a member has words exactly when it is a CHOICE"));
        return;
      }

      var member =
          new Member(
              parts[1], parts[2], parts[3].equals("required"), List.copyOf(words), List.of());
      if (parts[2].equals("RECORDS")) {
        records = member;
      } else {
        members.add(member);
      }
    }

    private void field(int number, String[] parts) {
      if (parts.length < 3
          || records == null
          || !TYPES.contains(parts[2])
          || Set.of("RECORDS", "BOX", "POSITIONS", "ELEMENTS").contains(parts[2])) {
        problems.add(
            new Finding(
                path,
                number,
                "a field line is `field <name> <TYPE> [<word>...]` after a RECORDS member, of a scalar type"));
        return;
      }
      List<String> words = List.of(parts).subList(3, parts.length);
      if (!words.isEmpty() != parts[2].equals("CHOICE")) {
        problems.add(new Finding(path, number, "a field has words exactly when it is a CHOICE"));
        return;
      }
      fields.add(new Field(parts[1], parts[2], true, List.copyOf(words)));
    }

    private void closeRecords() {
      if (records != null) {
        members.add(
            new Member(
                records.name(),
                records.type(),
                records.required(),
                records.words(),
                List.copyOf(fields)));
        records = null;
        fields = new ArrayList<>();
      }
    }

    void close() {
      closeRecords();
      if (owner != null) {
        if (ownerType == Owner.PART) {
          members.add(new Member("on", "ELEMENT", true, List.of(), List.of()));
          members.add(new Member("slot", "SLOT", true, List.of(), List.of()));
        }
        (ownerType == Owner.SETTINGS ? groups : kinds)
            .add(new Declaration(component, owner, ownerType, List.copyOf(members)));
      }
      owner = null;
      members = new ArrayList<>();
    }
  }
}
