package org.assemblyengine.extension.api.lowering;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;

/// What a form gives a cell: content under a role, with a tag that orders it among contributions of
/// one class. Only a part whose role is of class [SpatialClass#EARTH] declares a firmness.
///
/// A part may also carry a payload text, the values a design sets in the block entity data of its
/// block. The plan judges the text against the block and its block pack family, so a part holds it
/// whatever its block is.
///
/// @param role the role the content is owned under
/// @param tag what orders the part among contributions of its class, compared by code point
/// @param content the content it gives each cell
/// @param firmness the firmness of an `earth` part, empty for every other
/// @param payload the payload text of the part, empty for a part that gives none
public record Part(
    Role role,
    String tag,
    BlockState content,
    Optional<Firmness> firmness,
    Optional<String> payload) {
  /// Checks the part.
  ///
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalArgumentException when the firmness is present for a role that is not of class
  ///   `earth`, or empty for one that is
  public Part {
    Objects.requireNonNull(role, "a part needs a role");
    Objects.requireNonNull(tag, "a part needs a tag");
    Objects.requireNonNull(content, "a part needs content");
    Objects.requireNonNull(firmness, "a part needs a firmness or none");
    Objects.requireNonNull(payload, "a part needs a payload text or none");

    boolean earth = role.spatialClass() == SpatialClass.EARTH;
    if (earth != firmness.isPresent()) {
      throw new IllegalArgumentException(
          "an earth part, and only one, declares a firmness: " + role.name().text());
    }
  }

  /// A part with no payload text. A component built against an earlier level links to this
  /// constructor by its descriptor, which takes the firmness as an `Optional`, so it stays beside
  /// the canonical one.
  ///
  /// @param role the role the content is owned under
  /// @param tag what orders the part among contributions of its class
  /// @param content the content it gives each cell
  /// @param firmness the firmness of an `earth` part, empty for every other
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalArgumentException when the firmness is present for a role that is not of class
  ///   `earth`, or empty for one that is
  public Part(Role role, String tag, BlockState content, Optional<Firmness> firmness) {
    this(role, tag, content, firmness, Optional.empty());
  }

  /// A part of a role that is not of class `earth`.
  ///
  /// @param role the role, not of class `earth`
  /// @param tag the tag
  /// @param content the content
  /// @return the part
  /// @throws IllegalArgumentException when the role is of class `earth`
  public static Part of(Role role, String tag, BlockState content) {
    return new Part(role, tag, content, Optional.empty());
  }

  /// A part of a role of class `earth`.
  ///
  /// @param role the role, of class `earth`
  /// @param tag the tag
  /// @param content the content
  /// @param firmness whether the earth is firm or yielding
  /// @return the part
  /// @throws IllegalArgumentException when the role is not of class `earth`
  public static Part earth(Role role, String tag, BlockState content, Firmness firmness) {
    return new Part(role, tag, content, Optional.of(firmness));
  }

  /// A part of a role that is not of class `earth`, with the payload text of the data a design sets
  /// in its block's block entity.
  ///
  /// @param role the role, not of class `earth`
  /// @param tag the tag
  /// @param content the content
  /// @param payload the payload text, a compound written as the plan reads it
  /// @return the part
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalArgumentException when the role is of class `earth`
  public static Part withPayload(Role role, String tag, BlockState content, String payload) {
    Objects.requireNonNull(payload, "a part needs a payload text");
    return new Part(role, tag, content, Optional.empty(), Optional.of(payload));
  }
}
