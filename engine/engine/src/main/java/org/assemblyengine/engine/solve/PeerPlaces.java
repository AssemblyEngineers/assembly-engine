package org.assemblyengine.engine.solve;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.Element;
import org.assemblyengine.engine.editor.EditorResult.Kind;
import org.assemblyengine.engine.editor.EditorResult.SolvedBinding;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Conservative geometry from a bound design. An absent place can never rule out a contact.
final class PeerPlaces {
  private PeerPlaces() {}

  /// A complete place holds the raw boxes for a neighborhood and the expanded boxes for a peer.
  record Place(Optional<Geometry> geometry) {
    /// The full unexpanded place, absent if even one member or expansion is unknown.
    Optional<List<EditorResult.Box>> raw() {
      return geometry.map(Geometry::raw);
    }

    /// Automatic subjects already have their final boxes, including any ordinary expansion.
    Query neighborhood() {
      return new Query(geometry.map(Geometry::expanded));
    }

    /// Applies the subject's current reach to a saved or newly supplied list of raw boxes.
    Query query(List<EditorResult.Box> boxes) {
      return geometry.map(Geometry::reach).map(reach -> reach.query(boxes)).orElse(Query.UNKNOWN);
    }
  }

  /// An empty list matches no known place. An absent list can exclude nothing.
  record Query(Optional<List<Box>> expanded) {
    private static final Query UNKNOWN = new Query(Optional.empty());

    /// A single shared cell in any pair of boxes is enough.
    boolean meets(Place candidate) {
      if (expanded.isEmpty() || candidate.geometry().isEmpty()) return true;
      var bounds = candidate.geometry().orElseThrow().expanded();
      for (var subject : expanded.orElseThrow()) {
        for (var peer : bounds) {
          if (Boxes.overlaps(subject, peer)) return true;
        }
      }
      return false;
    }
  }

  /// The canonical raw boxes, the expanded boxes and the distances used for both.
  record Geometry(List<EditorResult.Box> raw, List<Box> expanded, Reach reach) {}

  /// Checked expansion avoids losing a contact at either end of the coordinate range.
  record Reach(long horizontal, long up, long down) {
    /// Overflow anywhere in the question prevents excluding any candidate.
    Query query(List<EditorResult.Box> boxes) {
      try {
        return new Query(Optional.of(expand(boxes)));
      } catch (ArithmeticException overflow) {
        return Query.UNKNOWN;
      }
    }

    List<Box> expand(List<EditorResult.Box> boxes) {
      return boxes.stream().map(this::expand).toList();
    }

    /// Expands each axis separately, with independent distances above and below.
    private Box expand(EditorResult.Box box) {
      return new Box(
          new Position(
              Math.subtractExact(box.minX(), horizontal),
              Math.subtractExact(box.minY(), down),
              Math.subtractExact(box.minZ(), horizontal)),
          new Position(
              Math.addExact(box.maxX(), horizontal),
              Math.addExact(box.maxY(), up),
              Math.addExact(box.maxZ(), horizontal)));
    }
  }

  /// Scratch supplies raw boxes but has no members or references from which to calculate reach.
  static Optional<Reach> scratch(Kind kind) {
    return kind.peerPlace()
        .filter(place -> place.distances().isEmpty())
        .map(place -> new Reach(place.horizontal(), place.up(), place.down()));
  }

  /// Derives a complete place before testing any pair. An overflow on a later segment makes the
  /// whole element unknown, even when a supplied query uses only the first segment.
  static Place place(SolvedBinding binding, Kind kind, Element element) {
    if (!kind.component().equals(element.component()) || !kind.name().equals(element.kind())) {
      return new Place(Optional.empty());
    }
    if (kind.referencePlace().isPresent()) {
      return new Place(ReferencePlaces.geometry(binding, kind, element));
    }
    if (kind.peerPlace().isEmpty()) return new Place(Optional.empty());
    var declaration = kind.peerPlace().orElseThrow();
    try {
      if (uncovered(kind, element, declaration)) return new Place(Optional.empty());
      var reach = reach(binding, kind, element, declaration);
      var raw = geometry(kind, element, declaration);
      return new Place(Optional.of(new Geometry(raw, reach.expand(raw), reach)));
    } catch (ArithmeticException | IllegalArgumentException | ClassCastException unreadable) {
      return new Place(Optional.empty());
    }
  }

  /// The geometry is the union of its members, with no closing segment or clipping to the site.
  private static List<EditorResult.Box> geometry(Kind kind, Element element, PeerPlace place) {
    var boxes = new ArrayList<EditorResult.Box>();
    for (var name : place.geometry()) {
      var member = element.members().get(name.text());
      if (member == null) throw SolveInputs.invalid();
      var value = member.value();
      switch (kind.members().getOrDefault(name.text(), "")) {
        case "BOX" -> {
          if (!(value instanceof JsonObject box)
              || !box.members().keySet().equals(Set.of("min", "max"))) throw SolveInputs.invalid();
          boxes.add(SolveInputs.boundBox(box));
        }
        case "POSITIONS" -> segments((JsonArray) value, boxes);
        case "INTEGERS" -> {
          var point = SolveInputs.position(value);
          boxes.add(SolveInputs.box(point, point));
        }
        default -> throw SolveInputs.invalid();
      }
    }
    return new PeerAreaIntersections.Query(boxes).subjects();
  }

