package org.assemblyengine.extension.api.read;

import java.util.Objects;
import org.assemblyengine.extension.api.space.Box;

/// The value of a feature: a box, an integer or a resource id, for a feature an element kind
/// declares with the member type `BOX`, `INTEGER` or `RESOURCE_ID`.
public sealed interface Value {
  /// A value of type `BOX`.
  ///
  /// @param box the box
  record OfBox(Box box) implements Value {
    /// Checks the box.
    ///
    /// @throws NullPointerException when the box is null
    public OfBox {
      Objects.requireNonNull(box, "a box value needs a box");
    }
  }

  /// A value of type `INTEGER`.
  ///
  /// @param integer the integer
  record OfInteger(long integer) implements Value {}

  /// A value of type `RESOURCE_ID`.
  ///
  /// @param resourceId the resource id
  record OfResourceId(String resourceId) implements Value {
    /// Checks the resource id.
    ///
    /// @throws NullPointerException when the resource id is null
    public OfResourceId {
      Objects.requireNonNull(resourceId, "a resource id value needs a resource id");
    }
  }
}
