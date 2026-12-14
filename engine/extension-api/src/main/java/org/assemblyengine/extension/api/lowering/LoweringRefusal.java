package org.assemblyengine.extension.api.lowering;

import java.io.Serial;
import java.util.Objects;

/// Thrown by a lowerer that cannot lower an element. The element gets a blocking finding and no
/// cells, and every other element is still lowered. A refusal made with a message gives it to the
/// finding, which shows it after the cause.
public final class LoweringRefusal extends Exception {
  @Serial private static final long serialVersionUID = 1L;

  /// The most code points a message may hold, the limit of the text a rule returns.
  private static final int MAX_MESSAGE = 200;

  /// A refusal with no message, whose finding's message is the catalog's.
  public LoweringRefusal() {
    super();
  }

  /// A refusal with the reason the element cannot be lowered, as the extension's author would have
  /// the designer read it. An empty message reads as none.
  ///
  /// @param message the reason, at most 200 code points with no line feed or carriage return
  /// @throws NullPointerException when the message is null
  /// @throws IllegalArgumentException when the message is longer than 200 code points or holds a
  ///   line feed or a carriage return
  public LoweringRefusal(String message) {
    super(checked(message));
  }

  /// The message, once it is known to be within the bounds of a refusal's message.
  private static String checked(String message) {
    Objects.requireNonNull(message, "a refusal's message");
    if (message.codePointCount(0, message.length()) > MAX_MESSAGE) {
      throw new IllegalArgumentException(
          "a refusal's message is at most " + MAX_MESSAGE + " code points");
    }

    if (message.indexOf('\n') >= 0 || message.indexOf('\r') >= 0) {
      throw new IllegalArgumentException("a refusal's message holds a line break");
    }

    return message;
  }
}
