package org.assemblyengine.authoring;

import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.PartClasses;

/// Registers an in-memory test tool through the real registrar and session call boundary.
public final class ToolCatalogFixture {
  private ToolCatalogFixture() {}

  /// Builds a catalog without a jar, retaining real declaration validation and callback isolation.
  public static Catalog catalog(ToolDeclaration tool, List<EditorResult.Kind> kinds) {
    String component = "fixture.gestures";
    var registrar = new Registrar(component, kinds);
    registrar.tool(tool);
    registrar.close();
    var classes = new PartClasses.Read(new TreeMap<>(CodePointOrder.INSTANCE));
    var loader = new PartClassLoader(component, classes, ToolCatalogFixture.class.getClassLoader());
    var loaders = new TreeMap<String, PartClassLoader>(CodePointOrder.INSTANCE);
    loaders.put(component, loader);
    return new Catalog(
        List.of(component), registrar.tools(), List.of(), List.of(), loaders, new Calls());
  }
}
