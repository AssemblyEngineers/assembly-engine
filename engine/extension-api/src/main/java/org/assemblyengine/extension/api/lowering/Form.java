package org.assemblyengine.extension.api.lowering;

import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// What a lowerer turns an element into: a shape of cells and what it gives them, a mark that other
/// elements' anchors name, a feature that their reads read, or a stretch of the element that needs
/// carrying and one that it carries.
public sealed interface Form {
  /// Gives every cell of a box one part.
  ///
  /// @param box the cells
  /// @param part what it gives each of them
  record Solid(Box box, Part part) implements Form {
    /// Checks the box and the part.
    ///
    /// @throws NullPointerException when either is null
    public Solid {
      Objects.requireNonNull(box, "a solid needs a box");
      Objects.requireNonNull(part, "a solid needs a part");
    }
  }

  /// Gives a part to the cells of a box whose blocks in the stored snapshot the fill may replace.
  ///
  /// @param box the candidate cells
  /// @param part what the fill gives each matching cell
  /// @param over the permitted snapshot block ids, regardless of their properties
  record GuardedSolid(Box box, Part part, List<String> over) implements Form {
    /// Checks the box and part and copies the permitted block ids.
    ///
    /// @throws NullPointerException when the box, part, list or one of its ids is null
    public GuardedSolid {
      Objects.requireNonNull(box, "a guarded solid needs a box");
      Objects.requireNonNull(part, "a guarded solid needs a part");
      over = List.copyOf(over);
    }
  }

  /// Clears every cell of a box to air that no element owns.
  ///
  /// @param box the cells
  record Clear(Box box) implements Form {
    /// Checks the box.
    ///
    /// @throws NullPointerException when the box is null
    public Clear {
      Objects.requireNonNull(box, "a clear needs a box");
    }
  }

  /// Declares a take at each of some positions of one [Cells] or [Stamp] form. At equal standing
  /// the element wins over the target there. Each position needs a cell the target sets. The plan
  /// checks the target and standing separately at each position.
  ///
  /// @param member a declaration equal to a single element member of the taker's own kind. Its
  ///   value, including a default, must name another element in the same assembly.
  /// @param positions the cells, or the offsets before rotation for a stamp, in [Position] order
  record Take(Member member, Set<Position> positions) {
    /// Checks the member type and copies the positions in cell order.
    ///
    /// @throws NullPointerException when the member, set or a position is null
    /// @throws IllegalArgumentException when the member is not of type [Member.Type#ELEMENT] or the
    ///   set is empty
    public Take {
      Objects.requireNonNull(member, "a take needs a member");
      if (member.type() != Member.Type.ELEMENT) {
        throw new IllegalArgumentException("a take needs a single element member");
      }

      var ordered = new TreeSet<Position>();
      for (Position position : positions) {
        ordered.add(Objects.requireNonNull(position, "a take needs a position"));
      }
      if (ordered.isEmpty()) {
        throw new IllegalArgumentException("a take needs at least one position");
      }
      positions = Collections.unmodifiableSortedSet(new TreeSet<>(ordered));
    }
  }

  /// Gives each of some cells a part of its own.
  ///
  /// @param parts what it gives each cell, by position, iterating in ascending order of y, then z,
  ///   then x, whatever order the map it was made from iterates in
  /// @param takes the declarations for these cells, in order of first occurrence
  record Cells(Map<Position, Part> parts, List<Take> takes) implements Form {
    /// Copies the parts and checks the takes against their positions.
    ///
    /// @throws NullPointerException when the map, a position, a part, the list or a take is null
    /// @throws IllegalArgumentException when a take names a position outside the form
    public Cells {
      parts = Collections.unmodifiableSortedMap(new TreeMap<>(inCellOrder(parts)));
      takes = List.copyOf(checkedTakes(parts, takes));
    }

