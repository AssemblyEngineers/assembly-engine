package org.assemblyengine.extension.api;

import java.util.List;
import java.util.Optional;

/// The offers for one socket in one load. Only read this view after the entire load succeeds.
/// Reading during registration gives the load a finding.
///
/// @param <T> the interface exported by the socket's owner
/// @since 0.5.38
public interface Offers<T> {
  /// Lists the words available in the selected lock.
  ///
  /// @return the immutable list of offered words in code point order, possibly empty
  List<Name> words();

  /// Looks up one word in this socket.
  ///
  /// @param word the name to look up
  /// @return the implementation offered under that word, or an empty optional if absent
  /// @throws NullPointerException when the word is null
  Optional<T> find(Name word);
}
