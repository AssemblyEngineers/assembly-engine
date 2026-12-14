package org.assemblyengine.canonical.json;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/// The name of a byte string: `sha256:` and the 64 lowercase hexadecimal digits of its SHA-256
/// digest.
///
/// @param text the fingerprint as written, which matches `sha256:[0-9a-f]{64}` in full
public record Fingerprint(String text) {
  private static final Pattern FORM = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final String PREFIX = "sha256:";

  /// Refuses text that is not a fingerprint.
  public Fingerprint {
    Objects.requireNonNull(text, "a fingerprint needs its text");
    if (!FORM.matcher(text).matches()) {
      throw new IllegalArgumentException("not a fingerprint: it must match sha256:[0-9a-f]{64}");
    }
  }

  /// The fingerprint of a byte string.
  public static Fingerprint of(byte[] bytes) {
    MessageDigest digest = sha256();
    digest.update(bytes);
    return named(digest);
  }

  /// The fingerprint of the bytes a stream gives until it ends, read a block at a time so that no
  /// more than a block of them is held, however long the stream is.
  ///
  /// @throws IOException when reading the stream fails
  public static Fingerprint of(InputStream bytes) throws IOException {
    MessageDigest digest = sha256();

    try (var digesting = new DigestOutputStream(OutputStream.nullOutputStream(), digest)) {
      bytes.transferTo(digesting);
    }
    return named(digest);
  }

  /// A fresh SHA-256 digest.
  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform provides SHA-256", e);
    }
  }

  /// The fingerprint of the bytes a digest has taken, which finishes the digest.
  private static Fingerprint named(MessageDigest digest) {
    return new Fingerprint(PREFIX + HexFormat.of().formatHex(digest.digest()));
  }

  /// The fingerprint of a value, which is the fingerprint of its canonical bytes.
  public static Fingerprint of(JsonValue value) {
    return of(CanonicalJson.write(value));
  }

  /// Reads a fingerprint, accepting exactly the text that matches the form in full. The text is not
  /// repaired: a different case, a prefix or a line feed after the digits is refused.
  ///
  /// @return the fingerprint, or empty when the text is refused
  public static Optional<Fingerprint> parse(String text) {
    if (!FORM.matcher(text).matches()) {
      return Optional.empty();
    }
    return Optional.of(new Fingerprint(text));
  }

  /// The 64 lowercase hexadecimal digits of the digest, without the `sha256:` before them.
  public String digits() {
    return text.substring(PREFIX.length());
  }

  @Override
  public String toString() {
    return text;
  }
}
