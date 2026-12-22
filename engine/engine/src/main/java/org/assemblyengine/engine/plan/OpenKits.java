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
  static EditorResult read(
      Path site,
      EditorResult result,
      Map<String, byte[]> buffers,
      Map<String, byte[]> captured,
      @Nullable Registry registry)
      throws EngineIoException {
    var open = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    buffers.forEach((path, bytes) -> {
      if (Formatter.isKit(path)) open.put(path, bytes);
    });
    if (open.isEmpty()) return result;

    List<String> libraries = LockedLibraries.paths(site).orElse(List.of());
    var sources = new LinkedHashMap<>(result.kits());
    var findings = new ArrayList<EditorResult.Diagnostic>();
    for (var kit : open.entrySet()) {
      String path = kit.getKey();
      if (!SiteDirectory.isKitOf(site, libraries, path)) continue;
      byte[] bytes = captured.get(path);
      if (bytes == null) bytes = SiteDirectory.openKitText(site, path, kit.getValue());
      sources.put(path, new EditorResult.Source(bytes));
      if (KitReader.read(path, bytes, registry) instanceof Outcome.Refused<Kit> refused) {
        refused.findings().stream()
            .filter(finding ->
                result.findings().stream().noneMatch(held -> held.finding().equals(finding)))
            .map(finding ->
                new EditorResult.Diagnostic(finding, Finding.Standing.of(finding, Set.of())))
            .forEach(findings::add);
      }
    }

    return result.withKits(sources, findings);
  }
}
