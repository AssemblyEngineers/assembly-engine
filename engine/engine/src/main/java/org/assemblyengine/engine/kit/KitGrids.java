package org.assemblyengine.engine.kit;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.editor.KitRead;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SourceReader;

/// Reads and paints a kit that an editor holds as text. Both answer from the text alone, with no
/// registry and no file, so an editor can ask about text it has not saved.
public final class KitGrids {
  // The text is no file, but only findings placed under a kit's name are explained as a kit's are.
  private static final String PATH = "kit.aekit";

  private KitGrids() {}

  /// Gives the kit a text reads as, or its findings in the order of their places. With no registry,
  /// no block is unlisted or undescribed and no state invalid, so the block packs have no say.
  public static KitRead read(String text) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    return switch (KitReader.read(PATH, bytes, null, null)) {
      case Outcome.Done<Kit> done ->
          new KitRead(Optional.of(KitJson.of(done.value())), found(bytes, List.of()));
      case Outcome.Refused<Kit> refused ->
          new KitRead(Optional.empty(), found(bytes, refused.findings()));
    };
  }

  /// Gives the edits of a text that paint its sections, or why it cannot be painted.
  ///
  /// @param sections the sections to paint, no two of one name
  public static KitPaint paint(String text, List<KitPaint.Section> sections) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    if (SourceReader.read(PATH, bytes) instanceof Outcome.Done<Parsed> parsed
        && KitReader.judge(parsed.value(), null, null) instanceof Outcome.Done<Kit> kit) {
      return KitPainter.paint(
          parsed.value(), text.codePoints().toArray(), kit.value(), List.copyOf(sections));
    }

    return new KitPaint.UnreadableKit();
  }

  /// The result of a compile that ran no check: a text's findings and the bytes they are placed in.
  private static EditorResult found(byte[] bytes, List<Finding> findings) {
    var unselected =
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of());
    return new EditorResult(
        findings.stream()
            .map(finding ->
                new EditorResult.Diagnostic(finding, Finding.Standing.of(finding, Set.of())))
            .toList(),
        Map.of(),
        List.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        unselected,
        Map.of(PATH, new EditorResult.Source(bytes)));
  }
}