    /// Gives each cell its part without declaring any takes.
    ///
    /// @param parts the parts by position
    /// @throws NullPointerException when the map, a position or a part is null
    public Cells(Map<Position, Part> parts) {
      this(parts, List.of());
    }
  }

  /// Publishes a position under a name, for the anchors of other elements to name. It gives no cell
  /// anything.
  ///
  /// @param name the mark's name
  /// @param at where the mark is
  record Mark(Name name, Anchor at) implements Form {
    /// Checks the name and the anchor.
    ///
    /// @throws NullPointerException when either is null
    public Mark {
      Objects.requireNonNull(name, "a mark needs a name");
      Objects.requireNonNull(at, "a mark needs an anchor");
    }
  }

  /// Gives parts at offsets from an origin, turned with their content by quarter turns clockwise
  /// seen from above.
  ///
  /// @param origin the anchor the offsets are from
  /// @param turns how many quarter turns, from 0 to 3
  /// @param parts what it gives each cell, by its offset from the origin before the turns,
  ///   iterating in ascending order of y, then z, then x, whatever order the map it was made from
  ///   iterates in
  /// @param takes the declarations by offset before the turns, in order of first occurrence. Each
  ///   copy carries its takes to the positions where the corresponding parts land.
  record Stamp(Anchor origin, int turns, Map<Position, Part> parts, List<Take> takes)
      implements Form {
    /// Checks the origin and the turns, copies the parts and checks the takes against their
    /// offsets.
    ///
    /// @throws NullPointerException when the origin, map, offset, part, list or a take is null
    /// @throws IllegalArgumentException when the turns are below 0 or above 3 or a take names an
    ///   offset outside the form
    public Stamp {
      Objects.requireNonNull(origin, "a stamp needs an origin");
      parts = Collections.unmodifiableSortedMap(new TreeMap<>(inCellOrder(parts)));

      if (turns < 0 || turns > 3) {
        throw new IllegalArgumentException("a stamp turns 0 to 3 times, not " + turns);
      }
      takes = List.copyOf(checkedTakes(parts, takes));
    }

    /// Stamps the parts without declaring any takes.
    ///
    /// @param origin the anchor the offsets are from
    /// @param turns how many quarter turns, from 0 to 3
    /// @param parts the parts by offset before the turns
    /// @throws NullPointerException when the origin, map, offset or a part is null
    /// @throws IllegalArgumentException when the turns are below 0 or above 3
    public Stamp(Anchor origin, int turns, Map<Position, Part> parts) {
      this(origin, turns, parts, List.of());
    }
  }

