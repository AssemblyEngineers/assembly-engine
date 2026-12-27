package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A written key that narrows a creation condition or review report. A local name is compared as a
/// word within this question only.
///
/// @param member the name of an INTEGER or local NAME member
/// @param value the integer or word the member must hold
/// @since 0.2.13
public record DesignKey(Name member, DesignValue value) {
  /// Checks the key's shape. The engine checks the member declaration when the solver asks.
  public DesignKey {
    Objects.requireNonNull(member);
    Objects.requireNonNull(value);
    if (!(value instanceof DesignValue.IntegerValue || value instanceof DesignValue.Word)) {
      throw new IllegalArgumentException("a design key needs an integer or a local name");
    }
  }
}
