package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;

/// The selected component's immutable store, separate from the solve's compile inputs.
final class SolverStore {
  private static final int MAX_FILES = 1_024;
  private static final int MAX_FILE_BYTES = 67_108_864;
  private static final long MAX_TOTAL_BYTES = 268_435_456;
  private static final int READ_BLOCK_BYTES = 65_536;
  private static final int EOF_PROBE_BYTES = 1;
  // A component id. The repeats are possessive, since Java's matcher recurses once for each repeat
  // of a group that it may have to take back.
  static final Pattern COMPONENT = Pattern.compile("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+");
  private static final HexFormat HEX = HexFormat.of();

  private final String component;
  private final String fingerprint;
  private final List<StoreName> names;
  private final Map<String, byte[]> files;
  private final Set<String> directories;
  private final long bytes;

  /// Takes ownership of the retained bytes and seals the order and identity of the capture.
  private SolverStore(String component, Scan scan) {
    this.component = component;
    fingerprint = scan.fingerprint();
    names =
        scan.digests.navigableKeySet().stream()
            .filter(path -> !path.endsWith("/"))
            .map(StoreName::parse)
            .toList();
    directories = scan.directories;
    files = scan.files;
    bytes = scan.bytes;
  }

  /// Checks the selected name in the legacy store parent without listing or opening the store.
  private static Optional<Finding> misplaced(Path site, String component) throws IOException {
    try (var root = StoreDirectory.open(site);
        var state = root.child(Path.of(".ae"));
        var stores = state.child(Path.of("stores"))) {
      stores.attributes(Path.of(component));
      return Optional.of(
          new Finding.Named(
              Code.MISPLACED_SOLVER_STORE, Cause.NOT_ACCEPTED, Place.NONE, component));
    } catch (NoSuchFileException _) {
      return Optional.empty();
    }
  }

  /// Checks only immediate directories for missing owners, without reading any store file.
  static Optional<Finding> admission(
      Path site, String component, List<EditorResult.Element> elements) throws IOException {
    var legacy = misplaced(site, component);
    if (legacy.isPresent()) return legacy;
    try {
      var spelling = org.assemblyengine.engine.Engine.reservedPathSpelling(site);
      if (spelling.isPresent()) return spelling;
      return orphan(site, component, elements);
    } catch (IOException | DirectoryIteratorException _) {
      // Only observed entries block admission. Capture reports unreadable stores on the job.
      return Optional.empty();
    }
  }

  /// Finds owners that are no longer present in the retained site binding.
  private static Optional<Finding> orphan(
      Path site, String component, List<EditorResult.Element> elements) throws IOException {

    try (var root = StoreDirectory.open(site);
        var data = admissionDirectory(root, "data");
        var stores = admissionDirectory(data, "stores");
        var selected = admissionDirectory(stores, component)) {
      var bound = new LinkedHashSet<String>();
      for (var element : elements) bound.add(WorkerBinding.local(element.name()));
      String first = selected.firstDirectoryOutside(bound);
      if (first.isEmpty()) return Optional.empty();
      return Optional.of(
          new Finding.Named(
              Code.ORPHAN_SOLVER_STORE,
              Cause.NOT_ACCEPTED,
              Place.NONE,
              "data/stores/" + component + "/" + first + "/"));
    }
  }

  /// Leaves non-directory ancestors to capture, where malformed stores are reported as job
  /// failures.
  private static StoreDirectory admissionDirectory(StoreDirectory parent, String name)
      throws IOException {
    var child = Path.of(name);
    if (!parent.attributes(child).isDirectory()) {
      throw new NotDirectoryException(name);
    }
    return parent.child(child);
  }

  /// Captures the job's input without keeping the store open during the solve.
  static SolverStore capture(Path site, String component) throws IOException {
    return capture(site, component, Map.of());
  }

  /// Captures the job's input with the store files that earlier jobs of the run staged standing in
  /// place of the files on disk.
  static SolverStore capture(Path site, String component, Map<String, byte[]> staged)
      throws IOException {
    return new SolverStore(component, scan(site, component, Mode.CAPTURE, staged));
  }

  /// Checks the live store with the same rules as a capture without retaining file bytes.
  static String fingerprint(Path site, String component) throws IOException {
    return fingerprint(site, component, Map.of());
  }

  /// Fingerprints the live store with the files that earlier jobs staged standing in place.
  static String fingerprint(Path site, String component, Map<String, byte[]> staged)
      throws IOException {
    return scan(site, component, Mode.FINGERPRINT, staged).fingerprint();
  }

  String component() {
    return component;
  }

