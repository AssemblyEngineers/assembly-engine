package org.assemblyengine.authoring.api;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A question about the design around a target or a returned peer. The engine checks the subject's
/// identity when the solver asks the question.
///
/// @param subject the target or a peer from the same view as the question. Use [Problem#element()]
///   for the captured design and [ProposedView#element()] for the edited design.
/// @param component the component that declares the related kind
/// @param kind the related kind
/// @param reference the top-level member of type `ELEMENT` or `ELEMENTS` that connects them
/// @param members the distinct members of the related kind to read as written
/// @since 0.2.13
public record DesignLink(
    Element subject, String component, Name kind, Name reference, List<Name> members) {
  /// Copies the members in name order, so the same question has one answer.
  public DesignLink {
    Objects.requireNonNull(subject, "a design question needs a subject");
    Objects.requireNonNull(component, "a design question needs a component");
    Objects.requireNonNull(kind, "a design question needs a kind");
    Objects.requireNonNull(reference, "a design question needs a reference");
    members = List.copyOf(members);
    if (Set.copyOf(members).size() != members.size()) {
      throw new IllegalArgumentException("a design question asks for a member twice");
    }
    members = members.stream().sorted(Comparator.comparing(Name::text)).toList();
  }
}
