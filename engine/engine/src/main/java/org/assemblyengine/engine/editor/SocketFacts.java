package org.assemblyengine.engine.editor;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.extension.api.Name;

/// One checked opening, including an empty socket. Only the identity and word providers cross
/// registrations. The two sides can use unrelated interfaces for the same socket.
public record SocketFacts(String owner, Name name, Map<Name, String> providers) {
  /// A missing capture requires replay. A checked batch can contain no openings at all.
  public record Batch(Optional<List<SocketFacts>> openings) {
    public static final Batch UNAVAILABLE = new Batch(Optional.empty());

    /// Keep the registration order independently of the caller.
    public Batch {
      openings = openings.map(List::copyOf);
    }

    /// Retain the checked openings of one owner for a captured component.
    public Batch forOwner(String owner) {
      return new Batch(
          openings.map(
              facts -> facts.stream().filter(socket -> socket.owner().equals(owner)).toList()));
    }
  }

  /// Each word belongs to exactly one component in a successful registration.
  public SocketFacts {
    Objects.requireNonNull(owner, "a socket needs an owner");
    Objects.requireNonNull(name, "a socket needs a name");
    providers = Map.copyOf(providers);
    if (!Forms.COMPONENT_ID.matcher(owner).matches()
        || providers.values().stream().anyMatch(id -> !Forms.COMPONENT_ID.matcher(id).matches())) {
      throw new IllegalArgumentException("a socket needs component ids");
    }
  }
}
