package org.assemblyengine.engine.render.asset;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

/// One element of a model, a box with a face for each side the model draws, as the model gives it:
/// the numbers are exact and the faces keep the order of the file.
///
/// @param from the corner of the box with the smallest coordinates, three numbers in sixteenths of
///   a block
/// @param to the opposite corner, three numbers
/// @param shade whether the light of the side each face looks toward falls on it: the element's
///   `shade`, true when the model gives none
/// @param rotation the turn of the element about an axis, or none
/// @param faces the faces by the name the model gives, in file order
/// @param inRange whether every number of the element that a scene tile works out a vertex or a
///   texture coordinate from is in the range [ModelNumbers] gives, as written: its `from` and `to`,
///   its rotation's `origin` and the `uv` of each face. A render draws the element either way.
public record ModelElement(
    List<AssetJson.Num> from,
    List<AssetJson.Num> to,
    boolean shade,
    Rotation rotation,
    SequencedMap<String, Face> faces,
    boolean inRange) {
  /// Copies the lists and the faces.
  public ModelElement {
    from = List.copyOf(from);
    to = List.copyOf(to);
    faces = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(faces));
  }

  /// The turn of an element about an axis: none, or the `rotation` member of the element.
  public sealed interface Rotation permits None, About {}

  /// The element has no `rotation` member.
  public record None() implements Rotation {}

  /// The element turns about an axis.
  ///
  /// @param origin the point the element turns about, three numbers
  /// @param axis the axis as the model gives it, `x`, `y` or `z` in either case
  /// @param angle the angle in degrees, one of -45, -22.5, 0, 22.5 and 45
  /// @param rescale whether the element is scaled to keep its size on the turned faces
  public record About(List<AssetJson.Num> origin, String axis, AssetJson.Num angle, boolean rescale)
      implements Rotation {
    /// Copies the origin.
    public About {
      origin = List.copyOf(origin);
    }
  }

  /// One face of an element. A member the model leaves out is the empty list, the empty string, 0
  /// and -1 (the game's own values for a tint that is not used), so a face has no absent value.
  ///
  /// @param texture the name of the archive entry that holds the face's texture, after replacing
  ///   any variable
  /// @param resource the texture as the resource that entry holds, in its full `ns:path` form,
  ///   which a scene tile names it by
  /// @param uv the four numbers of the `uv` member, or empty when the model gives none
  /// @param cullface the side the face is hidden against, or empty when the model gives none
  /// @param rotation the turn of the texture in degrees as the model gives it, 0 when it gives none
  /// @param tintindex the index of the tint, -1 when the model gives none
  public record Face(
      String texture,
      String resource,
      List<AssetJson.Num> uv,
      String cullface,
      int rotation,
      int tintindex) {
    /// Copies the uv.
    public Face {
      uv = List.copyOf(uv);
    }
  }
}
