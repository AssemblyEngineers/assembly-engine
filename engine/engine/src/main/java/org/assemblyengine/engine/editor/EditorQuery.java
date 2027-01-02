package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.SourceChain;

/// Immutable data returned by read-only editor queries. Offsets count Unicode code points.
public final class EditorQuery {
  private EditorQuery() {}

  /// A half-open range in one captured source.
  public record Range(String path, int start, int end) {}

  /// A bound member's value, optionally narrowed to one zero-based item and one field.
  public record ValuePlace(EditorResult.Value member, OptionalInt row, Optional<String> field) {
    /// Resolve the exact supplied token, including a field inferred from a nested header.
    public Optional<SourceChain> origin() {
      String path = row.isPresent() ? "[" + row.getAsInt() + "]" : "";
      return Optional.ofNullable(
          member.origins().get(path + field.map(name -> "." + name).orElse("")));
    }

    /// Select the supplying file before converting any positions to offsets.
    public String path() {
      var chain = origin();
      if (chain.isPresent()) return chain.orElseThrow().token().start().path();
      if (row.isPresent() && row.getAsInt() >= 0 && row.getAsInt() < member.rowSources().size()) {
        var source = member.rowSources().get(row.getAsInt());
        if (field.isEmpty()) return source.block().path();
        return source.start(field.orElseThrow()).orElse(member.start()).path();
      }
      return member.start().path();
    }
  }

  /// A completion's insertion word, semantic category, type and any declaration facts.
  public record Completion(
      String label, CompletionKind kind, String detail, Optional<CompletionInfo> info) {
    /// A completion outside a declared field or choice, such as an element name.
    public Completion(String label, CompletionKind kind, String detail) {
      this(label, kind, detail, Optional.empty());
    }
  }

  /// Facts that accompany a declared member, record field or choice word.
  public sealed interface CompletionInfo {
    /// The author's description, if supplied.
    Optional<String> description();
  }

  /// Bounds and defaults retain the declaration's exact integer or string spelling. Guidance
  /// describes the unit and meaningful limits in the same words as hover.
  public record FieldInfo(
      boolean required,
      Optional<String> description,
      Optional<String> unit,
      Optional<JsonValue> minimum,
      Optional<JsonValue> maximum,
      Optional<JsonValue> defaultValue,
      Optional<String> guidance)
      implements CompletionInfo {}

  /// Whether this particular word is the declared default for its field.
  public record ChoiceInfo(Optional<String> description, boolean isDefault)
      implements CompletionInfo {}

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
