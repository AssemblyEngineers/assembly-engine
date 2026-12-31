package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.Projection;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.SolvedFiles;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.SolutionBindings;

/// Report the original language's findings and declared names independently of historical plans.
final class SourceEvidence {
  private SourceEvidence() {}

  /// A source-only editor compile reads the original lock, bindings and file references.
  static EditorResult read(
      Path root,
      String assembly,
      SiteInventory inputs,
      Projection target,
      LegacyEvidence legacy,
      Findings findings)
      throws IOException {
    var result = new Engine(root).compileForEditor(EditorInputs.NONE, Map.of());
    for (var diagnostic : result.diagnostics()) {
      var finding = diagnostic.finding();
      String path =
          switch (finding.place()) {
            case Place.Position position -> position.path();
            case Place.WholeFile file -> file.path();
            case Place.None _ -> "site.ae";
          };
      String reason = finding.code().text() + " " + finding.message();
      if (finding.code() == Code.ORPHAN_SOLVED_FILE
          || finding.code() == Code.RESERVED_PATH_SPELLING) {
        findings.refuse(path, reason);
      } else {
        findings.warn(path, reason);
      }
    }
    result
        .bound()
        .ifPresent(bound -> bound.elements().forEach(element -> legacy.name(element.name())));
    var projected = SolutionBindings.project(ElementScope.of(assembly), result);
    if (projected.isEmpty()) {
      for (var input : inputs.entries()) {
        if (input.fingerprint().isPresent() && SolvedFiles.reserved(input.path())) {
          if (result.bound().isEmpty()
              || result.metadata().isEmpty()
              || result.bound().orElseThrow().authoring().isEmpty()) {
            findings.warn(
                input.path(), "The original binding is unavailable. Preserve the solved bytes.");
          } else {
            findings.refuse(
                input.path(), "AE2342 not_accepted. Cannot verify the declared solved slot.");
          }
        }
      }
    } else if (!projected.orElseThrow().members().isEmpty()) {
      target.generate(".ae-world/bindings/" + assembly + ".json", projected.orElseThrow());
    }
    return result;
  }

  /// Test the binding even when no capture is available for lowering and planning.
  static void compare(EditorResult original, WorldLayout layout, Projection target)
      throws IOException {
    var current = new Engine(layout).compileForEditor(EditorInputs.NONE, Map.of());
    if (original.bound().isPresent() != current.bound().isPresent()
        || !SolutionBindings.project(layout.scope(), original)
            .equals(SolutionBindings.project(layout.scope(), current))) {
      throw new IOException("Changed source binding or solved consumers.");
    }
    if (original.bound().isEmpty()) return;
    var before = original.bound().orElseThrow();
    var after = current.bound().orElseThrow();
    if (!settings(before).equals(settings(after))) throw new IOException("Changed settings.");
    var names =
        before.elements().stream()
            .map(element -> layout.scope().qualify(element.name()))
            .sorted(org.assemblyengine.canonical.json.CodePointOrder.INSTANCE)
            .toList();
    var qualified =
        after.elements().stream()
            .map(EditorResult.Element::name)
            .sorted(org.assemblyengine.canonical.json.CodePointOrder.INSTANCE)
            .toList();
    if (!names.equals(qualified)
        || before.authoring().isPresent() != after.authoring().isPresent()) {
      throw new IOException("Changed declarations or captured inputs.");
    }
    if (before.authoring().isPresent()) {
      compareFiles(
          before.authoring().orElseThrow(), after.authoring().orElseThrow(), layout, target);
    }
  }

  /// The source location changes with the assembly, but group, component and values do not.
  private static Map<String, Map<String, org.assemblyengine.canonical.json.JsonValue>> settings(
      EditorResult.Bound bound) {
    var result =
        new java.util.TreeMap<String, Map<String, org.assemblyengine.canonical.json.JsonValue>>();
    for (var setting : bound.settings()) {
      var values = new java.util.TreeMap<String, org.assemblyengine.canonical.json.JsonValue>();
      setting.members().forEach((key, value) -> values.put(key, value.value()));
      result.put(setting.component() + "/" + setting.group(), values);
    }
    return result;
  }

  /// Check bytes and consumers for every captured data file, including library-local paths.
  private static void compareFiles(
      EditorResult.AuthoringCapture before,
      EditorResult.AuthoringCapture after,
      WorldLayout layout,
      Projection target)
      throws IOException {
    if (!before.constraints().equals(after.constraints())) {
      throw new IOException("Changed assembly constraints.");
    }
    compareDigests(before.own(), after.own(), layout);
    compareDigests(before.named(), after.named(), layout);
    var expected =
        new java.util.TreeMap<String, Map<String, String>>(
            org.assemblyengine.canonical.json.CodePointOrder.INSTANCE);
    before
        .files()
        .forEach((name, files) -> {
          var paths =
              new java.util.TreeMap<String, String>(
                  org.assemblyengine.canonical.json.CodePointOrder.INSTANCE);
          files.forEach((member, path) ->
              paths.put(member, java.util.Objects.requireNonNull(target.moves().get(path))));
          expected.put(layout.scope().qualify(name), paths);
        });
    if (!expected.equals(after.files()) || before.data().size() != after.data().size()) {
      throw new IOException("Changed data file references.");
    }
    for (var input : before.data().entrySet()) {
      String path = target.moves().get(input.getKey());
      var observed = path == null ? null : after.data().get(path);
      if (observed == null
          || !java.util.Arrays.equals(input.getValue().bytes(), observed.bytes())) {
        throw new IOException("Changed captured input: " + input.getKey());
      }
    }
  }

  /// Compare the extension-local member and named-input digests under full world identities.
  private static void compareDigests(
      Map<String, EditorResult.Source> before,
      Map<String, EditorResult.Source> after,
      WorldLayout layout)
      throws IOException {
    if (before.size() != after.size()) throw new IOException("Changed element digest inventory.");
    for (var element : before.entrySet()) {
      var digest = after.get(layout.scope().qualify(element.getKey()));
      if (digest == null || !java.util.Arrays.equals(digest.bytes(), element.getValue().bytes())) {
        throw new IOException("Changed element digest: " + element.getKey());
      }
    }
  }
}
