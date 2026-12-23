package org.assemblyengine.extension.api.lowering;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;

/// A straight line of cells from a point on one section of a sweep to a point on another, `step`
/// stations further along the path, laid at every `every`th station from `start`. Each line takes
/// the part of its slope band, turned the way it climbs.
///
/// Two cells of a line that climbs, or that runs slantwise, can meet at an edge or a corner alone,
/// and the cells of a plan hold each other up only where they share a face. A brace with joints
/// closes its lines: wherever two cells in a row share no face, a joint is laid in each cell of a
/// walk between them, no higher than the lower of the two. A joint never takes a cell that another
/// block of the sweep is in. Against a section of air it ranks by its own class and tag, which can
/// differ from those of its line, so a section that clears the space around a brace has to rank
/// below the joints too. A component that gives joints declares extension API 0.5.25 or later.
///
/// @param from the end at the brace's own station
/// @param to the end `step` stations on
/// @param step how many stations further along the path its end `to` is, back along the path when
///   negative and at the same station when 0
/// @param every how many stations from one line of the brace to the next, at least 1
/// @param start the station of its first line, at least 0
/// @param parts the part of each slope band
/// @param joints the part that closes a line of each slope band, empty for lines left as they are
public record Brace(
    End from, End to, long step, long every, long start, Parts parts, Optional<Parts> joints) {
  /// Checks the ends, the parts and the spacing.
  ///
  /// @throws NullPointerException when an end, the parts or the joints are null
  /// @throws IllegalArgumentException when `every` is below 1 or `start` below 0
  public Brace {
    Objects.requireNonNull(from, "a brace needs an end from");
    Objects.requireNonNull(to, "a brace needs an end to");
    Objects.requireNonNull(parts, "a brace needs parts");
    Objects.requireNonNull(joints, "a brace needs joints or none");
    if (every < 1) {
      throw new IllegalArgumentException("a brace's lines are every 1 or more stations");
    }
    if (start < 0) {
      throw new IllegalArgumentException("a brace starts at a station not below 0");
    }
  }

  /// A brace without joints. A component built against an earlier level links to this constructor
  /// by its descriptor, so it stays beside the canonical one.
  ///
  /// @param from the end at the brace's own station
  /// @param to the end `step` stations on
  /// @param step how many stations further along the path its end `to` is
  /// @param every how many stations from one line of the brace to the next, at least 1
  /// @param start the station of its first line, at least 0
  /// @param parts the part of each slope band
  /// @throws NullPointerException when an end or the parts are null
  /// @throws IllegalArgumentException when `every` is below 1 or `start` below 0
  public Brace(End from, End to, long step, long every, long start, Parts parts) {
    this(from, to, step, every, start, parts, Optional.empty());
  }

  /// An end of a brace: the place of the first section of a name at a station, moved across toward
  /// the station's right and up.
  ///
  /// @param section the name of the section
  /// @param across how many cells to the right of the section's place
  /// @param up how many cells above the section's place
  public record End(Name section, long across, long up) {
    /// Checks the name.
    ///
    /// @throws NullPointerException when the name is null
    public End {
      Objects.requireNonNull(section, "an end of a brace needs a section");
    }

    /// An end at the section's place itself.
    ///
    /// @param section the name of the section
    /// @throws NullPointerException when the name is null
    public End(Name section) {
      this(section, 0, 0);
    }
  }

  /// The part a brace's line takes for each slope band.
  ///
  /// @param flat for a line whose ends are at one height
  /// @param gentle for a line that rises less than half a cell a cell
  /// @param diagonal for a line that rises from half a cell to two cells a cell
  /// @param steep for a line that rises more than two cells a cell, or straight up
  public record Parts(Part flat, Part gentle, Part diagonal, Part steep) {
    /// Checks the parts.
    ///
    /// @throws NullPointerException when a part is null
    public Parts {
      Objects.requireNonNull(flat, "a brace needs a flat part");
      Objects.requireNonNull(gentle, "a brace needs a gentle part");
      Objects.requireNonNull(diagonal, "a brace needs a diagonal part");
      Objects.requireNonNull(steep, "a brace needs a steep part");
    }

    /// One part for every slope band.
    ///
    /// @param part the part
    /// @throws NullPointerException when the part is null
    public Parts(Part part) {
      this(part, part, part, part);
    }
  }
}
