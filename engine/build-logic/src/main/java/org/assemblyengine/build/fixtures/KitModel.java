package org.assemblyengine.build.fixtures;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/// The kit a file with no finding reads as, laid out as `kit.schema.json` has it.
final class KitModel {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> BANDS = List.of("flat", "gentle", "diagonal", "steep");

  private final int[] text;
  private final Map<String, String> paints = new HashMap<>();
  private final ObjectNode kit = JSON.createObjectNode();

  private KitModel(int[] text) {
    this.text = text;
  }

  /// Reads a file that [KitReference] finds nothing wrong with.
  static ObjectNode of(Language.Source source) {
    var model = new KitModel(source.text());
    List<KitReference.Entry> entries = KitReference.entries(source);
    model.kit(
        entries.stream().filter(entry -> entry.type().equals("kit")).findFirst().orElseThrow());

    ArrayNode braces = model.kit.putArray("braces");
    ArrayNode sections = model.kit.putArray("sections");
    ArrayNode parts = model.kit.putArray("parts");
    for (KitReference.Entry entry : entries) {
      switch (entry.type()) {
        case "brace" -> model.brace(entry, braces.addObject());
        case "section" -> model.section(entry, sections.addObject());
        case "part" -> model.part(entry, parts.addObject());
        default -> {}
      }
    }
    return model.kit;
  }

  private void kit(KitReference.Entry entry) {
    kit.put("name", entry.name());
    kit.put("version", Long.parseLong(spelling(value(entry.record(), "version"))));
    if (kit.path("version").asLong() == 2) {
      ArrayNode surfaces = kit.putArray("surfaces");
      for (Ebnf.Symbol member : ShapeSyntax.members(value(entry.record(), "surfaces"))) {
        ObjectNode surface = surfaces.addObject().put("name", spelling(member.first("Name")));
        ArrayNode variants = surface.putArray("variants");
        for (Ebnf.Symbol item : ShapeSyntax.items(ShapeSyntax.value(member))) {
          ObjectNode variant = variants.addObject();
          block(value(item, "block"), variant.putObject("block"));
          variant.put(
              "height", NumberSyntax.value(spelling(value(item, "height"))).orElseThrow().text());
        }
      }
    }

    ArrayNode roles = kit.putArray("roles");
    for (Ebnf.Symbol member : ShapeSyntax.members(value(entry.record(), "roles"))) {
      ObjectNode role = roles.addObject().put("name", spelling(member.first("Name")));
      block(ShapeSyntax.value(member), role.putObject("block"));
    }

    ArrayNode legend = kit.putArray("legend");
    for (Ebnf.Symbol member : ShapeSyntax.members(value(entry.record(), "legend"))) {
      String letter = spelling(member.first("Name"));
      String paint = spelling(ShapeSyntax.value(member));
      paints.put(letter, paint);
      legend.addObject().put("letter", letter).put("paint", paint);
    }
  }

  private void brace(KitReference.Entry entry, ObjectNode brace) {
    brace.put("name", entry.name());
    BANDS.forEach(band -> block(value(entry.record(), band), brace.putObject(band)));
  }

  private void section(KitReference.Entry entry, ObjectNode section) {
    section.put("name", entry.name());
    section.put("bay", Long.parseLong(spelling(value(entry.record(), "bay"))));
    numbers(value(entry.record(), "at"), section.putArray("at"));

    List<String> rows =
        ShapeSyntax.items(value(entry.record(), "rows")).stream()
            .map(item -> KitReference.string(text, item.first("scalar").first("String")))
            .toList();
    section.put("width", rows.getFirst().length());
    section.put("height", rows.size());
    ArrayNode cells = section.putArray("cells");
    for (String row : rows) {
      ArrayNode line = cells.addArray();
      // An empty cell has no paint, which the array holds as null.
      row.chars().forEach(letter -> line.add(paints.get(Character.toString(letter))));
    }
  }

  private void part(KitReference.Entry entry, ObjectNode part) {
    part.put("name", entry.name());
    ArrayNode cells = part.putArray("cells");
    for (Ebnf.Symbol item : ShapeSyntax.items(value(entry.record(), "cells"))) {
      ObjectNode cell = cells.addObject();
      numbers(value(item, "at"), cell.putArray("at"));
      cell.put("role", spelling(value(item, "role")));
    }

    ShapeSyntax.members(entry.record()).stream()
        .filter(member -> spelling(member.first("Name")).equals("else"))
        .forEach(member -> part.put("else", spelling(ShapeSyntax.value(member))));
  }

  private void block(Ebnf.Symbol value, ObjectNode block) {
    Matcher written = KitReference.BLOCK.matcher(KitReference.string(text, value));
    if (!written.matches()) {
      throw new IllegalArgumentException("not a block string: " + spelling(value));
    }
    block.put("id", written.group(1));
    ObjectNode properties = block.putObject("properties");
    KitReference.properties(written).forEach(properties::put);
  }

  private void numbers(Ebnf.Symbol list, ArrayNode numbers) {
    ShapeSyntax.items(list).forEach(item -> numbers.add(Long.parseLong(spelling(item))));
  }

  private Ebnf.Symbol value(Ebnf.Symbol record, String key) {
    return ShapeSyntax.members(record).stream()
        .filter(member -> spelling(member.first("Name")).equals(key))
        .map(ShapeSyntax::value)
        .findFirst()
        .orElseThrow();
  }

  private String spelling(Ebnf.Symbol symbol) {
    return Language.spelling(text, symbol);
  }
}
