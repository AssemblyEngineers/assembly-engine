package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;

/// Immutable data returned by read-only editor queries. Offsets count Unicode code points.
public final class EditorQuery {
  private EditorQuery() {}

  /// A half-open range in one captured source.
  public record Range(String path, int start, int end) {}

  /// A completion's label, semantic category and detail.
  public record Completion(String label, CompletionKind kind, String detail) {}

  /// The language concept a completion names.
  public enum CompletionKind {
    BLOCK,
    MEMBER,
    ELEMENT,
    RESOURCE_ID,
    CHOICE,
    /// A name the element defines.
    LOCAL_NAME
  }

  /// What a rename of a name local to an element gives.
  public sealed interface Rename {
    /// The words to replace with the new name, in order of place.
    record Changes(List<Range> words) implements Rename {
      /// Copies the words.
      public Changes {
        words = List.copyOf(words);
      }
    }

    /// Why nothing is renamed, in one sentence.
    record Refused(String reason) implements Rename {}
  }

  /// Hover content and the token it describes.
  public record Hover(HoverDoc doc, Range range) {}

  /// What a hover says, in parts a client renders as Markdown or plain text.
  ///
  /// @param title a one-line signature of the construct, written as a design would write it
  /// @param summary what the construct does or what is wrong there
  /// @param sections lists under a heading, such as the members a kind takes
  /// @param example a short valid block, when one helps
  /// @param notes what the hover cannot say and why, such as a check that did not run
  /// @param references documentation, as paths relative to the repository root
  /// @param presentation plain author text, never interpreted as markup
  public record HoverDoc(
      String title,
      String summary,
      List<HoverSection> sections,
      Optional<String> example,
      List<String> notes,
      List<String> references,
      Optional<String> presentation) {
    /// Copies the lists.
    public HoverDoc {
      sections = List.copyOf(sections);
      notes = List.copyOf(notes);
      references = List.copyOf(references);
    }

    /// A hover with no plain author text.
    public HoverDoc(
        String title,
        String summary,
        List<HoverSection> sections,
        Optional<String> example,
        List<String> notes,
        List<String> references) {
      this(title, summary, sections, example, notes, references, Optional.empty());
    }
  }

  /// A heading and its items.
  public record HoverSection(String heading, List<String> items) {
    /// Copies the items.
    public HoverSection {
      items = List.copyOf(items);
    }
  }

  /// A named top-level element and its complete block range.
  public record Symbol(String name, Range range) {}

  /// Whether references include the declaration's name token.
  public enum Declaration {
    INCLUDE,
    OMIT
  }
}
