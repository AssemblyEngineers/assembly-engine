package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;

/// Design questions on the exact member edit passed to [Problem#proposed]. Only this view's target
/// and returned peers may serve as subjects here. The engine checks these answers at offer and
/// acceptance and replays them on the accepted design.
///
/// @since 0.2.13
public interface ProposedView {
  /// The edited target, with the same design-only access as a peer.
  ///
  /// @return the target with the proposed member values
  Element element();

  /// Uses the edited target's full declared place and reach. An unknown place includes every other
  /// element of the requested kind in the solver's component.
  ///
  /// @param kind the peer kind in the solver's component
  /// @return the matching peers in name order, excluding the target
  List<Element> peersNear(Name kind);

  /// Uses the supplied raw boxes with the edited target's reach, as in
  /// [Problem#peersNear(Name,List)].
  ///
  /// @param kind the peer kind in the solver's component
  /// @param boxes the unexpanded boxes to search
  /// @return the matching peers in name order, excluding the target
  List<Element> peersNear(Name kind, List<Box> boxes);

  /// Uses a peer returned by this view as the subject of [Problem#peersNear(Element,Name)]. The
  /// answer can include the target with its edited digest.
  ///
  /// @param subject a peer returned by this view
  /// @param kind the peer kind in the solver's component
  /// @return the matching peers in name order, excluding the subject
  List<Element> peersNear(Element subject, Name kind);

  /// Asks [Problem#peersAtEnds(Name)] on the edited target. The engine guards the proposal and
  /// checks this answer on the edited design.
  ///
  /// @param member the top-level position list member
  /// @return immutable restricted peers once each in code point name order
  /// @throws NullPointerException for a null member
  /// @throws IllegalArgumentException for an unregistered kind or an invalid member
  /// @throws UnsupportedOperationException if the implementation lacks end queries
  /// @since 0.2.15
  default List<Element> peersAtEnds(Name member) {
    Objects.requireNonNull(member, "member");
    throw new UnsupportedOperationException("Peer end queries are not supported");
  }

  /// Asks [Problem#peersAtEnds(Element,Name)] from a peer of this view, excluding the edited
  /// target.
  ///
  /// @param subject an actual peer returned in this view, other than the target
  /// @param member the top-level position list member
  /// @return immutable restricted peers once each in code point name order
  /// @throws NullPointerException for a null argument
  /// @throws IllegalArgumentException for a foreign subject, unregistered kind or invalid member
  /// @throws UnsupportedOperationException if the implementation lacks end queries
  /// @since 0.2.15
  default List<Element> peersAtEnds(Element subject, Name member) {
    Objects.requireNonNull(subject, "subject");
    Objects.requireNonNull(member, "member");
    throw new UnsupportedOperationException("Peer end queries are not supported");
  }

  /// Reads the incoming rows of [Problem#incoming] on this view's design.
  ///
  /// @param link the subject, reference and requested members
  /// @return the matching rows in name order
  List<DesignRow> incoming(DesignLink link);

  /// Reads the outgoing rows of [Problem#outgoing] on this view's design.
  ///
  /// @param link the subject, reference and requested members
  /// @return the matching rows in reference order, including repetitions
  List<DesignRow> outgoing(DesignLink link);
}