  /// Lays a profile along a path, one leg from each anchor to the next, with slots along the path
  /// that part elements bind to. The legs are straight, and a radius above 0 at an anchor rounds
  /// the corner there with an arc of that many cells. A walked sweep is laid one face at a time
  /// along its line, whatever its radii, and a segmented one by the straight segments from anchor
  /// to anchor. A sweep with keys has the profile its keys give at each station in place of a fixed
  /// one, and its braces are lines between the places of its sections.
  ///
  /// @param path the anchors, at least two
  /// @param radii the radius of the arc at each anchor of the path, 0 for a sharp corner and for
  ///   the first and the last anchor
  /// @param laying how the path is laid
  /// @param profile the sections laid beside and above each cell of the path, empty when the sweep
  ///   has keys
  /// @param slots the named places along the path that part elements bind to
  /// @param keys the profile at places along the path, empty for a fixed profile
  /// @param braces the lines between the places of sections
  record Sweep(
      List<Anchor> path,
      List<Long> radii,
      Path.Laying laying,
      List<Section> profile,
      List<Slot> slots,
      List<Key> keys,
      List<Brace> braces)
      implements Form {
    /// Copies the path, the radii, the profile, the slots, the keys and the braces, and checks the
    /// path, the radii, the laying and that the profile is given one way.
    ///
    /// @throws NullPointerException when a list, an anchor, a radius, a section, a slot, a key or a
    ///   brace, or the laying, is null
    /// @throws IllegalArgumentException when the path has fewer than two anchors, the radii differ
    ///   in number from the anchors, a radius is below 0, the first or the last radius is not 0,
    ///   the sweep is segmented with a radius above 0, or both the profile and the keys hold
    ///   something
    public Sweep {
      path = List.copyOf(path);
      radii = List.copyOf(radii);
      Objects.requireNonNull(laying, "a sweep needs a laying");
      profile = List.copyOf(profile);
      slots = List.copyOf(slots);
      keys = List.copyOf(keys);
      braces = List.copyOf(braces);

      if (!profile.isEmpty() && !keys.isEmpty()) {
        throw new IllegalArgumentException("a sweep's profile is fixed or keyed, not both");
      }

      if (path.size() < 2) {
        throw new IllegalArgumentException("a sweep's path needs two anchors, not " + path.size());
      }

      if (radii.size() != path.size()) {
        throw new IllegalArgumentException(
            "a sweep needs a radius for each of its "
                + path.size()
                + " anchors, not "
                + radii.size());
      }

      if (radii.stream().anyMatch(radius -> radius < 0)) {
        throw new IllegalArgumentException("a sweep's radius is not below 0");
      }

      if (radii.getFirst() != 0 || radii.getLast() != 0) {
        throw new IllegalArgumentException("a sweep's first and last radius are 0");
      }

      if (laying == Path.Laying.SEGMENTED && radii.stream().anyMatch(radius -> radius > 0)) {
        throw new IllegalArgumentException("a segmented sweep has no arcs, so no radius above 0");
      }
    }

    /// A sweep with a fixed profile and no braces.
    ///
    /// @param path the anchors, at least two
    /// @param radii the radius of the arc at each anchor of the path
    /// @param laying how the path is laid
    /// @param profile the sections laid beside and above each cell of the path
    /// @param slots the named places along the path that part elements bind to
    /// @throws NullPointerException when a list, an anchor, a radius, a section or a slot, or the
    ///   laying, is null
    /// @throws IllegalArgumentException when the path or the radii are refused as by the canonical
    ///   constructor
    public Sweep(
        List<Anchor> path,
        List<Long> radii,
        Path.Laying laying,
        List<Section> profile,
        List<Slot> slots) {
      this(path, radii, laying, profile, slots, List.of(), List.of());
    }

    /// A sweep laid walked when a radius is above 0 and segmented otherwise.
    ///
    /// @param path the anchors, at least two
    /// @param radii the radius of the arc at each anchor of the path
    /// @param profile the sections laid beside and above each cell of the path
    /// @param slots the named places along the path that part elements bind to
    /// @throws NullPointerException when a list, an anchor, a radius, a section or a slot is null
    /// @throws IllegalArgumentException when the path or the radii are refused as by the canonical
    ///   constructor
    public Sweep(List<Anchor> path, List<Long> radii, List<Section> profile, List<Slot> slots) {
      this(path, radii, layingOf(radii), profile, slots);
    }

    /// A sweep whose corners are all sharp.
    ///
    /// @param path the anchors, at least two
    /// @param profile the sections laid beside and above each cell of the path
    /// @param slots the named places along the path that part elements bind to
    /// @throws NullPointerException when a list, an anchor, a section or a slot is null
    /// @throws IllegalArgumentException when the path has fewer than two anchors
    public Sweep(List<Anchor> path, List<Section> profile, List<Slot> slots) {
      this(path, sharp(path), profile, slots);
    }

    /// A sweep with sharp corners and no slots.
    ///
    /// @param path the anchors, at least two
    /// @param profile the sections laid beside and above each cell of the path
    /// @throws NullPointerException when a list, an anchor or a section is null
    /// @throws IllegalArgumentException when the path has fewer than two anchors
    public Sweep(List<Anchor> path, List<Section> profile) {
      this(path, profile, List.of());
    }

    /// The laying of a sweep made without one: walked when a radius is above 0.
    private static Path.Laying layingOf(List<Long> radii) {
      return Objects.requireNonNull(radii, "a sweep needs radii").stream()
              .anyMatch(radius -> radius > 0)
          ? Path.Laying.WALKED
          : Path.Laying.SEGMENTED;
    }

    /// A radius of 0 for each anchor.
    private static List<Long> sharp(List<Anchor> path) {
      return Collections.nCopies(Objects.requireNonNull(path, "a sweep needs a path").size(), 0L);
    }
  }

