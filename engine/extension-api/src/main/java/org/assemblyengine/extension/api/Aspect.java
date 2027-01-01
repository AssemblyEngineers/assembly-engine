package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/// A promise about the writable members a kind declares. Requires extension API 0.5.32.
///
/// A claim guarantees member names and types. It does not guarantee that an element supplies
/// optional values, that a value is usable for a particular purpose, or that two values agree. The
/// reader checks those conditions. A matching declaration alone never implies a claim.
///
/// @param id the defining component and its local name for the aspect
/// @param needs the top-level members the kind must declare, each named once
public record Aspect(Id id, List<Need> needs) {
  /// Copies the declaration. The registry checks that it has at least one distinct need.
  public Aspect {
    Objects.requireNonNull(id, "an aspect needs an id");
    needs = List.copyOf(needs);
  }

  /// An aspect's identity, independent of the class loader or the shape of the declaration.
  /// Requires extension API 0.5.32.
  ///
  /// @param component the full defining component id from `component.json`
  /// @param name the local aspect name
  public record Id(String component, Name name) {
    private static final Pattern COMPONENT =
        Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

    /// Checks the owner id and requires a local name.
    public Id {
      Objects.requireNonNull(name, "an aspect needs a name");
      if (!COMPONENT.matcher(component).matches()) {
        throw new IllegalArgumentException("an aspect needs a valid component id");
      }
    }
  }

  /// One top-level member declaration an aspect requires. Requires extension API 0.5.32.
  ///
  /// @param member the member name
  /// @param type the exact declared type
  public record Need(Name member, Member.Type type) {
    /// Requires both the name and the type.
    public Need {
      Objects.requireNonNull(member, "an aspect need must name a member");
      Objects.requireNonNull(type, "an aspect need must name a type");
    }
  }
}
