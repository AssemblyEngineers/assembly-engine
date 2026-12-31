package org.assemblyengine.engine;

import java.util.Optional;
import org.assemblyengine.engine.editor.EditorQuery;

/// Expected completions for declarations with no presentation or legacy descriptions.
public final class DeclaredCompletions {
  private DeclaredCompletions() {}

  public static EditorQuery.Completion field(String label, String type, boolean required) {
    var info =
        new EditorQuery.FieldInfo(
            required,
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty(),
            Optional.empty());
    return new EditorQuery.Completion(
        label, EditorQuery.CompletionKind.MEMBER, type, Optional.of(info));
  }

  public static EditorQuery.Completion word(String label) {
    var info = new EditorQuery.ChoiceInfo(Optional.empty(), false);
    return new EditorQuery.Completion(
        label, EditorQuery.CompletionKind.CHOICE, "CHOICE", Optional.of(info));
  }
}