  /// Gives a part to each cell of a box's columns from the box's top down to the ground, which it
  /// leaves as it is.
  ///
  /// Columns that stand are ground to a later plan and set no cell then. So a [Span] over columns
  /// alone asks for nothing once they stand. Columns of a block other than air let their element
  /// carry whatever cells they set, as [Carrier] says.
  ///
  /// @param box the cells
  /// @param part what it gives each of them above the ground
  /// @param passes the resource ids of the blocks the ground read passes as if they were air
  record Columns(Box box, Part part, List<String> passes) implements Form {
    /// Checks the box and the part, and copies the blocks.
    ///
    /// @throws NullPointerException when the box, the part, the list or a block in it is null
    public Columns {
      Objects.requireNonNull(box, "a columns needs a box");
      Objects.requireNonNull(part, "a columns needs a part");
      passes = List.copyOf(passes);
    }
  }

  /// Clears each cell of a box whose block in the stored snapshot is one of some blocks.
  ///
  /// @param box the cells
  /// @param blocks the resource ids of the blocks it clears
  record Removal(Box box, List<String> blocks) implements Form {
    /// Checks the box and copies the blocks.
    ///
    /// @throws NullPointerException when the box, the list or a block in it is null
    public Removal {
      Objects.requireNonNull(box, "a removal needs a box");
      blocks = List.copyOf(blocks);
    }
  }

  /// Marks a seam of the element without setting a cell: the cell one step from a cell the
  /// element's forms set, toward a side. A seam condition of the element's kind tests that cell, as
  /// it tests the cell past each end of a sweep. The position must be a cell the element's other
  /// forms set, and the cell one step toward the side must not be one.
  ///
  /// @param at the cell the element ends at
  /// @param facing the side the element faces there, away from its own cells
  record Terminal(Position at, Side facing) implements Form {
    /// Checks the position and the side.
    ///
    /// @throws NullPointerException when either is null
    public Terminal {
      Objects.requireNonNull(at, "a terminal needs a position");
      Objects.requireNonNull(facing, "a terminal needs a side");
    }
  }

  /// Publishes the value of a feature the element kind declares, for the reads of other elements.
  /// It gives no cell anything.
  ///
  /// @param name the feature's name
  /// @param value its value, of the type the kind declares the feature with
  record Feature(Name name, Value value) implements Form {
    /// Checks the name and the value.
    ///
    /// @throws NullPointerException when either is null
    public Feature {
      Objects.requireNonNull(name, "a feature needs a name");
      Objects.requireNonNull(value, "a feature needs a value");
    }
  }

