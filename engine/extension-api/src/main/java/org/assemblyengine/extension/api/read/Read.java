package org.assemblyengine.extension.api.read;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;

/// What an element kind declares its lowerer reads of the element one of its element members names.
public sealed interface Read {
  /// The element member that names the element the read is of.
  ///
  /// @return the member's name
  Name member();

  /// A read of a feature the element publishes.
  ///
  /// @param member the element member that names the element
  /// @param feature the feature's name
  record OfFeature(Name member, Name feature) implements Read {
    /// Checks the names.
    ///
    /// @throws NullPointerException when either is null
    public OfFeature {
      Objects.requireNonNull(member, "a feature read needs a member");
      Objects.requireNonNull(feature, "a feature read needs a feature");
    }
  }

  /// A read of the cells the element sets under a role.
  ///
  /// @param member the element member that names the element
  /// @param role the role's name
  record OfFacet(Name member, RoleName role) implements Read {
    /// Checks the names.
    ///
    /// @throws NullPointerException when either is null
    public OfFacet {
      Objects.requireNonNull(member, "a facet read needs a member");
      Objects.requireNonNull(role, "a facet read needs a role");
    }
  }

  /// A read of the cells that the composition across elements awards the element under a role, once
  /// every element that does not read this way has been lowered.
  ///
  /// @param member the element member that names the element
  /// @param role the role's name
  record OfComposedFacet(Name member, RoleName role) implements Read {
    /// Checks the names.
    ///
    /// @throws NullPointerException when either is null
    public OfComposedFacet {
      Objects.requireNonNull(member, "a composed facet read needs a member");
      Objects.requireNonNull(role, "a composed facet read needs a role");
    }
  }

  /// A read of the digest of the element, which `Element.digestOf` answers. The element's lowerer
  /// is called after the lowerer of each element the member names, as for any read, though the
  /// digest needs none of their output.
  ///
  /// @param member the element member that names the element
  /// @param required the solved member that must be current on every named element before solving
  record OfDigest(Name member, Optional<Name> required) implements Read {
    /// Checks the name.
    ///
    /// @throws NullPointerException when it is null
    public OfDigest {
      Objects.requireNonNull(member, "a digest read needs a member");
      Objects.requireNonNull(required, "a digest read needs a requirement or an empty optional");
    }

    /// Reads a digest without imposing a solve prerequisite.
    ///
    /// @param member the element member that names the element
    public OfDigest(Name member) {
      this(member, Optional.empty());
    }

    /// Requires a current answer before starting any solver of this kind.
    ///
    /// @param member the element member that names the element
    /// @param required the solved member that must be current on every named element
    public OfDigest(Name member, Name required) {
      this(member, Optional.of(required));
    }
  }
}
