package org.assemblyengine.engine.render;

import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.render.asset.CellDrawings;
import org.assemblyengine.engine.render.raster.Frame;
import org.assemblyengine.engine.render.raster.Scene;
import org.assemblyengine.engine.render.raster.View;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// Everything a run reads besides the command line and the files it may write: the plan, the stored
/// snapshot it was compiled against and the asset archive, as its fingerprint and the drawings it
/// gives cells. Both the images a run draws and the rules it checks an existing `renders/` against
/// come from these, so a `renders/` is judged against exactly what the run would draw from.
///
/// @param plan the plan the run renders
/// @param snapshot the stored snapshot, or the manifest with its tiles, whose content hash is the
///   plan's `info.snapshot` and whose dimension matches the plan
/// @param assets the fingerprint of the asset archive
/// @param drawings how the archive draws a cell with content
record RenderInputs(
    PlanReading.Accepted plan, SnapshotTiles snapshot, String assets, CellDrawings drawings) {
  /// The names of the plan's views, in code point order.
  SortedSet<String> views() {
    return views(plan);
  }

  /// The names of a plan's views, in code point order: `top`, `iso` and each view its `views.json`
  /// holds.
  static SortedSet<String> views(PlanReading.Accepted plan) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (View look : View.values()) {
      names.add(look.text());
    }

    plan.views().forEach(view -> names.add(view.name()));
    return names;
  }

  /// The look of the plan's view of a name, which must be a view of the plan: `top` and `iso` look
  /// as their names say, and a declared view by its `look`.
  View look(String view) {
    Optional<View> kernel = View.parse(view);
    if (kernel.isPresent()) {
      return kernel.get();
    }
    String look = declared(view).look();
    return View.parse(look)
        .orElseThrow(() -> new EngineFault("plan-view-has-a-look", view + " looks " + look));
  }

  /// The frame of the plan's view of a name, which must be a view of the plan: for `top` and `iso`
  /// the frame of the plan's cells, its confirm and conflict cells among them, or nothing when the
  /// plan has no cell, so the view fails, and for a declared view its box, so it never fails.
  Optional<Frame> frame(String view) {
    if (View.parse(view).isPresent()) {
      return Frame.of(plan.cells().units(), plan.cells().confirms(), plan.cells().conflicts());
    }

    PlanReading.View declared = declared(view);
    return Optional.of(new Frame(declared.min(), declared.max()));
  }

  /// The declared view of a name, which the run checked is a view of the plan.
  private PlanReading.View declared(String view) {
    return plan.view(view)
        .orElseThrow(() -> new EngineFault("render-view-is-the-plans", view + " is no view"));
  }

  /// The scene of an image kind of a view with a frame.
  Scene scene(Frame frame, ImageKind image) {
    return Scene.build(
        frame,
        snapshot,
        plan.cells().units(),
        plan.cells().confirms(),
        plan.cells().conflicts(),
        image,
        drawings);
  }

  /// The finding of a failed view: the plan has no cells.
  static Finding noCells(String view) {
    return new Finding.Named(Code.RENDER_VIEW, Cause.NO_CELLS, Place.NONE, view);
  }

  /// The finding of a failed view as an entry of `renders.json` records it.
  static JsonValue noCellsEntry(String view) {
    return RendersFile.finding(noCells(view));
  }
}
