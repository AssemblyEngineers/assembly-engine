package org.assemblyengine.engine.distribution;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Tree;

/// A machine's distribution file: the address of the directory that serves the component index and
/// the public keys it trusts to sign that index. The file is the whole trust root of a run.
///
/// @param index the address, ending in a slash, that every request of a run is made under
/// @param keys the Ed25519 public keys, each as the 64 lowercase hexadecimal digits of its 32 bytes
record DistributionFile(String index, List<String> keys) {
  private static final Pattern ADDRESS =
      Pattern.compile("https?://[^\\s?#/]+(/[^\\s?#]*)?/", Pattern.UNICODE_CHARACTER_CLASS);
  private static final Pattern KEY = Pattern.compile("[0-9a-f]{64}");

  // The eight encodings of a point of small order. A signature can be made under any of them
  // without a private key, so a machine that listed one would trust everyone.
  static final Set<String> SMALL_ORDER =
      Set.of(
          "0000000000000000000000000000000000000000000000000000000000000000",
          "0000000000000000000000000000000000000000000000000000000000000080",
          "0100000000000000000000000000000000000000000000000000000000000000",
          "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
          "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
          "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc85",
          "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac037a",
          "c7176a703d4dd84fba3c0b760d10670f2a2053fa2c39ccc64ec7fd7792ac03fa");

  /// Reads the bytes of a distribution file, or gives the cause that refuses them: a file that is
  /// no JSON value, or a value that is not the shape of a distribution file.
  static Reading<DistributionFile> read(byte[] bytes, String path) {
    return switch (CanonicalJson.readValue(bytes)) {
      case ReadResult.Refused _ ->
          new Reading.Refused<>(new Refusal(Cause.CONFIG_NOT_A_VALUE, path + " is not a value"));
      case ReadResult.Accepted accepted ->
          shaped(Tree.of(accepted.value(), Cause.CONFIG_INVALID_MEMBERS, path));
    };
  }

  /// Checks the value against the shape of a distribution file.
  private static Reading<DistributionFile> shaped(Tree root) {
    try {
      root.object(List.of("index", "keys"), List.of());
      String index = root.member("index").string(ADDRESS, "must be the address of a directory");

      var keys = new ArrayList<String>();
      for (Tree key : root.member("keys").array(1)) {
        String digits = key.string(KEY, "must be 64 lowercase hexadecimal digits");
        if (keys.contains(digits)) {
          throw key.mismatch("must not repeat a key");
        }
        if (SMALL_ORDER.contains(digits)) {
          throw key.mismatch("must not be an encoding of a point of small order");
        }
        keys.add(digits);
      }
      return new Reading.Accepted<>(new DistributionFile(index, List.copyOf(keys)));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }
}
