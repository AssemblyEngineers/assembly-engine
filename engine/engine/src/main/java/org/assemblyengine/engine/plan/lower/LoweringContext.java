package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;
import org.assemblyengine.world.snapshot.SnapshotView;

/// What a lowering of one site reads and never changes: the site, the stored snapshot and the
/// registry dump, and the block pack data a composed facet read composes by.
///
/// @param cellsElements the `cells` elements of the site that set cells, which the site gives once
///   because it works them out on each ask
/// @param minY the lowest y of the stored snapshot
/// @param data the bytes of each data file the site's members name, by path relative to the site,
///   which the plan read before the first lowerer ran
/// @param digests the digests of the site's extension elements, which cover those files
/// @param payloads the `default_payload` of each block pack family that declares one, by block id,
///   which the composition of a `cells` element's block reads
/// @param designSets the `design_set` of each block pack family that declares one, by block id,
///   which the composition of an extension element's payload reads
/// @param merges the `merge` of each block pack family that declares one, by block id, which the
///   composition of overlays reads
/// @param settings the settings an element hands its lowerer
/// @param partPayloads the judge of the payload texts of parts, which caches what it works out
record LoweringContext(
    Site site,
    List<Site.Element> cellsElements,
    SnapshotView view,
    long minY,
    Registry registry,
    ElementData data,
    Digests digests,
    Map<String, String> payloads,
    Map<String, List<List<String>>> designSets,
    Map<String, List<String>> merges,
    GroupSettings settings,
    PartPayloads partPayloads) {

  /// A context of a site, against the stored snapshot and the registry dump.
  static LoweringContext of(Lowering.Inputs inputs) {
    Site site = inputs.site();
    SnapshotTiles snapshot = inputs.snapshot();
    List<Site.Element> cellsElements = site.setting();
    SnapshotView view = WorldFaults.view(snapshot);
    long minY = snapshot.minY();

    return new LoweringContext(
        site,
        cellsElements,
        view,
        minY,
        inputs.registry(),
        inputs.data(),
        new Digests(site.extensions(), inputs.data().files()),
        inputs.payloads(),
        inputs.designSets(),
        inputs.merges(),
        inputs.settings(),
        new PartPayloads(inputs.registry(), inputs.payloads(), inputs.designSets()));
  }

  /// The site bounds used to limit cell contributions.
  Box bounds() {
    return site.bounds();
  }

  /// What resolving an element's forms reads of this context.
  FormContext forms() {
    return new FormContext(bounds(), registry, minY, this::stored);
  }

  /// The block the stored snapshot gives a cell, or none when it gives it no content.
  Optional<String> stored(Position at) {
    return view.knows(new Box(at, at)) ? view.contentAt(at).map(Content::block) : Optional.empty();
  }

  /// Builds an ordinary facet from cells owned under the requested role. Explicit properties
  /// override registry defaults. An unlisted block has only its explicit properties.
  SortedMap<Position, SetCell> under(SortedMap<Position, SetCell> cells, String role) {
    var facet = new TreeMap<Position, SetCell>(BOTTOM_UP);
    cells.forEach((at, cell) -> {
      if (cell.owner().filter(owner -> owner.role().name().equals(role)).isPresent()) {
        var properties = new TreeMap<String, String>(CodePointOrder.INSTANCE);
        Registry.Family family = registry.blocks().get(cell.block());
        if (family != null) {
          properties.putAll(family.states().defaults());
        }

        properties.putAll(cell.properties());
        // Facets expose block state only, so payload changes do not invalidate the read.
        facet.put(
            at,
            new SetCell(cell.block(), properties, cell.owner(), cell.standing(), Optional.empty()));
      }
    });

    return Collections.unmodifiableSortedMap(facet);
  }
}
