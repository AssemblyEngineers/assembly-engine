package org.assemblyengine.engine.distribution;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/// The signature file of an index and the check of it: 128 lowercase hexadecimal digits and a line
/// feed, which spell a 64-byte Ed25519 signature of the bytes of `index.json` as the host serves
/// them.
final class IndexSignature {
  /// The most bytes of the signature file a run reads: the form and one byte more, so an answer
  /// that never ends is refused after them.
  static final int READ_LIMIT = 130;

  private static final Pattern FORM = Pattern.compile("[0-9a-f]{128}\n");
  // The DER header that turns the 32 bytes of a public key into the encoding Java reads.
  private static final byte[] KEY_HEADER = HexFormat.of().parseHex("302a300506032b6570032100");

  private IndexSignature() {}

  /// The 64 bytes the file spells, or nothing when the file is not exactly in the form.
  static Optional<byte[]> read(byte[] file) {
    // The form is ASCII, so a byte outside it fails the pattern whatever it would decode to.
    String text = new String(file, StandardCharsets.ISO_8859_1);
    if (!FORM.matcher(text).matches()) {
      return Optional.empty();
    }
    return Optional.of(HexFormat.of().parseHex(text.substring(0, text.length() - 1)));
  }

  /// Whether the signature verifies over the message under at least one of the keys.
  static boolean verifies(byte[] message, byte[] signature, List<String> keys) {
    for (String key : keys) {
      if (verdict(message, signature, HexFormat.of().parseHex(key)).orElse(false)) {
        return true;
      }
    }
    return false;
  }

  /// The verdict of one key, or none when the key is no point of the curve or the signature is not
  /// one the algorithm accepts, which verifies nothing.
  private static Optional<Boolean> verdict(byte[] message, byte[] signature, byte[] key) {
    byte[] encoded = new byte[KEY_HEADER.length + key.length];
    System.arraycopy(KEY_HEADER, 0, encoded, 0, KEY_HEADER.length);
    System.arraycopy(key, 0, encoded, KEY_HEADER.length, key.length);
    try {
      PublicKey publicKey =
          KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
      Signature verifier = Signature.getInstance("Ed25519");
      verifier.initVerify(publicKey);
      verifier.update(message);
      return Optional.of(verifier.verify(signature));
    } catch (GeneralSecurityException _) {
      return Optional.empty();
    }
  }
}