  /// Says that the element's cells inside a box stand on nothing of their own, so another element
  /// has to carry them. It sets no cell and takes none from another form.
  ///
  /// The box must hold at least one cell that the element's forms can set, counted before an `owns`
  /// block drops any role: a [Solid], a [Clear], a [GuardedSolid], [Columns] and a [Removal] can
  /// set every cell of their box, whatever stands there, and the other forms the cells they give. A
  /// box that holds none is a mistake of the lowerer, which the plan reports and no `downgrade`
  /// block lifts.
  ///
  /// In the plan, each cell of the box that the element has must lie in the box of a [Carrier] that
  /// names the element. It has the cells its forms set and it owns, alone or with another element,
  /// and those a [GuardedSolid] of it leaves as they stand, when the solid's block is not air, no
  /// other form or element sets the cell to another block, no element of a higher standing than the
  /// solid's part sets it and no elements conflict over it. The plan reports the cells that no
  /// carrier holds, once for each label, so boxes with one label are one stretch and their order
  /// changes nothing. Which cells the element has can differ from one plan to the next, which does
  /// not matter where the box of a carrier that counts holds the whole of this box.
  ///
  /// Decide where the element needs carrying from its solved data or its members, never from what
  /// stands in the world. Deleting an element from a design releases its cells and leaves their
  /// blocks standing, so a carrier that the design no longer has can still look like support. The
  /// plan reads no block to judge a span for the same reason.
  ///
  /// @param box where the element needs carrying
  /// @param label which stretch it is, in the component's words, printed after the finding's
  ///   message: 1 to 200 code points with no line break
  record Span(Box box, String label) implements Form {
    /// Checks the box and the label.
    ///
    /// @throws NullPointerException when either is null
    /// @throws IllegalArgumentException when the label is empty, over 200 code points or has a line
    ///   break
    public Span {
      Objects.requireNonNull(box, "a span needs a box");
      Objects.requireNonNull(label, "a span needs a label");

      if (label.isEmpty()
          || label.codePointCount(0, label.length()) > 200
          || label.indexOf('\n') >= 0
          || label.indexOf('\r') >= 0) {
        throw new IllegalArgumentException(
            "a span's label has 1 to 200 code points and no line break");
      }
    }
  }

  /// Says that this element carries another inside a box. It sets no cell and takes none from
  /// another form, and the named element reads nothing from it.
  ///
  /// The cells of the named element's spans that lie in the box are carried, as long as this
  /// element is in the plan and either has a block of its own there, a cell it has, as [Span] says,
  /// that holds a block other than air, or returns [Columns] of a block other than air under a role
  /// its `owns` block keeps. Such columns count whatever cells they set, since that depends on the
  /// ground. Without them, an element that only clears cells, by a [GuardedSolid] of air too, one
  /// whose `owns` block drops every part it builds and one whose every block another element
  /// replaces carry nothing. An element does not carry itself, and a name that no element of the
  /// assembly has carries nothing.
  ///
  /// Decide what the element carries from its solved data or its members, never from what stands in
  /// the world, which can still hold the blocks of an element that the design no longer has.
  ///
  /// @param element the name of the element carried
  /// @param box where it is carried
  record Carrier(Name element, Box box) implements Form {
    /// Checks the name and the box.
    ///
    /// @throws NullPointerException when either is null
    public Carrier {
      Objects.requireNonNull(element, "a carrier needs an element");
      Objects.requireNonNull(box, "a carrier needs a box");
    }
  }

  /// Keep overlapping declarations for the plan to check after resolving the members. Two different
  /// members can name the same target.
  private static Set<Take> checkedTakes(Map<Position, Part> parts, List<Take> takes) {
    var distinct = new LinkedHashSet<Take>();
    for (Take take : takes) {
      if (!parts.keySet().containsAll(take.positions())) {
        throw new IllegalArgumentException("a take needs a part at each of its positions");
      }
      distinct.add(take);
    }
    return distinct;
  }

  /// Collects parts by position into ascending order of y, then z, then x, the order of a plan's
  /// cell files. A hash map iterates in an order that differs from one run to the next, so whatever
  /// walks the copy, such as a check that stops at the first bad part, walks it the same way every
  /// run.
  private static SortedMap<Position, Part> inCellOrder(Map<Position, Part> parts) {
    Objects.requireNonNull(parts, "the parts need a map");

    var ordered =
        new TreeMap<Position, Part>(
            Comparator.comparingLong(Position::y)
                .thenComparingLong(Position::z)
                .thenComparingLong(Position::x));

    for (var entry : parts.entrySet()) {
      ordered.put(
          Objects.requireNonNull(entry.getKey(), "a part needs a position"),
          Objects.requireNonNull(entry.getValue(), "a position needs a part"));
    }

    return ordered;
  }
}
