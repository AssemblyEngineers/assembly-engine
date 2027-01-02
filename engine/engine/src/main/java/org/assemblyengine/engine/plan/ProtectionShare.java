package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.command.ResourceLocation;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.PlanRow;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;

/// The checked protections of one assembly. A present share may have no protections.
record ProtectionShare(
    String assembly,
    String dimension,
    List<Guard> protections,
    List<org.assemblyengine.sync.protocol.Box> previous) {
  ProtectionShare(String assembly, String dimension, List<Guard> protections) {
    this(assembly, dimension, protections, List.of());
  }

  /// An empty exception list represents a protection with no allows member.
  record Guard(String name, Box box, List<String> allows) {
    Guard {
      new Name(name);
      allows = List.copyOf(allows);
    }

    boolean unconditional() {
      return allows.isEmpty();
    }
  }

  /// Only protections with exceptions can overlap within one assembly.
  ProtectionShare {
    var scope = ElementScope.of(assembly);
    if (!ResourceLocation.isValid(dimension)) {
      throw new IllegalArgumentException("Invalid dimension for " + assembly);
    }
    protections = List.copyOf(protections);
    previous = List.copyOf(previous);
    var checked = new ArrayList<Guard>();
    for (Guard guard : protections) {
      if (!checked.isEmpty()
          && CodePointOrder.INSTANCE.compare(checked.getLast().name(), guard.name()) >= 0) {
        throw new IllegalArgumentException("Expected distinct protections in name order.");
      }
      checkAllows(scope, guard);
      for (Guard other : checked) {
        if ((guard.unconditional() || other.unconditional())
            && Boxes.overlaps(guard.box(), other.box())) {
          throw new IllegalArgumentException("Overlapping unconditional protection.");
        }
      }
      checked.add(guard);
    }
  }

  /// Require full names so a local exception cannot authorize a foreign element.
  private static void checkAllows(ElementScope scope, Guard guard) {
    String previous = "";
    for (String name : guard.allows()) {
      scope.requireFull(name);
      if (CodePointOrder.INSTANCE.compare(previous, name) >= 0) {
        throw new IllegalArgumentException("Expected distinct allowed elements in name order.");
      }
      previous = name;
    }
  }

  /// Preserve the association between each named box and its own exceptions.
  static ProtectionShare from(String assembly, Site site) {
    var scope = ElementScope.of(assembly);
    var named = site.namedProtections();
    if (named.size() != site.protections().size()
        || !named.keySet().containsAll(site.allows().keySet())) {
      throw new IllegalArgumentException("Incomplete protections for " + assembly);
    }
    var guards = new ArrayList<Guard>();
    for (Map.Entry<String, Box> entry : named.entrySet()) {
      var allowed = site.allows().getOrDefault(entry.getKey(), Set.of());
      if (allowed.isEmpty() && site.allows().containsKey(entry.getKey())) {
        throw new IllegalArgumentException("Empty allows for " + entry.getKey());
      }
      var names = allowed.stream().map(scope::qualify).sorted(CodePointOrder.INSTANCE).toList();
      guards.add(new Guard(entry.getKey(), entry.getValue(), names));
    }
    return new ProtectionShare(assembly, site.dimension(), guards);
  }

  /// A foreign element never matches a local exception, even if its local name is identical.
  boolean blocks(String element, String cellDimension, Position at) {
    if (previouslyProtected(cellDimension, at)) return true;
    if (!dimension.equals(cellDimension)) return false;
    var cell = new Box(Coordinates.fromSync(at), Coordinates.fromSync(at));
    return protections.stream()
        .anyMatch(guard -> Boxes.contains(guard.box(), cell) && !guard.allows().contains(element));
  }

  /// A foreign write, including a release or an ownerless clear, has no local exception.
  boolean covers(String cellDimension, Position at) {
    if (previouslyProtected(cellDimension, at)) return true;
    if (!dimension.equals(cellDimension)) return false;
    var cell = new Box(Coordinates.fromSync(at), Coordinates.fromSync(at));
    return protections.stream().anyMatch(guard -> Boxes.contains(guard.box(), cell));
  }

  /// Earlier boxes retain their recorded dimension even if the assembly header has changed.
  private boolean previouslyProtected(String cellDimension, Position at) {
    var cell = Coordinates.fromSync(at);
    return previous.stream()
        .anyMatch(box ->
            box.dimension().equals(cellDimension)
                && Boxes.contains(
                    new Box(Coordinates.fromSync(box.min()), Coordinates.fromSync(box.max())),
                    new Box(cell, cell)));
  }

  /// An ownerless write needs a named clear from the checked after state. A restoration has no such
  /// author, and a hidden claim cannot give a different writer its allowance.
  boolean blocksWrite(String cellDimension, PlanRow row) {
    var at = Coordinates.toSync(row.at());
    if (!covers(cellDimension, at)) return false;
    if (row.after().isEmpty()) return true;
    var state = row.after().orElseThrow();
    var result = state.result();
    if (result.owner().isPresent()) {
      return blocks(result.owner().orElseThrow().element(), cellDimension, at)
          || result.coOwners().stream().anyMatch(name -> blocks(name, cellDimension, at));
    }
    return state.claims().isEmpty()
        || state.claims().stream()
            .anyMatch(claim ->
                claim.setter().owner().isPresent()
                    || blocks(claim.setter().name(), cellDimension, at));
  }
}
