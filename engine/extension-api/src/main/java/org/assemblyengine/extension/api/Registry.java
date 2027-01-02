package org.assemblyengine.extension.api;

/// Where a component registers what it adds to the kernel, during [Component#register]. Each
/// registration is one record passed to one method.
///
/// The registry refuses a registration by giving the load a finding, never by throwing, so a
/// component registers everything it has before the load reports, and a load with any finding
/// registers nothing. Each method throws only for a null argument, which is no registration, and
/// for a call once the component's `register` has returned, when the load has already reported.
public interface Registry {
  /// Registers an element kind.
  ///
  /// @param kind the element kind
  /// @throws NullPointerException when the kind is null
  /// @throws IllegalStateException when the component's `register` has returned
  void elementKind(ElementKind kind);

  /// Defines an aspect for this component. Kinds may claim it before this call. The registry checks
  /// each claim after all components have registered. A registry without aspect support refuses the
  /// call rather than silently dropping the definition.
  ///
  /// Requires extension API 0.5.32. Declare that level in `component.json`.
  ///
  /// @param aspect the named requirements on writable members
  /// @throws NullPointerException when the aspect is null
  /// @throws IllegalStateException when the component's `register` has returned
  /// @throws UnsupportedOperationException when this registry cannot register aspects
  default void aspect(Aspect aspect) {
    java.util.Objects.requireNonNull(aspect, "an aspect is null");
    throw new UnsupportedOperationException("this registry cannot register aspects");
  }

  /// Opens a socket owned by this component. Keep the returned view with the registered work and
  /// read it only after the load succeeds.
  ///
  /// @param <T> the exported interface
  /// @param socket the declaration exported by this component
  /// @return the offers for this load
  /// @throws NullPointerException when the socket is null
  /// @throws IllegalStateException when the component's `register` has returned
  /// @throws UnsupportedOperationException when this registry cannot register sockets
  /// @since 0.5.38
  default <T> Offers<T> socket(Socket<T> socket) {
    java.util.Objects.requireNonNull(socket, "a socket is null");
    throw new UnsupportedOperationException("this registry cannot register sockets");
  }

  /// Offers an implementation under a word unique within the socket. The socket may open later in
  /// the same load. A provider other than the owner must require the owner directly.
  ///
  /// @param <T> the exported interface
  /// @param socket the owner's declaration
  /// @param word the local name of the offer
  /// @param implementation the provider's implementation
  /// @throws NullPointerException when any argument is null
  /// @throws IllegalStateException when the component's `register` has returned
  /// @throws UnsupportedOperationException when this registry cannot register sockets
  /// @since 0.5.38
  default <T> void offer(Socket<T> socket, Name word, T implementation) {
    java.util.Objects.requireNonNull(socket, "a socket is null");
    java.util.Objects.requireNonNull(word, "an offer needs a word");
    java.util.Objects.requireNonNull(implementation, "an offer needs an implementation");
    throw new UnsupportedOperationException("this registry cannot register sockets");
  }

  /// Registers an element kind with a conservative bound for nearby peer queries. A registry
  /// without support for places registers the kind alone, so its elements count as near everything.
  ///
  /// @param kind the element kind
  /// @param place the bound in terms of its writable members
  /// @throws NullPointerException when the kind or place is null
  /// @throws IllegalStateException when the component's `register` has returned
  default void elementKind(ElementKind kind, PeerPlace place) {
    java.util.Objects.requireNonNull(place, "a peer place is null");
    elementKind(kind);
  }

  /// Registers a kind with a bound computed from its design and declared reference paths. A
  /// registry without this operation registers the kind alone, so its place is unknown.
  ///
  /// @param kind the element kind
  /// @param place the declared inputs and their calculation
  /// @throws NullPointerException when the kind or place is null
  /// @throws IllegalStateException when the component's `register` has returned
  default void elementKindWithReferencePlace(ElementKind kind, ReferencePlace place) {
    java.util.Objects.requireNonNull(place, "a reference place is null");
    elementKind(java.util.Objects.requireNonNull(kind, "an element kind is null"));
  }

  /// Registers a part kind, an element kind whose elements bind to a slot of a sweep.
  ///
  /// @param kind the part kind
  /// @throws NullPointerException when the kind is null
  /// @throws IllegalStateException when the component's `register` has returned
  void partKind(PartKind kind);

  /// Registers a block spelling for a records member. The kind and permitted parents may be
  /// registered later in the same call. A registry with no support for nested blocks keeps the
  /// ordinary records declaration alone.
  ///
  /// Requires extension API 0.5.31. Declare that level in `component.json` so an older engine
  /// refuses the component before registration.
  ///
  /// @param block the spelling and its inferred fields
  /// @throws NullPointerException when the block is null
  /// @throws IllegalStateException when the component's `register` has returned
  default void nestedBlock(NestedBlock block) {
    java.util.Objects.requireNonNull(block, "a nested block is null");
  }

  /// Registers a role of the component and gives it, named by the last segment of the component's
  /// id, a colon and the declared name.
  ///
  /// @param role the role as the component declares it
  /// @return the role, which the component's parts name, even when the load refuses it
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalStateException when the component's `register` has returned
  Role role(RoleDeclaration role);

  /// Declares a terminal-seam condition for the elements of an element kind of the component.
  ///
  /// @param condition the condition
  /// @throws NullPointerException when the condition is null
  /// @throws IllegalStateException when the component's `register` has returned
  void seamCondition(SeamCondition condition);

  /// Declares a captured-support condition for the cells of a role of the elements of an element
  /// kind of the component.
  ///
  /// @param condition the condition
  /// @throws NullPointerException when the condition is null
  /// @throws IllegalStateException when the component's `register` has returned
  void supportCondition(SupportCondition condition);

  /// Registers a rule for the elements of an element kind of the component.
  ///
  /// @param rule the rule
  /// @throws NullPointerException when the rule is null
  /// @throws IllegalStateException when the component's `register` has returned
  void rule(RuleDeclaration rule);

  /// Registers a finished-plan check. A problem blocks the plan and refuses no solve.
  ///
  /// @param rule the check, with a name distinct from every other rule of its kind
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalStateException when the component's `register` has returned
  /// @throws UnsupportedOperationException when this registry cannot register finished rules
  default void finishedRule(FinishedRuleDeclaration rule) {
    java.util.Objects.requireNonNull(rule);
    throw new UnsupportedOperationException("this registry cannot register finished rules");
  }

  /// Registers a report contributor for the elements of an element kind of the component.
  ///
  /// @param report the report contributor
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalStateException when the component's `register` has returned
  void report(ReportDeclaration report);

  /// Declares the component's one group of settings: values that hold for a whole assembly, which a
  /// assembly writes in a `settings` block named for the group.
  ///
  /// @param settings the group
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalStateException when the component's `register` has returned
  void settings(SettingsDeclaration settings);

  /// Declares how the component's elements are taken out of the world, once for the whole
  /// component. It may be declared before the element kind whose member it names, since the member
  /// is looked for when `register` returns. A component that declares none has its deleted elements
  /// released without a finding.
  ///
  /// @param takeOut the member, the value and the roles whose blocks count as built
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalStateException when the component's `register` has returned
  void takeOut(TakeOutDeclaration takeOut);
}
