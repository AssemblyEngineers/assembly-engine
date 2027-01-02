package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Offers;
import org.assemblyengine.extension.api.Socket;

/// Registers a component's tools, solvers and surveys within
/// [Authoring#register(AuthoringRegistry)]. Each is identified by component ID and declaration
/// name, with separate name spaces for tools, solvers and surveys.
public interface AuthoringRegistry {
  /// Opens a socket with an interface exported by this authoring part. Keep the view with the
  /// registered work and read it only after the whole load succeeds.
  ///
  /// @param <T> the public, non-sealed interface
  /// @param socket the declaration exported by this part
  /// @return the offers for this load
  /// @throws NullPointerException when the socket is null
  /// @throws IllegalStateException when registration has closed
  /// @throws UnsupportedOperationException when this registry cannot register sockets
  /// @since 0.2.23
  default <T> Offers<T> socket(Socket<T> socket) {
    Objects.requireNonNull(socket, "a socket is null");
    throw new UnsupportedOperationException("this registry cannot register sockets");
  }

  /// Offers an implementation under a word unique within the socket. The owner may open the socket
  /// later in the load. Other providers must require the owner directly.
  ///
  /// @param <T> the exported authoring interface
  /// @param socket the owner's declaration
  /// @param word the local name of the offer
  /// @param implementation the provider's implementation
  /// @throws NullPointerException when any argument is null
  /// @throws IllegalStateException when registration has closed
  /// @throws UnsupportedOperationException when this registry cannot register sockets
  /// @since 0.2.23
  default <T> void offer(Socket<T> socket, Name word, T implementation) {
    Objects.requireNonNull(socket, "a socket is null");
    Objects.requireNonNull(word, "an offer needs a word");
    Objects.requireNonNull(implementation, "an offer needs an implementation");
    throw new UnsupportedOperationException("this registry cannot register sockets");
  }

  /// Makes a tool available for its declared kinds.
  ///
  /// @param tool the capabilities and session factory to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the name is already registered or an engine-supplied
  ///   handle tool names an unknown kind or a member other than a box or positions member
  /// @throws IllegalStateException when registration has closed
  void tool(ToolDeclaration tool);

  /// Makes a solver available for its declared kinds.
  ///
  /// @param solver the supported kinds and callback to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the solver name is already registered
  /// @throws IllegalStateException when registration has closed
  void solver(SolverDeclaration solver);

  /// Makes a survey available, which starts from boxes in the world and not from an element.
  ///
  /// @param survey the settings and callback to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the survey name is already registered or the
  ///   presentation of a setting is refused
  /// @throws IllegalStateException when registration has closed
  /// @throws UnsupportedOperationException if this implementation does not support surveys
  /// @since 0.2.5
  default void survey(SurveyDeclaration survey) {
    Objects.requireNonNull(survey, "a survey needs a declaration");
    throw new UnsupportedOperationException("Surveys are not supported");
  }
}
