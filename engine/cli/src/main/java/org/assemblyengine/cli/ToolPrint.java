package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.MemberEdit;

/// Prints a session's proposal through the engine using its retained declarations.
final class ToolPrint {
  private ToolPrint() {}

  /// Distinguishes a replacement of a bound element from an insertion at the end of a file.
  sealed interface Target {
    /// A bound element's starting position in its captured file.
    record Existing(Place.Position start) implements Target {}

    /// The kind and name of a new element.
    record Scratch(String kind, String name) implements Target {}
  }

  /// Checks and prints all proposed member values as one canonical edit.
  static MemberEdit proposal(
      Engine engine,
      String path,
      byte[] source,
      Target target,
      EditorResult.Kind kind,
      Proposal proposal,
      List<EditorResult.Input> inputs,
      Map<String, List<String>> libraries,
      Map<String, String> libraryIds) {
    var declarations = new LinkedHashMap<String, MemberEdit.Declaration>();
    kind.members()
        .forEach((name, type) ->
            declarations.put(
                name,
                new MemberEdit.Declaration(
                    type,
                    kind.optional().contains(name),
                    kind.choices().getOrDefault(name, List.of()),
                    kind.fields().getOrDefault(name, List.of()))));
    var edits = new LinkedHashMap<String, String>();
    proposal.edits().forEach(edit -> edits.put(edit.member().text(), edit.text()));
    return switch (target) {
      case Target.Existing existing ->
          engine.printProposal(
              path, source, existing.start(), declarations, edits, inputs, libraries, libraryIds);
      case Target.Scratch scratch ->
          engine.printScratch(
              path,
              source,
              scratch.kind(),
              scratch.name(),
              declarations,
              edits,
              inputs,
              libraries,
              libraryIds);
    };
  }
}
