package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.extension.api.NestedBlock;

/// The result of asking the engine to rewrite one member of a block.
public sealed interface MemberEdit {
  /// A replacement for the block's half-open range.
  record Edited(Place.Position start, Place.Position end, String block, Optional<String> text)
      implements MemberEdit {}

  /// The requested member is not declared.
  record UnknownMember() implements MemberEdit {}

  /// A required member cannot be removed.
  record RequiredMember() implements MemberEdit {}

  /// The value is not accepted by the member's declaration.
  record InvalidValue() implements MemberEdit {}

  /// One of the values for a new settings block was invalid.
  record InvalidSettingValue(String member) implements MemberEdit {}

  /// The source does not contain a valid block at the requested position.
  record UnknownBlock() implements MemberEdit {}

  /// The requested block or a nested row has a written template origin.
  record Template(String reason) implements MemberEdit {}

  /// The form of a new settings block request.
  enum SettingsForm {
    SINGLE,
    BATCH
  }

  /// One supplied setting and its type, in the new block's declaration order.
  record SettingValue(String name, Declaration declaration, JsonValue value) {}

  /// The explicit settings to place in a new block.
  record FirstSettings(String group, List<SettingValue> members, SettingsForm form) {
    public FirstSettings {
      members = List.copyOf(members);
    }
  }

  /// A declaration from the retained editor metadata.
  record Declaration(
      String type,
      boolean optional,
      List<String> choices,
      List<EditorResult.Field> fields,
      List<NestedBlock> nestedBlocks,
      Optional<EditorResult.LocalNames> names,
      EditorResult.NameRule rule) {
    /// A member with no additional name requirement.
    public Declaration(
        String type,
        boolean optional,
        List<String> choices,
        List<EditorResult.Field> fields,
        List<NestedBlock> nestedBlocks,
        Optional<EditorResult.LocalNames> names) {
      this(type, optional, choices, fields, nestedBlocks, names, EditorResult.NameRule.NONE);
    }

    /// A member with only its ordinary spelling.
    public Declaration(
        String type, boolean optional, List<String> choices, List<EditorResult.Field> fields) {
      this(
          type, optional, choices, fields, List.of(), Optional.empty(), EditorResult.NameRule.NONE);
    }

    /// A member with alternate record spellings and no local name of its own.
    public Declaration(
        String type,
        boolean optional,
        List<String> choices,
        List<EditorResult.Field> fields,
        List<NestedBlock> nestedBlocks) {
      this(
          type,
          optional,
          choices,
          fields,
          nestedBlocks,
          Optional.empty(),
          EditorResult.NameRule.NONE);
    }

    public Declaration {
      choices = List.copyOf(choices);
      fields = List.copyOf(fields);
      nestedBlocks = List.copyOf(nestedBlocks);
    }

    /// Retain the alternate spellings only for their declared records member.
    public static Declaration of(EditorResult.Kind kind, String name) {
      return new Declaration(
          java.util.Objects.requireNonNull(kind.members().get(name)),
          kind.optional().contains(name),
          kind.choices().getOrDefault(name, List.of()),
          kind.fields().getOrDefault(name, List.of()),
          kind.nestedBlocks().stream().filter(word -> word.member().text().equals(name)).toList(),
          Optional.ofNullable(kind.names().get(name)),
          kind.rules().getOrDefault(name, EditorResult.NameRule.NONE));
    }
  }
}
