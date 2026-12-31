package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.registry.LockedLibraries;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Reads each open kit of an editor compile, whether or not a member names it and however early the
/// compile stopped, so that what is wrong with the text being edited is reported. What this adds
/// stands beside the compile's findings and never among them, so a kit no member names refuses
/// nothing.
final class OpenKits {
  private OpenKits() {}

  /// The compile with the bytes of each open kit held and with the findings of those kits that it
  /// does not have already.
  ///
  /// @param buffers the open documents the compile was given, by path relative to the site
  /// @param captured the data bytes the compile captured, with the open kits in them, none when it
  ///   stopped before it read any
  /// @param registry the dump the compile judged blocks against, or null for a compile with none
  /// @param families what the block packs the compile loaded declare, or null when it loaded none
  ///   because its lock does not load
  static EditorResult read(
      Path site,
      @Nullable WorldView layout,
      EditorResult result,
      Map<String, byte[]> buffers,
      Map<String, byte[]> captured,
      @Nullable Registry registry,
      @Nullable FamilyDeclarations families)
      throws EngineIoException {
    Map<String, byte[]> open = texts(site, layout, buffers, captured);
    if (open.isEmpty()) return result;

    var found = new ArrayList<Finding>();
    open.forEach((path, bytes) -> {
      if (KitReader.read(path, bytes, registry, families) instanceof Outcome.Refused<Kit> refused) {
        found.addAll(refused.findings());
      }
    });
    List<EditorResult.Diagnostic> findings =
        unheld(result.findings().stream().map(EditorResult.Diagnostic::finding).toList(), found)
            .stream()
            .map(finding ->
                new EditorResult.Diagnostic(finding, Finding.Standing.of(finding, Set.of())))
            .toList();

    return held(result, open, findings);
  }

  /// What was found that is not held already, in the order it was found. A kit can have a finding
  /// on every row, so each is looked up in a set rather than searched for among those held.
  static <T> List<T> unheld(List<T> held, List<T> found) {
    Set<T> known = Set.copyOf(held);
    return found.stream().filter(item -> !known.contains(item)).toList();
  }

  /// The compile with the bytes of each open kit held and none of them judged, for inputs that are
  /// read without being compiled.
  static EditorResult unjudged(
      Path site,
      @Nullable WorldView layout,
      EditorResult result,
      Map<String, byte[]> buffers,
      Map<String, byte[]> captured)
      throws EngineIoException {
    return held(result, texts(site, layout, buffers, captured), List.of());
  }

  /// Adds the open texts to the kits the compile holds, and the findings to those beside it.
  private static EditorResult held(
      EditorResult result, Map<String, byte[]> open, List<EditorResult.Diagnostic> findings) {
    var sources = new LinkedHashMap<>(result.kits());
    open.forEach((path, bytes) -> sources.put(path, new EditorResult.Source(bytes)));
    return result.withKits(sources, findings);
  }

  /// The bytes a compile reads of each open document that is a kit, in path order.
  private static Map<String, byte[]> texts(
      Path site,
      @Nullable WorldView layout,
      Map<String, byte[]> buffers,
      Map<String, byte[]> captured)
      throws EngineIoException {
    var open = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    buffers.forEach((path, bytes) -> {
      if (Formatter.isKit(path)) open.put(path, bytes);
    });
    if (open.isEmpty()) return open;

    List<String> libraries =
        (layout == null ? LockedLibraries.paths(site) : LockedLibraries.paths(layout))
            .orElse(List.of());
    var texts = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (var kit : open.entrySet()) {
      String path = kit.getKey();
      if (!isKit(site, layout, libraries, path)) continue;
      byte[] bytes = captured.get(path);
      if (bytes == null) bytes = SiteDirectory.openKitText(site, path, kit.getValue());
      texts.put(path, bytes);
    }

    return texts;
  }

  /// Only ordinary data beneath the selected assembly or a locked library can be an open kit.
  static boolean isKit(Path site, @Nullable WorldView layout, List<String> libraries, String path)
      throws EngineIoException {
    if (layout == null) return SiteDirectory.isKitOf(site, libraries, path);
    if (!Formatter.isKit(path)) return false;
    if (path.startsWith(layout.assembly() + "/data/solved/") || SolvedFiles.reserved(path))
      return false;
    return SiteDirectory.editorDataPath(layout, libraries, site.resolve(path))
        .filter(path::equals)
        .isPresent();
  }
}
