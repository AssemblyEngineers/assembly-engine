package org.assemblyengine.engine.plan;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Nbt;
import org.assemblyengine.sync.protocol.Position;

/// Reads the cases of the built elements fixtures: the model of a plan or the model of the live
/// records of an index with the receipts that wrote them, and what the contract makes of it.
public final class BuiltCases {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "built-elements");

  private BuiltCases() {}

  /// An element of a plan case.
  ///
  /// @param name the element's name
  /// @param kind `cells`, `extension` or `cells_without_base`
  /// @param adopts whether the element adopts its cells in place
  /// @param rules whether its kind registers a rule
  /// @param contributors whether its kind registers a report contributor
  /// @param finding `-` or the code of the finding that holds the element out of the plan
  /// @param path the design file of the element
  /// @param line the line of its name
  /// @param column the column of its name
  public record Element(
      String name,
      String kind,
      boolean adopts,
      boolean rules,
      boolean contributors,
      String finding,
      String path,
      int line,
      int column) {}

  /// A group of cells an element sets.
  ///
  /// @param element the element that sets them
  /// @param count how many cells the group has
  /// @param planned the content the design plans at each
  /// @param found the content the stored snapshot holds at each
  /// @param owner `-` or the name of the element that wins them
  public record Group(String element, int count, Content planned, Content found, String owner) {}

  /// A receipt of a drift case.
  ///
  /// @param id the receipt's id
  /// @param indexOnly whether the receipt sent no request
  /// @param cells the positions of the cells of its request
  /// @param done whether the receipt is `done`, otherwise it `failed`
  public record Receipt(String id, boolean indexOnly, List<Position> cells, boolean done) {}

  /// A live record of a drift case.
  ///
  /// @param element the record's element
  /// @param at the record's cell
  /// @param since the receipt the record's content came from
  /// @param expected the content its receipt left at the cell
  /// @param found the content the snapshot holds at the cell
  public record Live(String element, Position at, String since, Content expected, Content found) {}

  /// One case.
  ///
  /// @param name the case's name
  /// @param elements the elements of a plan case
  /// @param groups the cells of a plan case
  /// @param masks the masks, by scope and then block
  /// @param otherDimension whether the stored snapshot is of another dimension than the site's
  /// @param index the names of the elements the index holds live records of
  /// @param receipts the receipts of a drift case
  /// @param records the live records of a drift case (see [Live])
  /// @param expected the lines of `expected.txt`, by name
  /// @param findings the lines of `findings.txt`
  public record Case(
      String name,
      List<Element> elements,
      List<Group> groups,
      Map<String, Map<String, Mask>> masks,
      boolean otherDimension,
      List<String> index,
      List<Receipt> receipts,
      List<Live> records,
      Map<String, String> expected,
      List<String> findings) {}

  /// Every case of the fixture directory, in the order of their names.
  public static List<Case> all() throws IOException {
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
      String[] place = f[6].split(":", -1);
      elements.add(
          new Element(
              f[0],
              f[1],
              f[2].equals("in_place"),
              f[3].equals("yes"),
              f[4].equals("yes"),
              f[5],
              place[0],
              Integer.parseInt(place[1]),
              Integer.parseInt(place[2])));
    }

    var groups = new ArrayList<Group>();
    for (String line : lines(directory.resolve("cells.txt"))) {
      String[] f = line.split("\\|", -1);
      groups.add(new Group(f[0], Integer.parseInt(f[1]), content(f[2]), content(f[3]), f[4]));
    }

    var receipts = new ArrayList<Receipt>();
    for (String line : lines(directory.resolve("receipts.txt"))) {
      String[] f = line.split("\\|", -1);
      var cells = new ArrayList<Position>();
      if (!f[2].equals("-")) {
        for (String at : f[2].split(";", -1)) {
          cells.add(position(at));
        }
      }
      receipts.add(new Receipt(f[0], f[1].equals("index-only"), cells, f[3].equals("done")));
    }

    var records = new ArrayList<Live>();
    for (String line : lines(directory.resolve("records.txt"))) {
      String[] f = line.split("\\|", -1);
      records.add(new Live(f[0], position(f[1]), f[2], content(f[3]), content(f[4])));
    }

    var expected = new LinkedHashMap<String, String>();
    for (String line : lines(directory.resolve("expected.txt"))) {
      int colon = line.indexOf(": ");
      expected.put(line.substring(0, colon), line.substring(colon + 2));
    }

    return new Case(
        directory.getFileName().toString(),
        elements,
        groups,
        masks(directory.resolve("masks.txt")),
        Files.exists(directory.resolve("dimension.txt")),
        lines(directory.resolve("index.txt")),
        receipts,
        records,
        expected,
        lines(directory.resolve("findings.txt")));
  }

  private static Map<String, Map<String, Mask>> masks(Path file) throws IOException {
    var masks = new TreeMap<String, Map<String, Mask>>();
    for (String line : lines(file)) {
      String[] f = line.split("\\|", -1);
      var fields = new ArrayList<List<String>>();
      for (String name : list(f[3])) {
        fields.add(List.of(name));
      }

      masks
          .computeIfAbsent(f[0], _ -> new TreeMap<>())
          .put(f[1], new Mask(list(f[2]), fields, list(f[4])));
    }

    return masks;
  }

  private static List<String> list(String text) {
    return text.equals("-") ? List.of() : List.of(text.split(",", -1));
  }

  private static List<String> lines(Path file) throws IOException {
    if (!Files.exists(file)) {
      return List.of();
    }

    return Files.readAllLines(file, StandardCharsets.UTF_8);
  }

  private static Position position(String text) {
    String[] f = text.split(",", -1);
    return new Position(Long.parseLong(f[0]), Long.parseLong(f[1]), Long.parseLong(f[2]));
  }

  /// A content as the fixtures write it: a block id, its properties in brackets and its payload in
  /// braces when it has any, where a payload is a list of string tags.
  static Content content(String text) {
    int brace = text.indexOf('{');
    String head = brace < 0 ? text : text.substring(0, brace);
    int bracket = head.indexOf('[');
    String block = bracket < 0 ? head : head.substring(0, bracket);
    var properties = new LinkedHashMap<String, String>();
    if (bracket >= 0) {
      for (String pair : head.substring(bracket + 1, head.length() - 1).split(",", -1)) {
        String[] f = pair.split("=", 2);
        properties.put(f[0], f[1]);
      }
    }

    if (brace < 0) {
      return new Content.Plain(block, properties);
    }

    var tags = new TreeMap<String, Nbt.Tag>();
    String body = text.substring(brace + 1, text.length() - 1);
    if (!body.isEmpty()) {
      for (String pair : body.split(",", -1)) {
        String[] f = pair.split("=", 2);
        tags.put(f[0], new Nbt.Raw(8, "\0" + (char) f[1].length() + f[1]));
      }
    }

    return new Content.WithPayload(block, properties, Nbt.encode(new Nbt.Compound(tags)));
  }
}
