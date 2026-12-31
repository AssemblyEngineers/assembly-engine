package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.world.Coordinates.BOTTOM_UP;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotTiles;

/// The data needed to reconstruct the design cells of a completed planning pass.
record RecipeData(
    List<BoxElement> boxes,
    List<SparseElement> sparse,
    SortedMap<Position, Shared> shared,
    List<String> settingBoxes,
    List<String> settingSparse,
    Set<String> held,
    SnapshotTiles snapshot,
    Registry registry,
    FamilyDeclarations families)
    implements DesignRecipe {
  /// Copies the collections and nested mutable prediction declarations.
  RecipeData {
    boxes = List.copyOf(boxes);
    sparse = List.copyOf(sparse);
    var ordered = new TreeMap<Position, Shared>(BOTTOM_UP);
    ordered.putAll(shared);
    shared = Collections.unmodifiableSortedMap(ordered);

    settingBoxes = List.copyOf(settingBoxes);
    settingSparse = List.copyOf(settingSparse);
    held = Set.copyOf(held);

    var connections = new TreeMap<String, SortedMap<String, Connection>>(CodePointOrder.INSTANCE);
    families
        .connections()
        .forEach((block, rules) -> {
          var copied = new TreeMap<String, Connection>(CodePointOrder.INSTANCE);
          rules.forEach((property, rule) -> copied.put(property, copy(rule)));
          connections.put(block, Collections.unmodifiableSortedMap(copied));
        });

    families =
        new FamilyDeclarations(
            Map.of(),
            connections,
            families.physics(),
            families.posts(),
            families.raisers(),
            Map.of(),
            families.masks(),
            Map.of(),
            families.corners());
  }

  @Override
  public DesignCells get() {
    return RecipeDesign.of(this);
  }

  /// Preserve the qualified identities in both the lazy cells and the replacement checkpoint.
  RecipeData qualified(ElementScope scope) {
    var qualifiedBoxes =
        boxes.stream()
            .map(box -> new BoxElement(scope.qualify(box.name()), box.box(), box.block()))
            .toList();
    var qualifiedSparse =
        sparse.stream()
            .map(element ->
                new SparseElement(
                    scope.qualify(element.name()), element.cells(), element.runningWater()))
            .toList();
    var qualifiedShared = new TreeMap<Position, Shared>(BOTTOM_UP);
    shared.forEach((at, result) ->
        qualifiedShared.put(
            at,
            switch (result) {
              case Shared.Won won -> new Shared.Won(scope.qualify(won.source()), won.content());
              case Shared.Conflict conflict ->
                  new Shared.Conflict(conflict.contenders().stream().map(scope::qualify).toList());
            }));
    return new RecipeData(
        qualifiedBoxes,
        qualifiedSparse,
        qualifiedShared,
        settingBoxes.stream().map(scope::qualify).toList(),
        settingSparse.stream().map(scope::qualify).toList(),
        Set.copyOf(held.stream().map(scope::qualify).toList()),
        snapshot,
        registry,
        families);
  }

  @Override
  public Map<Position, BlockState> endless(Map<Position, BlockState> section) {
    return EndlessPath.planned(registry, families, section);
  }

  /// Copies the neighbor property maps as well as the rule's list.
  private static Connection copy(Connection rule) {
    List<Connection.Neighbor> neighbors =
        rule.neighbors().stream()
            .<Connection.Neighbor>map(neighbor ->
                switch (neighbor) {
                  case Connection.Neighbor.Block block ->
                      new Connection.Neighbor.Block(block.block(), Map.copyOf(block.when()));
                  case Connection.Neighbor.Sturdy sturdy -> sturdy;
                })
            .toList();
    return new Connection(
        rule.direction(), rule.connected(), rule.unconnected(), neighbors, rule.covered());
  }

  /// A box stays compact until design cells are requested.
  record BoxElement(String name, Box box, Composition.Block block) {
    /// Copies the partner state as well as the state.
    BoxElement {
      block =
          new Composition.Block(
              block.id(),
              block.payload(),
              block.state(),
              block.partner(),
              block.other().map(Map::copyOf));
    }
  }

  /// A lowered element's already composed sparse cells.
  record SparseElement(
      String name, SortedMap<Position, Content> cells, Set<Position> runningWater) {
    SparseElement(String name, SortedMap<Position, Content> cells) {
      this(name, cells, Set.of());
    }

    /// Keeps the cells ordered and the flags independent of the captured input.
    SparseElement {
      runningWater = Set.copyOf(runningWater);
      var ordered = new TreeMap<Position, Content>(BOTTOM_UP);
      ordered.putAll(cells);
      cells = Collections.unmodifiableSortedMap(ordered);
    }
  }

  /// The outcome at a cell set by several elements.
  sealed interface Shared {
    /// The source and its composed content.
    record Won(String source, Content content) implements Shared {}

    /// The names whose contents conflict.
    record Conflict(List<String> contenders) implements Shared {
      /// Copies the contenders.
      public Conflict {
        contenders = List.copyOf(contenders);
      }
    }
  }
}
