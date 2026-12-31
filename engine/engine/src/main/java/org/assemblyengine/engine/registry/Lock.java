package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.RegistryFiles;

/// A site's `ae.lock`, the first file the component load reads: each locked component and library
/// by id, with its fingerprint, in code point order of the ids.
///
/// @param components each component id with the fingerprint of its jar
/// @param libraries each library id with the fingerprint of the library
record Lock(SortedMap<String, Fingerprint> components, SortedMap<String, Fingerprint> libraries) {
  /// The name of the lock in the site directory.
  static final String FILE = "ae.lock";

  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final String FINGERPRINT_RULE = "must be a fingerprint";
  private static final String ID_RULE = "must be a component id or a library id as a key";
  private static final Lock NONE = new Lock(empty(), empty());

  /// The parse result and the bytes that were read, including on a parse refusal.
  record Inspection(Reading<Lock> result, Optional<byte[]> bytes) {
    @Override
    public Optional<byte[]> bytes() {
      return bytes.map(byte[]::clone);
    }
  }

  /// Reads the lock of a site directory once and retains the exact bytes used to parse it, even
  /// when the lock is refused. A site with no lock reads as an empty lock and holds no bytes.
  ///
  /// @throws EngineIoException when reading the file fails
  static Inspection inspect(Path site) throws EngineIoException {
    return inspect(RegistryFiles.original(site));
  }

  /// Read only the selected lock, preserving absence as an empty lock.
  static Inspection inspect(RegistryFiles files) throws EngineIoException {
    Path file = files.root().resolve(files.lock());
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return new Inspection(new Reading.Accepted<>(NONE), Optional.empty());
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      return new Inspection(notAValue(), Optional.empty());
    }

    byte[] bytes;
    try {
      bytes = Files.readAllBytes(file);
    } catch (IOException e) {
      throw new EngineIoException(files.lock(), "reading the lock", e);
    }

    return inspect(bytes);
  }

  /// Reads the bytes of a lock as the lock of a site, retaining them even when they are refused.
  static Inspection inspect(byte[] bytes) {
    Reading<Lock> parsed =
        switch (CanonicalJson.readValue(bytes)) {
          case ReadResult.Refused _ -> notAValue();
          case ReadResult.Accepted accepted ->
              matched(Tree.of(accepted.value(), Cause.INVALID_MEMBERS, FILE));
        };
    return new Inspection(parsed, Optional.of(bytes));
  }

  /// Checks a value against `schemas/lock.schema.json`.
  private static Reading<Lock> matched(Tree root) {
    try {
      return new Reading.Accepted<>(parse(root));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  private static Reading.Refused<Lock> notAValue() {
    return new Reading.Refused<>(new Refusal(Cause.NOT_A_VALUE, "ae.lock is not a value"));
  }

  /// The lock a value that `schemas/lock.schema.json` accepts holds.
  ///
  /// @throws Abort with the first member found wrong when the schema refuses the value
  static Lock parse(Tree root) {
    root.object(List.of("components", "libraries"), List.of());

    SortedMap<String, Fingerprint> components = locked(root.member("components"));
    SortedMap<String, Fingerprint> libraries = locked(root.member("libraries"));

    return new Lock(components, libraries);
  }

  /// The ids and fingerprints of one member of the lock.
  private static SortedMap<String, Fingerprint> locked(Tree member) {
    var locked = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, Tree> entry : member.entries().entrySet()) {
      Tree fingerprint = entry.getValue();
      // The id is checked before the fingerprint it locks.
      if (!Forms.COMPONENT_ID.matcher(entry.getKey()).matches()) {
        throw fingerprint.mismatch(ID_RULE);
      }
      String text = fingerprint.string(FINGERPRINT, FINGERPRINT_RULE);
      locked.put(entry.getKey(), new Fingerprint(text));
    }
    return locked;
  }

  private static SortedMap<String, Fingerprint> empty() {
    return Collections.unmodifiableSortedMap(new TreeMap<>(CodePointOrder.INSTANCE));
  }
}
