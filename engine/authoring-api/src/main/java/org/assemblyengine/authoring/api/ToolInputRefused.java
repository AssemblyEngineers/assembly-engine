package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;

/// Signals an ordinary refusal from a pick, numeric range, preview or gesture callback. Throw this
/// before mutating the session. The engine retains its previous state and accepts later input. A
/// refusal made with a text gives it to the client, which shows it as plain text.
public final class ToolInputRefused extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /// The most code points a text may hold, the limit of a lowering refusal's message.
  private static final int MAX_TEXT = 200;

  /// The reason, or empty when there is none. The constructor that takes a text refuses an empty
  /// one.
  private final String text;

  /// Creates a refusal with the standard input message.
  public ToolInputRefused() {
    super("Input refused");
    text = "";
  }

  /// Creates a refusal with the reason, as the tool's author would have the designer read it.
  ///
  /// @param text the reason, 1 to 200 code points with no line feed, carriage return or unpaired
  ///   surrogate
  /// @throws NullPointerException when the text is null
  /// @throws IllegalArgumentException when the text is empty or longer than 200 code points, or
  ///   holds a line feed, a carriage return or an unpaired surrogate
  /// @since 0.2.7
  public ToolInputRefused(String text) {
    super(checked(text));
    this.text = text;
  }

  /// The reason the refusal was made with.
  ///
  /// @return the text, or empty for a refusal made with none
  /// @since 0.2.7
  public Optional<String> text() {
    return text.isEmpty() ? Optional.empty() : Optional.of(text);
  }

  /// The text, once it is known to be one the reply to the client can hold.
  static String checked(String text) {
    Objects.requireNonNull(text, "a refusal's text");
    if (text.isEmpty() || text.codePointCount(0, text.length()) > MAX_TEXT) {
      throw new IllegalArgumentException("a refusal's text is 1 to " + MAX_TEXT + " code points");
    }

    if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
      throw new IllegalArgumentException("a refusal's text holds a line break");
    }

    // A code point stream joins each pair, so only an unpaired surrogate is left as one.
    if (text.codePoints().anyMatch(point -> Character.getType(point) == Character.SURROGATE)) {
      throw new IllegalArgumentException("a refusal's text holds an unpaired surrogate");
    }

    return text;
  }
}
