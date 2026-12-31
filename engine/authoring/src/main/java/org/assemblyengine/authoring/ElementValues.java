package org.assemblyengine.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;

/// What the worker is given of an element that a tool or a solver reads: its component, its name,
/// the members its kind declares, the value of each member it holds as JSON of the member's type,
/// its digest, the bytes of each file its data file members name, and the digest of each element
/// its element members name that the kind declares a read of. A member left out names the file or
/// element of its default where the kind declares one.
///
/// @param component the id of the component that registered the element's kind
/// @param name the element's name
/// @param members the members the kind declares, in the order declared
/// @param values the value of each member the element holds, by member name
/// @param digest the digest of the element's own members, 32 bytes
/// @param dataFiles the bytes of each file a data file member names, by member name
/// @param digests for each element member whose digest the kind reads, the digest of each element
///   it names, in the order of its names, by member name
/// @param presentation the kind's captured presentation, including member and field defaults
/// @param kits the kit that each kit member names, by member name
public record ElementValues(
    String component,
    Name name,
    List<Member> members,
    Map<String, JsonValue> values,
    ByteBuffer digest,
    Map<String, ByteBuffer> dataFiles,
    Map<String, List<ByteBuffer>> digests,
    EditorResult.Presentation presentation,
    Map<String, Kit> kits) {
  /// Copies the parts, each buffer as a read-only one of its remaining bytes. A buffer that is
  /// already read-only is not copied, so that the elements of one session share a file's bytes:
  /// only the worker makes these values, and it writes no bytes that it has given a read-only
  /// buffer of.
  ///
  /// @throws IllegalArgumentException when a value names a member the kind does not declare
  public ElementValues {
    Objects.requireNonNull(component, "an element needs its component");
    Objects.requireNonNull(name, "an element needs its name");
    Objects.requireNonNull(presentation, "a kind needs its captured presentation");
    members = List.copyOf(members);
    values = Map.copyOf(values);
    digest = copied(digest);
    dataFiles = Map.copyOf(copiedValues(dataFiles));
    digests = Map.copyOf(copiedLists(digests));
    kits = Map.copyOf(kits);

    for (String held : values.keySet()) {
      if (members.stream().noneMatch(member -> member.name().text().equals(held))) {
        throw new IllegalArgumentException("the kind of " + name.text() + " declares no " + held);
      }
    }
  }

  /// The values of an element that names no kit.
  public ElementValues(
      String component,
      Name name,
      List<Member> members,
      Map<String, JsonValue> values,
      ByteBuffer digest,
      Map<String, ByteBuffer> dataFiles,
      Map<String, List<ByteBuffer>> digests,
      EditorResult.Presentation presentation) {
    this(component, name, members, values, digest, dataFiles, digests, presentation, Map.of());
  }

  /// A read-only view of the digest of its own position, so reading it changes nothing another
  /// reader sees.
  @Override
  public ByteBuffer digest() {
    return digest.duplicate();
  }

  /// The element a part reads, its settings read from the assembly's.
  public Element element(SiteSettings settings) {
    return element(settings, () -> {});
  }

  /// The element a part reads, which runs `digestRead` each time the part reads its digest.
  public Element element(SiteSettings settings, Runnable digestRead) {
    return new WorkerElement(this, settings, digestRead, WorkerElement.Access.FILES);
  }

  /// The element a solver reads as a peer of its target, without its files. Its digest is its own,
  /// which the solve records of every peer it is given, so reading it adds nothing to the record.
  public Element peer(SiteSettings settings) {
    return new WorkerElement(this, settings, () -> {}, WorkerElement.Access.NO_FILES);
  }

  /// The reader can inspect the design through this reference, but any file read refuses the job.
  public Element valuesOnly(SiteSettings settings, Runnable refused) {
    return new WorkerElement(this, settings, () -> {}, WorkerElement.Access.VALUES_ONLY, refused);
  }

  private static Map<String, ByteBuffer> copiedValues(Map<String, ByteBuffer> buffers) {
    var copied = new TreeMap<String, ByteBuffer>(CodePointOrder.INSTANCE);
    buffers.forEach((key, bytes) -> copied.put(key, copied(bytes)));
    return copied;
  }

  /// The lists of buffers, each buffer a read-only copy.
  private static Map<String, List<ByteBuffer>> copiedLists(Map<String, List<ByteBuffer>> lists) {
    var copied = new TreeMap<String, List<ByteBuffer>>(CodePointOrder.INSTANCE);
    lists.forEach(
        (key, buffers) -> copied.put(key, buffers.stream().map(ElementValues::copied).toList()));
    return copied;
  }

  /// A read-only buffer of a buffer's remaining bytes, with a position of its own, that leaves the
  /// buffer given as it was. It holds a copy unless the buffer given is read-only.
  static ByteBuffer copied(ByteBuffer bytes) {
    if (bytes.isReadOnly()) return bytes.slice();
    var copy = ByteBuffer.allocate(bytes.remaining());
    copy.put(bytes.duplicate());
    return copy.flip().asReadOnlyBuffer();
  }
}
