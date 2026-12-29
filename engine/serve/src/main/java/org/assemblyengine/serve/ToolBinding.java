package org.assemblyengine.serve;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;

/// The retained editor binding a worker uses to adapt an element for a tool.
public record ToolBinding(
    String id,
    Optional<Integer> compile,
    Map<String, Integer> versions,
    Map<String, EditorResult.Source> sources,
    Optional<EditorResult.Metadata> metadata,
    Facts facts,
    boolean capturedSourcesValid,
    Optional<EditorResult.Blocking> blocking) {
  /// Copies the binding's collections.
  public ToolBinding {
    versions = Map.copyOf(versions);
    sources = Map.copyOf(sources);
  }

  /// A binding that did not retain what its compile found.
  public ToolBinding(
      String id,
      Optional<Integer> compile,
      Map<String, Integer> versions,
      Map<String, EditorResult.Source> sources,
      Optional<EditorResult.Metadata> metadata,
      Facts facts,
      boolean capturedSourcesValid) {
    this(id, compile, versions, sources, metadata, facts, capturedSourcesValid, Optional.empty());
  }

  /// A binding without a verified captured identity.
  public ToolBinding(
      String id,
      Optional<Integer> compile,
      Map<String, Integer> versions,
      Map<String, EditorResult.Source> sources,
      Optional<EditorResult.Metadata> metadata,
      Facts facts) {
    this(id, compile, versions, sources, metadata, facts, false, Optional.empty());
  }

  /// The binding's elements, settings and captured inputs, with legacy omissions kept distinct.
  public record Facts(
      List<EditorResult.Element> elements,
      List<EditorResult.Setting> settings,
      Optional<List<EditorResult.Input>> inputs,
      Optional<EditorResult.RegisteredLoad> load,
      Optional<EditorResult.AuthoringCapture> authoring,
      boolean settingsCaptured) {
    /// Copies the binding facts.
    public Facts {
      elements = List.copyOf(elements);
      settings = List.copyOf(settings);
      inputs = inputs.map(List::copyOf);
    }

    /// A binding with an explicit list of blocks, including an empty list.
    public Facts(
        List<EditorResult.Element> elements,
        List<EditorResult.Setting> settings,
        Optional<List<EditorResult.Input>> inputs,
        Optional<EditorResult.RegisteredLoad> load,
        Optional<EditorResult.AuthoringCapture> authoring) {
      this(elements, settings, inputs, load, authoring, true);
    }
  }

  /// Reads and validates a complete retained checkpoint.
  public static ToolBinding read(JsonObject checkpoint) {
    BoundSnapshot bound = CheckpointCodec.read(checkpoint);
    return new ToolBinding(
        bound.id(),
        bound.compile(),
        bound.versions(),
        bound.sources(),
        bound.metadata(),
        new Facts(
            bound.elements().stream().map(BoundSnapshot.Entry::element).toList(),
            bound.settings(),
            bound.inputs(),
            bound.registeredLoad(),
            bound.authoring(),
            checkpoint.members().containsKey("settings")),
        bound.hasCapturedIdentity()
            && bound
                .authoring()
                .flatMap(EditorResult.AuthoringCapture::constraints)
                .filter(
                    constraints -> Engine.validCapturedConstraints(bound.sources(), constraints))
                .isPresent(),
        bound.blocking());
  }
}
