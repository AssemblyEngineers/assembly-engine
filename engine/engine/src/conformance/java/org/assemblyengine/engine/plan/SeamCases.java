package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Reads the cases of the seam terminals fixtures: the extension elements of a site with the seam
/// conditions of each element's kind, the forms each element's lowerer returned, the roles an
/// element's `owns` block lists, the site's bounds, the contents cells hold, and what the contract
/// makes of them.
final class SeamCases {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "seam-terminals");

  private SeamCases() {}

  /// One seam condition of a kind: the element kinds and the block ids that meet it.
  ///
  /// @param kinds the element kinds, empty for `-`
  /// @param blocks the block ids, empty for `-`
  record Condition(List<String> kinds, List<String> blocks) {}

  /// An extension element of a case.
  ///
  /// @param name the element's name
  /// @param kind the element kind
  /// @param conditions the seam conditions of the kind, none when it has none
  /// @param held whether the case holds the element out of the plan by `AE5001`
  /// @param path the design file of the element
  /// @param line the line of its name
  /// @param column the column of its name
  record Element(
      String name,
      String kind,
      List<Condition> conditions,
      boolean held,
      String path,
      int line,
      int column) {}

  /// A part of a sweep's profile.
  ///
  /// @param across how far to the right of the path
  /// @param up how far above it
  /// @param role the role of its part
  record Section(long across, long up, String role) {}

  /// A form a lowerer returned, as far as the model states one.
  sealed interface Form permits Solid, Cells, Sweep, Terminal {}

  /// The cells of a box, of a role.
  record Solid(Position min, Position max, String role) implements Form {}

  /// Some cells, of a role.
  record Cells(List<Position> cells, String role) implements Form {}

  /// A profile along a path of positions.
  record Sweep(List<Position> path, List<Section> profile) implements Form {}

  /// A seam of the element at a cell, facing a side.
  record Terminal(Position at, Side facing) implements Form {}

  /// What the contract makes of one element.
  ///
  /// @param name the element's name
  /// @param sets how many cells it sets, once the roles its `owns` block does not list are dropped
  /// @param finding `-`, or the code and cause of its finding of `AE3003`, `AE4170` or `AE4172`
  /// @param tested the seam cells the plan tests, none for `-`
  record Expected(String name, int sets, String finding, List<Position> tested) {}

  /// One case.
  ///
  /// @param name the case's name
  /// @param elements the elements, in ascending order of name
  /// @param forms the forms of each element, in the order the lowerer returned them
  /// @param contents the block each listed cell holds
  /// @param owns the roles the `owns` block of an element lists, for each element that has one
  /// @param bounds the site's bounds, when the case states them
  /// @param blocking whether the plan blocks
  /// @param expected what the contract makes of each element, in the order of the elements
  /// @param findings the lines of `findings.txt`
  record Case(
      String name,
      List<Element> elements,
      Map<String, List<Form>> forms,
      Map<Position, String> contents,
      Map<String, Set<String>> owns,
      Optional<Box> bounds,
      boolean blocking,
      List<Expected> expected,
      List<String> findings) {}

  /// Every case of the fixture directory, in the order of their names.
  static List<Case> all() throws IOException {
    List<Path> directories;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      directories = entries.filter(Files::isDirectory).sorted().toList();
    }

    var cases = new ArrayList<Case>();
    for (Path directory : directories) {
      cases.add(read(directory));
    }

    return cases;
  }

  private static Case read(Path directory) throws IOException {
    var elements = new ArrayList<Element>();
    for (String line : lines(directory.resolve("elements.txt"))) {
      String[] f = line.split("\\|", -1);
      String[] place = f[4].split(":", -1);
      elements.add(
          new Element(
              f[0],
              f[1],
              conditions(f[2]),
              f[3].equals("AE5001"),
              place[0],
              Integer.parseInt(place[1]),
              Integer.parseInt(place[2])));
    }

    var forms = new LinkedHashMap<String, List<Form>>();
    for (String line : lines(directory.resolve("forms.txt"))) {
      String[] f = line.split("\\|", -1);
      forms.computeIfAbsent(f[0], _ -> new ArrayList<>()).add(form(f));
    }

    var contents = new TreeMap<Position, String>();
    for (String line : lines(directory.resolve("contents.txt"))) {
      String[] f = line.split("\\|", -1);
      contents.put(position(f[0]), f[1]);
    }

    var owns = new TreeMap<String, Set<String>>();
    for (String line : lines(directory.resolve("owns.txt"))) {
      String[] f = line.split("\\|", -1);
      owns.put(f[0], new TreeSet<>(List.of(f[1].split(",", -1))));
    }

    Optional<Box> bounds = Optional.empty();
    List<String> stated = lines(directory.resolve("bounds.txt"));
    if (!stated.isEmpty()) {
      String[] f = stated.getFirst().split("\\|", -1);
      bounds = Optional.of(new Box(position(f[0]), position(f[1])));
    }

    List<String> expected = lines(directory.resolve("expected.txt"));
    var each = new ArrayList<Expected>();
    for (String line : expected.subList(1, expected.size())) {
      String[] f = line.split("\\|", -1);
      var tested = new ArrayList<Position>();
      if (!f[3].equals("-")) {
        for (String at : f[3].split(";", -1)) {
          tested.add(position(at));
        }
      }
      each.add(new Expected(f[0], Integer.parseInt(f[1]), f[2], tested));
    }

    return new Case(
        directory.getFileName().toString(),
        elements,
        forms,
        contents,
        owns,
        bounds,
        expected.getFirst().equals("blocking: true"),
        each,
        lines(directory.resolve("findings.txt")));
  }

  private static List<Condition> conditions(String text) {
    var conditions = new ArrayList<Condition>();
    if (text.equals("-")) {
      return conditions;
    }

    for (String each : text.split("\\+", -1)) {
      String[] f = each.split("/", -1);
      conditions.add(new Condition(names(f[0]), names(f[1])));
    }

    return conditions;
  }

  private static List<String> names(String text) {
    return text.equals("-") ? List.of() : List.of(text.split(",", -1));
  }

  private static Form form(String[] f) {
    return switch (f[1]) {
      case "solid" -> new Solid(position(f[2]), position(f[3]), f.length > 4 ? f[4] : "main");
      case "cells" -> {
        var cells = new ArrayList<Position>();
        for (String at : f[2].split(";", -1)) {
          cells.add(position(at));
        }
        yield new Cells(cells, f.length > 3 ? f[3] : "main");
      }
      case "sweep" -> sweep(f);
      case "terminal" -> new Terminal(position(f[2]), Side.valueOf(f[3].toUpperCase(Locale.ROOT)));
      default -> throw new IllegalArgumentException("a form is not " + f[1]);
    };
  }

  private static Sweep sweep(String[] f) {
    var path = new ArrayList<Position>();
    for (String at : f[2].split(";", -1)) {
      path.add(position(at));
    }

    var profile = new ArrayList<Section>();
    if (!f[3].equals("-")) {
      for (String section : f[3].split(";", -1)) {
        String[] s = section.split(",", -1);
        profile.add(
            new Section(Long.parseLong(s[0]), Long.parseLong(s[1]), s.length > 2 ? s[2] : "main"));
      }
    }

    return new Sweep(path, profile);
  }

  private static Position position(String text) {
    String[] f = text.split(",", -1);
    return new Position(Long.parseLong(f[0]), Long.parseLong(f[1]), Long.parseLong(f[2]));
  }

  private static List<String> lines(Path file) throws IOException {
    if (!Files.exists(file)) {
      return List.of();
    }

    return Files.readAllLines(file, StandardCharsets.UTF_8);
  }
}
