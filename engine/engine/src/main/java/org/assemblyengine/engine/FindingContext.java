package org.assemblyengine.engine;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.CapturedValues;
import org.assemblyengine.engine.language.explain.Explainer;
import org.assemblyengine.engine.language.explain.Prose;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.jspecify.annotations.Nullable;

/// One operation's captured evidence. A command can explain findings that arose after its compile,
/// such as a solver stop, using the same sources and handlers as the editor.
public final class FindingContext {
  private final EditorResult result;
  private @Nullable Explainer explainer;
  private final Map<Finding, Finding.Standing> standings = new LinkedHashMap<>();
  private final Map<String, Utf8.Decoded> texts = new LinkedHashMap<>();
  private final Map<String, CapturedValues> values = new LinkedHashMap<>();

  /// Retain the captured diagnostics and prepare the editor handlers once.
  public FindingContext(EditorResult result) {
    this.result = result;
    result.diagnostics().forEach(d -> standings.put(d.finding(), d.standing()));
  }

  /// The files inspected by a syntax-only operation, or no files for a refusal before reading.
  public static EditorResult sources(Map<String, byte[]> files) {
    var sources = new LinkedHashMap<String, EditorResult.Source>();
    files.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    return new EditorResult(
        List.of(),
        sources,
        List.of(),
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  /// A downgrade recorded in the compile takes precedence over the catalog's default.
  public Finding.Standing standing(Finding finding) {
    return standings.getOrDefault(finding, Finding.Standing.of(finding, Set.of()));
  }

  /// Explain a finding using the facts of this operation.
  public Explanation explain(Finding finding) {
    return explainer().explain(finding);
  }

  /// A worker resolving a stop needs only the selected value's file.
  private Explainer explainer() {
    if (explainer == null) explainer = new Explainer(result);
    return explainer;
  }

  /// A command publishes its compile's findings in order. Distinguish identical failures by their
  /// position and fall back to standalone advice for a finding added after the compile.
  public Explanation explain(Finding finding, int index) {
    if (index < result.findings().size()) {
      var diagnostic = result.findings().get(index);
      if (diagnostic.finding().equals(finding)) return explainer().explain(diagnostic);
    }
    return explain(finding);
  }

  /// An opening failure has no compile. Give a protocol client the point and the one-line prose.
  public static String openingMessage(Finding finding) {
    String location =
        switch (finding.place()) {
          case Place.None _ -> "";
          case Place.WholeFile file -> " at " + file.path();
          case Place.Position point ->
              " at " + point.path() + ":" + point.line() + ":" + point.column();
        };
    return finding.code().text() + location + ": " + Prose.summary(finding);
  }

  /// A position in the original bytes, using the grammar's code point offsets and line feeds.
  public record Position(int line, int column) {}

  /// Resolve an editor range endpoint in the source that supplied it.
  public Position position(String path, int offset) {
    var at = text(path).orElseThrow().lineColumn(offset);
    return new Position(at.line(), at.column());
  }

  /// Locate a bound member or one of its items or fields in the capture that supplied it.
  public Optional<EditorQuery.Range> value(EditorQuery.ValuePlace place) {
    String path = place.member().start().path();
    return text(path)
        .map(source -> values.computeIfAbsent(path, _ -> new CapturedValues(source)))
        .flatMap(index -> index.range(place));
  }

  /// Convert a one-based source position to its original code point offset.
  public int offset(String path, int line, int column) {
    return text(path).orElseThrow().offset(line, column);
  }

  /// Show the complete line when it was captured and its bytes are valid UTF-8.
  public Optional<String> line(String path, int number) {
    return text(path).flatMap(source -> source.line(number));
  }

  /// Decode each file only once, even for a finding with many related places or edits.
  private Optional<SourceText> text(String path) {
    var decoded =
        texts.computeIfAbsent(
            path,
            file ->
                result.placed(file).map(source -> Utf8.decode(file, source.bytes())).orElse(null));
    return decoded instanceof Utf8.Decoded.Valid valid
        ? Optional.of(valid.source())
        : Optional.empty();
  }
}
