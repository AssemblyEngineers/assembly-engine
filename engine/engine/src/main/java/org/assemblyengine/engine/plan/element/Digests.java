package org.assemblyengine.engine.plan.element;

import java.nio.ByteBuffer;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.language.Site;

/// The digests of a site's extension elements, which an element hands a lowerer, a rule or a report
/// contributor as the SHA-256 digest of a JSON object in canonical form. A digest is a function of
/// the design's member texts and the bytes of the data files it names, which the model hash already
/// covers, so it never changes what a plan's id says.
///
/// Each digest is worked out when it is first asked for. The files were read before the first
/// lowerer, so a file that changes during the plan changes no digest.
public final class Digests {
  private static final String MEMBERS = "members";
  private static final String DATA_FILES = "data_files";

  private final SortedMap<String, Site.Extension> elements = new TreeMap<>(CodePointOrder.INSTANCE);
  private final Map<String, byte[]> data;
  private final SortedMap<String, byte[]> own = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, byte[]> named = new TreeMap<>(CodePointOrder.INSTANCE);

  /// The digests of the elements, with the bytes the plan read of their data files.
  ///
  /// @param elements the extension elements of the site
  /// @param data the bytes of each data file the site's members name, by path relative to the site
  public Digests(List<Site.Extension> elements, Map<String, byte[]> data) {
    elements.forEach(element -> this.elements.put(element.name(), element));
    this.data = Map.copyOf(data);
  }

  /// The digest of an element's own members, which leaves out its data files.
  ///
  /// @param name the name of an extension element of the site
  /// @return the 32 bytes of the digest, which the caller must not change
  public byte[] own(String name) {
    return own.computeIfAbsent(name, _ -> digest(Map.of(MEMBERS, members(element(name)))));
  }

  /// The digest that [#own(String)] gives for an element whose members, data files aside, hold
  /// these texts.
  ///
  /// @param texts the canonical member texts, by member name
  /// @return the 32 bytes of the digest
  public static byte[] ownOfTexts(Map<String, String> texts) {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    texts.forEach((name, text) -> members.put(name, new JsonString(text)));
    return digest(Map.of(MEMBERS, new JsonObject(members)));
  }

  /// The digest of an element together with the bytes of the files its data file members name.
  ///
  /// @param name the name of an extension element of the site
  /// @return the 32 bytes of the digest, which the caller must not change
  public byte[] named(String name) {
    return named.computeIfAbsent(
        name,
        _ -> digest(Map.of(MEMBERS, members(element(name)), DATA_FILES, dataFiles(element(name)))));
  }

  /// The canonical JSON bytes of the object of member texts that both digests of an element cover.
  ///
  /// @param name the name of an extension element of the site
  /// @return the bytes of the object
  public byte[] memberTexts(String name) {
    return CanonicalJson.write(members(element(name)));
  }

  /// The digest of an element together with its data files, from the member texts it covers and the
  /// fingerprint of the bytes of each data file member's file.
  ///
  /// @param memberTexts the canonical JSON bytes that [#memberTexts(String)] gives
  /// @param files the bytes of each data file member's file, by member name
  /// @return the 32 bytes of the digest
  public static byte[] named(byte[] memberTexts, Map<String, byte[]> files) {
    var fingerprints = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    files.forEach(
        (name, bytes) -> fingerprints.put(name, new JsonString(DataFingerprints.of(bytes).text())));
    if (!(CanonicalJson.read(memberTexts) instanceof ReadResult.Accepted(JsonValue texts))) {
      throw new IllegalArgumentException("member texts are not canonical JSON");
    }

    return digest(Map.of(MEMBERS, texts, DATA_FILES, new JsonObject(fingerprints)));
  }

  /// The SHA-256 digest of the bytes left in a buffer, as a data file member gives them to an
  /// element. It covers no path and no other member, and the buffer's position stays where it was.
  ///
  /// @param bytes the bytes of the file, or of the solve payload of a solved file
  /// @return the 32 bytes of the digest
  public static byte[] file(ByteBuffer bytes) {
    byte[] copy = new byte[bytes.remaining()];
    bytes.duplicate().get(copy);

    return HexFormat.of().parseHex(DataFingerprints.of(copy).digits());
  }

  private Site.Extension element(String name) {
    return Objects.requireNonNull(elements.get(name), () -> name + " is no extension element");
  }

  /// The object of the text of each member that is no data file, by member name.
  private static JsonObject members(Site.Extension element) {
    var members = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    element.texts().forEach((name, text) -> members.put(name, new JsonString(text)));

    return new JsonObject(members);
  }

  /// The object of the fingerprint of the bytes of each data file member's file, by member name.
  private JsonObject dataFiles(Site.Extension element) {
    var files = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    element
        .effective()
        .forEach((name, value) -> {
          if (value instanceof Site.MemberValue.DataFileValue(String path)) {
            files.put(name, new JsonString(fingerprint(path).text()));
          }
        });

    return new JsonObject(files);
  }

  /// The fingerprint of the bytes the plan read of a data file.
  private Fingerprint fingerprint(String path) {
    byte[] bytes = data.get(path);
    if (bytes == null) {
      throw new EngineFault("data-file-is-read", path + " was not read before lowering");
    }

    return DataFingerprints.of(bytes);
  }

  /// The SHA-256 digest of the canonical bytes of an object.
  private static byte[] digest(Map<String, JsonValue> object) {
    return HexFormat.of()
        .parseHex(DataFingerprints.of(CanonicalJson.write(new JsonObject(object))).digits());
  }
}