  String fingerprint() {
    return fingerprint;
  }

  List<StoreName> names() {
    return names;
  }

  /// Looks up only captured bytes, giving each reader its own read-only buffer.
  Optional<ByteBuffer> file(StoreName name) {
    Objects.requireNonNull(name, "a store read needs its name");
    byte[] data = files.get(name.path());
    return data == null ? Optional.empty() : Optional.of(ByteBuffer.wrap(data).asReadOnlyBuffer());
  }

  /// A directory introduced between admission and capture must not reach the solver.
  void checkOwners(List<EditorResult.Element> elements) {
    if (directories.isEmpty()) return;
    var unmatched = new LinkedHashSet<>(directories);
    for (var element : elements) unmatched.remove(element.name());
    if (!unmatched.isEmpty()) throw invalid();
  }

  /// Checks the whole resulting store, counting each replacement in place of its old file.
  void check(Name element, List<StoreFile> replacements) {
    int count = files.size();
    long totalBytes = bytes;
    boolean folder = directories.contains(element.text());
    boolean flat = files.containsKey(element.text());
    for (StoreFile file : replacements) {
      var name = file.name();
      if (name.owner().isPresent()) {
        if (!name.owner().orElseThrow().equals(element)) throw invalid();
        folder = true;
      } else {
        flat |= name.filename().equals(element.text());
        if (directories.contains(name.filename())) throw collision(name.filename());
      }
      if (folder && flat) throw collision(element.text());

      byte[] previous = files.get(name.path());
      if (previous == null) {
        count++;
      } else {
        totalBytes -= previous.length;
      }
      totalBytes += file.data().remaining();
    }

    if (count > MAX_FILES || totalBytes > MAX_TOTAL_BYTES) throw invalid();
  }

  /// Anchors every descendant open at its parent directory handle, not at a checked path string.
  private static Scan scan(Path site, String component, Mode mode, Map<String, byte[]> staged)
      throws IOException {
    if (!COMPONENT.matcher(component).matches()) throw invalid();
    if (org.assemblyengine.engine.Engine.reservedPathSpelling(site).isPresent()) throw invalid();
    var path = site.getFileSystem().getPath("data", "stores", component);
    var scan = new Scan(mode, site.resolve(path));
    try (var root = StoreDescriptor.root(site)) {
      descend(root, path.iterator(), scan);
    }
    scan.stage(staged);
    return scan;
  }

  /// Treats only a missing directory as empty, never a missing entry from the store listing.
  private static Scan descend(StoreDescriptor parent, Iterator<Path> names, Scan scan)
      throws IOException {
    if (!names.hasNext()) {
      scan.read(parent);
      return scan;
    }
    StoreDescriptor child;
    try {
      child = parent.directory(names.next());
    } catch (NoSuchFileException _) {
      return scan;
    }
    try (child) {
      return descend(child, names, scan);
    }
  }

  private static IllegalArgumentException collision(String name) {
    return new IllegalArgumentException(
        "solver store file " + name + " conflicts with directory " + name + "/");
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("invalid solver store");
  }

