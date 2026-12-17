package org.assemblyengine.lsp;

import org.assemblyengine.engine.editor.EditorQuery.HoverDoc;
import org.assemblyengine.engine.editor.EditorQuery.HoverSection;

/// Writes a hover's parts as Markdown or as plain text. The plain text carries the same content,
/// without fences or backticks, so a client that cannot render Markdown loses no information.
final class HoverMarkup {
  private HoverMarkup() {}

  /// The hover as the client's markup.
  static String render(HoverDoc doc, Initialize.Markup markup) {
    return markup == Initialize.Markup.MARKDOWN ? markdown(doc) : plain(doc);
  }

  /// Markdown: the signature as a code block, then prose, lists, the example and references.
  private static String markdown(HoverDoc doc) {
    var text = new StringBuilder();
    text.append("```ae\n").append(doc.title()).append("\n```");
    if (!doc.summary().isEmpty()) text.append("\n\n").append(doc.summary());
    doc.presentation().ifPresent(presentation -> text.append("\n\n").append(escape(presentation)));
    for (HoverSection section : doc.sections()) {
      text.append("\n\n").append(section.heading()).append(":\n");
      section.items().forEach(item -> text.append("\n- ").append(item));
    }
    doc.example()
        .ifPresent(
            example -> text.append("\n\nExample:\n\n```ae\n").append(example).append("\n```"));
    doc.notes().forEach(note -> text.append("\n\n_").append(note).append("_"));
    if (!doc.references().isEmpty()) {
      text.append("\n\nSee ")
          .append(String.join(", ", doc.references().stream().map(r -> "`" + r + "`").toList()))
          .append('.');
    }
    return text.toString();
  }

  /// Plain text: the same parts with the Markdown marks removed and the example indented.
  private static String plain(HoverDoc doc) {
    var text = new StringBuilder();
    text.append(doc.title());
    if (!doc.summary().isEmpty()) text.append("\n\n").append(strip(doc.summary()));
    doc.presentation().ifPresent(presentation -> text.append("\n\n").append(presentation));
    for (HoverSection section : doc.sections()) {
      text.append("\n\n").append(section.heading()).append(':');
      section.items().forEach(item -> text.append("\n- ").append(strip(item)));
    }
    doc.example()
        .ifPresent(example ->
            text.append("\n\nExample:\n").append("    ").append(example.replace("\n", "\n    ")));
    doc.notes().forEach(note -> text.append("\n\n").append(strip(note)));
    if (!doc.references().isEmpty()) {
      text.append("\n\nSee ").append(String.join(", ", doc.references())).append('.');
    }
    return text.toString();
  }

  /// Escapes CommonMark punctuation so a component's plain text stays plain.
  private static String escape(String value) {
    var text = new StringBuilder(value.length());
    for (int i = 0; i < value.length(); i++) {
      char character = value.charAt(i);
      if ("!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~".indexOf(character) >= 0) text.append('\\');
      text.append(character);
    }
    return text.toString();
  }

  private static String strip(String text) {
    return text.replace("`", "");
  }
}