  /// A repeated point still contributes its cell. Each longer path uses adjacent pairs only.
  private static void segments(JsonArray points, List<EditorResult.Box> boxes) {
    var values = points.elements();
    if (values.isEmpty()) throw SolveInputs.invalid();
    Position previous = SolveInputs.position(values.getFirst());
    if (values.size() == 1) boxes.add(SolveInputs.box(previous, previous));
    for (int i = 1; i < values.size(); i++) {
      var next = SolveInputs.position(values.get(i));
      var segment = Boxes.around(List.of(previous, next)).orElseThrow();
      boxes.add(SolveInputs.box(segment.min(), segment.max()));
      previous = next;
    }
  }

  /// Every contribution is nonnegative. Missing lists count as zero only with an explicit rule.
  private static Reach reach(SolvedBinding binding, Kind kind, Element element, PeerPlace place) {
    long horizontal = place.horizontal();
    for (var member : place.distances()) {
      var written = element.members().get(member.text());
      if ("INTEGERS".equals(kind.members().get(member.text()))) {
        if (written == null && place.omittedAsZero().contains(member)) continue;
        if (written == null || !(written.value() instanceof JsonArray values)) {
          throw SolveInputs.invalid();
        }
        for (var value : values.elements()) {
          horizontal = Math.addExact(horizontal, distance(value));
        }
      } else {
        var value = written == null ? fallback(binding, kind, member.text()) : written.value();
        horizontal = Math.addExact(horizontal, distance(value));
      }
    }
    return new Reach(horizontal, place.up(), place.down());
  }

  private static long distance(JsonValue value) {
    if (value instanceof JsonInteger(long blocks) && blocks >= 0) return blocks;
    throw SolveInputs.invalid();
  }

  /// An omitted scalar can have a registered default or inherit from its own component.
  private static JsonValue fallback(SolvedBinding binding, Kind kind, String member) {
    if (!kind.optional().contains(member)) throw SolveInputs.invalid();
    var facts = kind.presentation().member(member).facts().members();
    var fallback = facts.get("default");
    if (fallback != null) return fallback;
    if (facts.get("inherits") instanceof JsonString(String setting)) {
      return inherited(binding, kind.component(), setting);
    }
    throw SolveInputs.invalid();
  }

  /// A group with competing declarations in use cannot supply a reliable distance. An unused
  /// component has no written settings block, even when a used component shares its group name.
  private static JsonValue inherited(SolvedBinding binding, String component, String name) {
    var groups =
        binding.metadata().groups().stream()
            .filter(group -> group.component().equals(component))
            .toList();
    if (groups.size() != 1) throw SolveInputs.invalid();
    var group = groups.getFirst();
    if (!"INTEGER".equals(group.members().get(name))) throw SolveInputs.invalid();
    if (binding.uses().contains(component)) {
      var used =
          binding.metadata().groups().stream()
              .filter(other ->
                  other.name().equals(group.name()) && binding.uses().contains(other.component()))
              .count();
      if (used != 1) throw SolveInputs.invalid();
      var blocks =
          binding.settings().stream().filter(block -> block.group().equals(group.name())).toList();
      if (blocks.size() > 1) throw SolveInputs.invalid();
      if (!blocks.isEmpty()) {
        var block = blocks.getFirst();
        if (!block.component().equals(component)) throw SolveInputs.invalid();
        var written = block.members().get(name);
        if (written != null) return written.value();
      }
    }
    var fallback = group.presentation().member(name).facts().members().get("default");
    if (fallback == null || !group.optional().contains(name)) throw SolveInputs.invalid();
    return fallback;
  }

  /// Coverage is about every place a reference can affect, independent of the kind's reads.
  private static boolean uncovered(Kind kind, Element element, PeerPlace place) {
    for (var member : kind.members().entrySet()) {
      String name = member.getKey();
      String type = member.getValue();
      if ("RECORDS".equals(type) && recordReference(kind, element, name)) return true;
      if (!"ELEMENT".equals(type) && !"ELEMENTS".equals(type)) continue;
      if (place.coveredReferences().contains(new Name(name))) continue;
      var named = kind.named(element, name);
      if (named.isEmpty()) {
        if (!kind.optional().contains(name)) return true;
      } else if (!"ELEMENTS".equals(type)
          || !(named.orElseThrow() instanceof JsonArray(var names) && names.isEmpty())) {
        return true;
      }
    }
    return false;
  }

  /// A record's element fields are always outside the set of covered top-level references.
  private static boolean recordReference(Kind kind, Element element, String member) {
    var references =
        kind.fields().getOrDefault(member, List.of()).stream()
            .filter(field -> "ELEMENT".equals(field.type()))
            .toList();
    if (references.isEmpty()) return false;
    var written = element.members().get(member);
    if (written == null) return !kind.optional().contains(member);
    for (var raw : ((JsonArray) written.value()).elements()) {
      var fields = ((JsonObject) raw).members();
      for (var reference : references) {
        if (fields.containsKey(reference.name()) || !reference.optional()) return true;
      }
    }
    return false;
  }
}