  /// A fresh SHA-256 digest reusable across the files of one scan.
  static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException failure) {
      throw new IllegalStateException("every Java platform provides SHA-256", failure);
    }
  }

  /// Formats the digest of one file and resets it for the next file.
  static String finishFingerprint(MessageDigest digest) {
    return "sha256:" + HEX.formatHex(digest.digest());
  }

  /// Fills exactly the bounded region, rejecting a file truncated since its size was checked.
  private static void fill(SeekableByteChannel channel, ByteBuffer target) throws IOException {
    while (target.hasRemaining()) {
      if (channel.read(target) < 0) throw invalid();
    }
  }

  /// Whether to keep bytes for callbacks or stream them only for a precondition recheck.
  private enum Mode {
    CAPTURE,
    FINGERPRINT
  }

  /// Accumulates sizes and name-ordered digests; a capture takes ownership of the byte map.
  private static final class Scan {
    private final Mode mode;
    private final Path directory;
    private final Map<String, byte[]> files;
    private final Set<String> directories = new LinkedHashSet<>();
    private int count;
    private final TreeMap<String, JsonValue> digests = new TreeMap<>(CodePointOrder.INSTANCE);
    private long bytes;

    private Scan(Mode mode, Path directory) {
      this.mode = mode;
      this.directory = directory;
      files = mode == Mode.CAPTURE ? new LinkedHashMap<>() : Map.of();
    }

    private String fingerprint() {
      return Engine.guardedFingerprint(
              CanonicalJson.write(new JsonArray(List.copyOf(digests.values()))))
          .text();
    }

    /// Puts each staged file in place of the file of its path, or beside the files, with the owner
    /// directory it names.
    private void stage(Map<String, byte[]> staged) {
      for (var file : new TreeMap<>(staged).entrySet()) {
        String path = file.getKey();
        byte[] data = file.getValue();
        int slash = path.indexOf('/');
        if (slash >= 0) {
          String owner = path.substring(0, slash);
          directories.add(owner);
          digests.put(
              owner + "/", new JsonArray(List.of(new JsonString(owner + "/"), JsonNull.NULL)));
        }
        if (mode == Mode.CAPTURE) {
          byte[] previous = files.put(path, data);
          if (previous == null) count++;
          bytes += data.length - (previous == null ? 0 : previous.length);
          if (count > MAX_FILES || bytes > MAX_TOTAL_BYTES) throw invalid();
        }
        digests.put(
            path,
            new JsonArray(
                List.of(
                    new JsonString(path), new JsonString(Engine.guardedFingerprint(data).text()))));
      }
    }

    /// Reads at most the allowed files, each as the listing reaches it, so a refusal at the limit
    /// lists no further. One scratch buffer and digest serve every entry.
    private void read(StoreDescriptor directory) throws IOException {
      var block = ByteBuffer.allocate(mode == Mode.CAPTURE ? EOF_PROBE_BYTES : READ_BLOCK_BYTES);
      MessageDigest digest = sha256();
      directory.list(entry -> {
        try (var opened = directory.entry(entry)) {
          if (opened.isDirectory()) {
            var owner = new Name(entry.toString());
            readOwned(opened, owner, block, digest);
          } else {
            readFile(opened, new StoreName(Optional.empty(), entry.toString()), block, digest);
          }
        }
      });
    }

    /// Binds one directory marker and its immediate files to the pinned owner directory.
    private void readOwned(
        StoreDescriptor directory, Name owner, ByteBuffer block, MessageDigest digest)
        throws IOException {
      String path = owner.text() + "/";
      directories.add(owner.text());
      digests.put(path, new JsonArray(List.of(new JsonString(path), JsonNull.NULL)));
      directory.list(name -> {
        try (var opened = directory.entry(name)) {
          readFile(opened, new StoreName(Optional.of(owner), name.toString()), block, digest);
        }
      });
    }

    /// Counts the leaf once, using its qualified identity for both capture and fingerprint.
    private void readFile(
        StoreDescriptor opened, StoreName name, ByteBuffer block, MessageDigest digest)
        throws IOException {
      if (++count > MAX_FILES) throw invalid();
      String path = name.path();
      String fingerprint;
      try (var channel = opened.regularChannel()) {
        int size = fileSize(channel.size());
        fingerprint = readBytes(channel, path, size, block, digest);
        bytes += size;
      }
      digests.put(path, new JsonArray(List.of(new JsonString(path), new JsonString(fingerprint))));
    }

    /// Bounds storage from the opened regular file before allocating its contents.
    private int fileSize(long size) {
      if (size < 0 || size > MAX_FILE_BYTES || bytes + size > MAX_TOTAL_BYTES) {
        throw invalid();
      }
      return (int) size;
    }

    /// Hashes exactly the validated size and rejects growth without reading the rest of the file.
    private String readBytes(
        SeekableByteChannel channel, String name, int size, ByteBuffer block, MessageDigest digest)
        throws IOException {
      String fingerprint;
      if (mode == Mode.CAPTURE) {
        byte[] captured = new byte[size];
        // Bound the temporary native buffer used by a channel reading into heap memory.
        var target = ByteBuffer.wrap(captured);
        while (target.position() < size) {
          target.limit(Math.min(size, target.position() + READ_BLOCK_BYTES));
          fill(channel, target);
        }
        files.put(name, captured);
        fingerprint = Engine.guardedStoreFingerprint(directory.resolve(name), captured).text();
      } else {
        fingerprint =
            Engine.guardedStoreFingerprint(
                    directory.resolve(name),
                    channel,
                    size,
                    block,
                    () -> {
                      for (int remaining = size; remaining > 0; remaining -= block.position()) {
                        block.clear().limit(Math.min(remaining, block.capacity()));
                        fill(channel, block);
                        digest.update(block.flip());
                      }
                      return new Fingerprint(finishFingerprint(digest));
                    })
                .text();
      }

      block.clear().limit(EOF_PROBE_BYTES);
      if (channel.read(block) != -1) throw invalid();
      return fingerprint;
    }
  }
}
