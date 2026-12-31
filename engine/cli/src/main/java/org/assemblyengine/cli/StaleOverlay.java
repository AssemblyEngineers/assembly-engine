package org.assemblyengine.cli;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.ToolBinding;

/// The solved files that earlier jobs of a run proposed, standing in place of the accepted files in
/// the capture a later job reads, with the member texts its digests are worked out again from.
///
/// @param proposed the bytes of each proposed solved file, by element and then member
/// @param texts the canonical member texts of each element, as the compile held them
record StaleOverlay(Map<String, Map<String, byte[]>> proposed, Map<String, byte[]> texts) {
  /// An overlay of no proposal, which leaves a capture as it is.
  static final StaleOverlay NONE = new StaleOverlay(Map.of(), Map.of());

  /// The binding with each proposed file in place of the element's solved file, and the digest of
  /// the element's data files worked out again with it. The own digest of an element leaves its
  /// data files out, so it stays.
  ToolBinding apply(ToolBinding binding) {
    if (proposed.isEmpty()) return binding;
    var facts = binding.facts();
    var capture = facts.authoring().orElseThrow();
    var data = new LinkedHashMap<>(capture.data());
    var files = new LinkedHashMap<String, Map<String, String>>();
    capture.files().forEach((name, members) -> files.put(name, new TreeMap<>(members)));
    var named = new LinkedHashMap<>(capture.named());

    proposed.forEach((element, members) -> {
      var held = new TreeMap<>(files.getOrDefault(element, Map.of()));
      members.forEach((member, bytes) -> {
        String path = WorkerBinding.visibleData(element, WorkerResult.destination(element, member));
        data.put(path, new EditorResult.Source(bytes));
        held.put(member, path);
      });
      files.put(element, held);
      named.put(element, new EditorResult.Source(digest(element, held, data)));
    });

    var replaced =
        new EditorResult.AuthoringCapture(
            data, files, capture.own(), named, capture.constraints(), capture.texts());
    return new ToolBinding(
        binding.id(),
        binding.compile(),
        binding.versions(),
        binding.sources(),
        binding.metadata(),
        new ToolBinding.Facts(
            facts.elements().stream().map(this::withProposals).toList(),
            facts.settings(),
            facts.inputs(),
            facts.load(),
            Optional.of(replaced)),
        binding.capturedSourcesValid(),
        binding.blocking());
  }

  /// Staged slots have passed the prefix check. Omitted members keep their own verdict.
  private EditorResult.Element withProposals(EditorResult.Element element) {
    var staged = proposed.get(element.name());
    if (staged == null) return element;
    var solved = new LinkedHashMap<>(element.solved());
    staged.forEach((member, bytes) -> {
      if (Engine.solvedValues(bytes).isPresent())
        solved.put(member, EditorResult.SolveState.CURRENT);
    });
    return new EditorResult.Element(
        element.name(),
        element.kind(),
        element.component(),
        element.start(),
        element.end(),
        element.nameStart(),
        element.nameEnd(),
        element.box(),
        element.cells(),
        element.members(),
        solved);
  }

  /// The digest of an element together with the bytes of the files its members hold.
  private byte[] digest(
      String element, Map<String, String> members, Map<String, EditorResult.Source> data) {
    var bytes = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    members.forEach(
        (member, path) -> bytes.put(member, Objects.requireNonNull(data.get(path), path).bytes()));
    return Engine.namedDigest(Objects.requireNonNull(texts.get(element), element), bytes);
  }
}
