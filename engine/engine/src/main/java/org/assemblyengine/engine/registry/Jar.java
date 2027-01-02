package org.assemblyengine.engine.registry;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.DataFingerprints;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.registry.isolation.Api;
import org.assemblyengine.engine.schema.Forms;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.engine.store.RegistryFiles;

/// A component's jar, read whole into memory and checked in the step of the component load that
/// precedes any class loading, stopping at the first rule it breaks. The rules, in the order they
/// are checked: the jar is the file its fingerprint names and reads as a zip file, no two entries
/// or classes share a name, the manifest reads and has no `Class-Path`, nothing is versioned, and
/// `component.json` is a valid descriptor for this component whose requirements, exports and entry
/// the lock and the jar satisfy. The file is read once and every entry's data is read from those
/// bytes ([Zip]), so a jar the load accepts is never read again and an entry whose data cannot be
/// read refuses the jar.
///
/// The authoring and studio parts are nested jars that `component.json` declares. They are entries
/// like any other, so the rules above cover their bytes, and nothing here reads inside one. Whether
/// the parts are as declared is judged by [#partRefusal], which the registry applies after the scan
/// of the jar's classes. The files of a [CarriedLibrary] are under the same directory as the parts
/// and need no separate declaration. Templates in those files require a sufficiently recent API.
final class Jar {
  private static final String DIRECTORY = ".ae/components/";
  private static final String MANIFEST = "META-INF/MANIFEST.MF";
  private static final String META_INF = "META-INF/";
  private static final String VERSIONS = "META-INF/versions/";
  private static final String PARTS = "META-INF/assembly/";
  private static final String AUTHORING_PART = PARTS + "authoring.jar";
  private static final String STUDIO_PART = PARTS + "studio.jar";
  private static final String COMPONENT_FILE = "component.json";
  // A block pack's data, read from no other entry.
  private static final String FAMILIES_FILE = "families.json";
  private static final String CLASS = ".class";
  private static final ComponentVersion TEMPLATE_LEVEL = new ComponentVersion(0, 5, 36);
  private static final ComponentVersion NAMED_ROW_LEVEL = new ComponentVersion(0, 5, 37);
  private static final List<String> MEMBERS = List.of("id", "api", "requires", "exports", "entry");
  private static final List<String> OPTIONAL_MEMBERS =
      List.of("authoring", "studio", "minimumVersions", "compatibleSince");
  private static final Pattern LEVEL =
      Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");
  // Possessive for the reason `Forms` gives.
  static final Pattern JAVA_NAME =
      Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*+(?:\\.[A-Za-z_$][A-Za-z0-9_$]*+)*+");

  private Jar() {}

  /// A checked jar and the exact bytes from which its entries were read.
  static final class Captured {
    private final Held held;
    private final byte[] bytes;
    private final String inputPath;

    /// Takes ownership of the bytes, which nothing changes afterwards.
    Captured(Held held, byte[] bytes, String inputPath) {
      this.held = held;
      this.bytes = bytes;
      this.inputPath = inputPath;
    }

    Held held() {
      return held;
    }

    byte[] bytes() {
      return bytes.clone();
    }

    String inputPath() {
      return inputPath;
    }
  }

  /// A jar check and the actual bytes, including a refused or absent jar.
  record Inspection(Reading<Captured> result, String inputPath, Optional<byte[]> bytes) {
    @Override
    public Optional<byte[]> bytes() {
      return bytes.map(byte[]::clone);
    }
  }

  /// The jar keeps the rules of a jar and of its `component.json`.
  ///
  /// @param path the jar's path, relative to the site directory
  /// @param descriptor what its `component.json` says
  /// @param classes the bytes of each class it holds, by binary name
  /// @param packages the package of each class it holds, where the unnamed package is empty
  /// @param families the bytes of its entry `families.json`, when it is a block pack
  /// @param parts the names of its entries under `META-INF/assembly/` that are not directories;
  ///   only the names are kept, since nothing in the registry reads a part
  /// @param compatibility its declared release constraints and manifest evidence
  record Held(
      String path,
      Descriptor descriptor,
      SortedMap<String, byte[]> classes,
      SortedSet<String> packages,
      Optional<byte[]> families,
      SortedSet<String> parts,
      Compatibility compatibility) {
    /// A component without release declarations.
    Held(
        String path,
        Descriptor descriptor,
        SortedMap<String, byte[]> classes,
        SortedSet<String> packages,
        Optional<byte[]> families,
        SortedSet<String> parts) {
      this(path, descriptor, classes, packages, families, parts, Compatibility.LEGACY);
    }
  }

  /// A component's `component.json`. Keep the declared patch for registration checks.
  ///
  /// @param requires the ids of the components it requires
  /// @param exports the packages it exports
  /// @param entry the binary name of its entry class
  /// @param authoring the authoring part it declares
  /// @param studio the studio part it declares
  record Descriptor(
      List<String> requires,
      List<String> exports,
      String entry,
      Optional<Authoring> authoring,
      Optional<Studio> studio,
      long patch) {
    /// A descriptor with no declared patch.
    Descriptor(
        List<String> requires,
        List<String> exports,
        String entry,
        Optional<Authoring> authoring,
        Optional<Studio> studio) {
      this(requires, exports, entry, authoring, studio, 0);
    }
  }

  /// The `authoring` member of `component.json`. Its API level is the worker's to judge, so the
  /// text is kept as written.
  ///
  /// @param api the authoring API level the part was built against
  /// @param entry the binary name of the part's entry class
  /// @param exports the packages it offers to the authoring parts of other components
  record Authoring(String api, String entry, List<String> exports) {}

  /// The `studio` member of `component.json`, which only Studio reads.
  ///
  /// @param api the level of Studio's API the part was built against
  /// @param entry the binary name of the part's entry class
  record Studio(String api, String entry) {}

  /// The entry names and their bytes, plus the lock context for one component jar.
  private record EntryInputs(
      String path,
      String id,
      List<String> names,
      SortedMap<String, byte[]> data,
      Set<String> locked) {}

  /// The descriptor value and archive contents used to check one component declaration.
  private record DescriptorInputs(
      String path,
      String id,
      Tree root,
      SortedMap<String, byte[]> classes,
      SortedSet<String> packages,
      SortedSet<String> parts,
      Map<String, byte[]> data,
      Set<String> locked) {}

  /// The path of a component's jar, relative to the site directory: `.ae/components/` and the
  /// digest of its locked fingerprint, then `.jar`.
  static String path(Fingerprint fingerprint) {
    return DIRECTORY + fingerprint.digits() + ".jar";
  }

  /// Checks the jar of the component a lock names by an id. The jar is read once, and its bytes are
  /// kept even when the check refuses it.
  ///
  /// @param locked the ids of every component the lock names
  /// @throws EngineIoException when reading the jar fails other than by its bytes
  static Inspection inspect(Path site, String id, Fingerprint fingerprint, Set<String> locked)
      throws EngineIoException {
    return inspect(RegistryFiles.original(site), id, fingerprint, locked);
  }

  /// Resolve the archive only inside the selected component store.
  static Inspection inspect(
      RegistryFiles files, String id, Fingerprint fingerprint, Set<String> locked)
      throws EngineIoException {
    String path = files.jar(fingerprint);
    ArchiveSource source = ArchiveSource.read(files.root(), path);
    return inspect(source, id, fingerprint, locked, path);
  }

  /// Apply the same descriptor checks to the bytes captured for a compatibility verdict.
  static Inspection inspect(
      ArchiveSource source, String id, Fingerprint fingerprint, Set<String> locked, String path) {
    Optional<byte[]> bytes = source.bytes();
    if (bytes.isPresent()) {
      return inspected(id, fingerprint, locked, path, source.inputPath(), bytes.orElseThrow());
    }
    return new Inspection(
        new Reading.Refused<>(new Refusal(Cause.MISSING)), source.inputPath(), Optional.empty());
  }

  /// Checks jar bytes that are not in the site yet, as the jar of the component a lock names by an
  /// id would be checked once read from its place.
  static Inspection inspect(byte[] bytes, String id, Fingerprint fingerprint, Set<String> locked) {
    return inspect(bytes, id, fingerprint, locked, path(fingerprint));
  }

  /// An in-memory candidate has the same visible archive path as its future placement.
  static Inspection inspect(
      byte[] bytes, String id, Fingerprint fingerprint, Set<String> locked, String path) {
    return inspected(id, fingerprint, locked, path, path, bytes);
  }

  /// Checks jar bytes against the component the lock names, and keeps them whatever the check says.
  private static Inspection inspected(
      String id,
      Fingerprint fingerprint,
      Set<String> locked,
      String path,
      String inputPath,
      byte[] bytes) {
    try {
      Captured result = checked(id, fingerprint, locked, path, inputPath, bytes);
      return new Inspection(new Reading.Accepted<>(result), inputPath, Optional.of(bytes));
    } catch (Abort abort) {
      return new Inspection(new Reading.Refused<>(abort.refusal()), inputPath, Optional.of(bytes));
    }
  }

  /// Checks the same captured archive for another component id without rereading its path.
  static Inspection recheck(
      Inspection captured, String id, Fingerprint fingerprint, Set<String> locked) {
    return recheck(captured, id, fingerprint, locked, path(fingerprint));
  }

  /// Preserve the selected store's archive path when a second id names the same bytes.
  static Inspection recheck(
      Inspection captured, String id, Fingerprint fingerprint, Set<String> locked, String path) {
    if (captured.bytes().isEmpty()) {
      return captured;
    }
    byte[] bytes = captured.bytes().orElseThrow();
    try {
      Captured result = checked(id, fingerprint, locked, path, captured.inputPath(), bytes);
      return new Inspection(
          new Reading.Accepted<>(result), captured.inputPath(), Optional.of(bytes));
    } catch (Abort abort) {
      return new Inspection(
          new Reading.Refused<>(abort.refusal()), captured.inputPath(), Optional.of(bytes));
    }
  }

  /// Checks captured bytes in the ordinary jar rule order.
  private static Captured checked(
      String id,
      Fingerprint fingerprint,
      Set<String> locked,
      String path,
      String inputPath,
      byte[] bytes) {
    if (!DataFingerprints.of(bytes).equals(fingerprint)) {
      throw Abort.because(Cause.FINGERPRINT_MISMATCH);
    }
    return switch (Zip.read(bytes)) {
      case Reading.Refused<Zip.Entries> unread -> throw new Abort(unread.refusal());
      case Reading.Accepted<Zip.Entries> accepted -> {
        Zip.Entries entries = accepted.value();
        Held held = entries(new EntryInputs(path, id, entries.names(), entries.data(), locked));
        yield new Captured(held, bytes, inputPath);
      }
    };
  }

  /// Reads the classes of an authoring part by the archive rules.
  static Reading<SortedMap<String, byte[]>> part(byte[] data) {
    return switch (Zip.read(data)) {
      case Reading.Refused<Zip.Entries> unread -> new Reading.Refused<>(unread.refusal());
      case Reading.Accepted<Zip.Entries> accepted -> {
        try {
          Zip.Entries entries = accepted.value();
          yield new Reading.Accepted<>(archive(entries.names(), entries.data()).classes());
        } catch (Abort abort) {
          yield new Reading.Refused<>(abort.refusal());
        }
      }
    };
  }

  /// The authoring part's bytes from a jar that passed its checks.
  static Optional<byte[]> authoringData(Captured jar) {
    return switch (Zip.read(jar.bytes())) {
      case Reading.Accepted<Zip.Entries> accepted ->
          Optional.ofNullable(accepted.value().data().get(AUTHORING_PART));
      case Reading.Refused<Zip.Entries> _ ->
          throw new IllegalStateException("a jar the load accepted no longer reads as a zip file");
    };
  }

  /// The classes, packages and part names established by the archive rules.
  record Archive(
      SortedMap<String, byte[]> classes,
      SortedSet<String> packages,
      SortedSet<String> parts,
      Optional<String> release) {}

  /// Checks the entries of a jar that reads as a zip file.
  private static Held entries(EntryInputs inputs) {
    String path = inputs.path();
    String id = inputs.id();
    SortedMap<String, byte[]> data = inputs.data();
    Set<String> locked = inputs.locked();

    Archive archive = archive(inputs.names(), data);
    byte[] component = data.get(COMPONENT_FILE);
    if (component == null) {
      throw Abort.because(Cause.NO_COMPONENT_FILE);
    }

    return switch (JarDeclaration.descriptor(component)) {
      case ReadResult.Refused _ -> throw Abort.because(Cause.NOT_A_VALUE);
      case ReadResult.Accepted accepted -> {
        Tree root = Tree.of(accepted.value(), Cause.INVALID_MEMBERS, path);
        yield described(
            archive,
            new DescriptorInputs(
                path,
                id,
                root,
                archive.classes(),
                archive.packages(),
                archive.parts(),
                data,
                locked));
      }
    };
  }

  /// Checks the archive rules before the component descriptor.
  static Archive archive(List<String> names, SortedMap<String, byte[]> data) {

    if (data.size() != names.size()) {
      throw Abort.because(Cause.DUPLICATE_ENTRY);
    }

    var classes = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    var packages = new TreeSet<String>(CodePointOrder.INSTANCE);
    var parts = new TreeSet<String>(CodePointOrder.INSTANCE);
    for (Map.Entry<String, byte[]> entry : data.entrySet()) {
      String name = entry.getKey();
      // A directory entry is no part, since a standard jar tool writes one for each directory.
      if (name.startsWith(PARTS) && !name.endsWith("/")) {
        parts.add(name);
      }
      if (name.endsWith(CLASS) && !name.startsWith(META_INF)) {
        String binary = name.substring(0, name.length() - CLASS.length()).replace('/', '.');
        // Entries such as `a/B.class` and `a.B.class` name one class, so neither is chosen over
        // the other.
        if (classes.put(binary, entry.getValue()) != null) {
          throw Abort.because(Cause.DUPLICATE_CLASS);
        }
        packages.add(Api.packageOf(binary));
      }
    }

    Optional<String> release = Optional.empty();
    byte[] manifest = data.get(MANIFEST);
    if (manifest != null) {
      Attributes main;
      try {
        main = new Manifest(new ByteArrayInputStream(manifest)).getMainAttributes();
      } catch (IOException _) {
        throw Abort.because(Cause.INVALID_MANIFEST);
      }
      // Attributes.Name compares without regard to ASCII case, which is how a `Class-Path`
      // attribute is recognized whatever its spelling.
      if (main.containsKey(Attributes.Name.CLASS_PATH)) {
        throw Abort.because(Cause.CLASS_PATH);
      }
      release = Optional.ofNullable(main.getValue(Attributes.Name.IMPLEMENTATION_VERSION));
    }

    if (names.stream().anyMatch(name -> name.startsWith(VERSIONS))) {
      throw Abort.because(Cause.VERSIONED_CLASSES);
    }

    return new Archive(classes, packages, parts, release);
  }

  /// Checks `component.json` against its schema, then that it names this component, an API level
  /// the engine accepts, requirements the lock locks, exports the jar holds a class of, and an
  /// entry class the jar holds.
  private static Held described(Archive archive, DescriptorInputs inputs) {
    String path = inputs.path();
    String id = inputs.id();
    Tree root = inputs.root();
    SortedMap<String, byte[]> classes = inputs.classes();
    SortedSet<String> packages = inputs.packages();
    Map<String, byte[]> data = inputs.data();
    Set<String> locked = inputs.locked();

    String named;
    Level level;
    Descriptor descriptor;
    root.object(MEMBERS, OPTIONAL_MEMBERS);
    named = root.member("id").string(Forms.COMPONENT_ID, "must be a component id");
    level = new Level(root.member("api").string(LEVEL, "must be an API level"));
    descriptor =
        new Descriptor(
            unique(root.member("requires"), Forms.COMPONENT_ID, "must be a component id"),
            unique(root.member("exports"), JAVA_NAME, "must be a package name"),
            root.member("entry").string(JAVA_NAME, "must be a binary name"),
            root.optional("authoring").map(Jar::authoring),
            root.optional("studio").map(Jar::studio),
            level.number().patch());

    Compatibility compatibility = Compatibility.read(root, descriptor.requires(), archive);
    if (!named.equals(id)) {
      throw Abort.because(Cause.WRONG_ID);
    }
    if (!level.accepted()) {
      throw Abort.because(Cause.UNSUPPORTED_API);
    }
    templateRefusal(level, data)
        .ifPresent(refusal -> {
          throw new Abort(refusal);
        });
    unmet(id, descriptor.requires(), locked, compatibility)
        .ifPresent(unmet -> {
          throw new Abort(new Refusal(Cause.UNKNOWN_REQUIREMENT, unmet));
        });

    if (!packages.containsAll(descriptor.exports())) {
      throw Abort.because(Cause.UNKNOWN_EXPORT);
    }
    if (!classes.containsKey(descriptor.entry())) {
      throw Abort.because(Cause.UNKNOWN_ENTRY);
    }
    return new Held(
        path,
        descriptor,
        classes,
        packages,
        Optional.ofNullable(data.get(FAMILIES_FILE)),
        inputs.parts(),
        compatibility);
  }

  /// A staged repair can install a library even when the id rules skip the full archive check. Read
  /// just the API promise and the carried designs, leaving other refusals to that check.
  static Optional<Refusal> templateRefusal(byte[] jar) {
    if (!(Zip.steps(jar) instanceof Reading.Accepted<Zip.Entries> entries)) return Optional.empty();
    var data = entries.value().data();
    byte[] descriptor = data.get(COMPONENT_FILE);
    if (descriptor == null
        || !(CanonicalJson.readValue(descriptor) instanceof ReadResult.Accepted read)
        || !(read.value() instanceof JsonObject object)
        || !(object.members().get("api") instanceof JsonString api)
        || !LEVEL.matcher(api.value()).matches()) return Optional.empty();
    return templateRefusal(new Level(api.value()), data);
  }

  /// The minimum applies even when a segment conflict hides the engine's own API check.
  private static Optional<Refusal> templateRefusal(Level level, Map<String, byte[]> data) {
    if (level.number().compareTo(NAMED_ROW_LEVEL) >= 0) return Optional.empty();
    return switch (CarriedLibrary.syntax(data)) {
      case ORDINARY -> Optional.empty();
      case TEMPLATES ->
          level.number().compareTo(TEMPLATE_LEVEL) >= 0
              ? Optional.empty()
              : libraryRefusal("templates", TEMPLATE_LEVEL);
      case NAMED_ROWS -> libraryRefusal("named rows", NAMED_ROW_LEVEL);
    };
  }

  /// Tell the component author which declaration to raise before publishing.
  private static Optional<Refusal> libraryRefusal(String feature, ComponentVersion required) {
    return Optional.of(
        new Refusal(
            Cause.INVALID_MEMBERS,
            "Library "
                + feature
                + " require extension API "
                + required
                + " or later. Set api in component.json to that level and rebuild the component."));
  }

  /// What the lock does not give a component of what it requires, in words that name every such
  /// component, so that one refusal is enough to put it right. Empty when the lock gives all of it.
  private static Optional<String> unmet(
      String id, List<String> requires, Set<String> locked, Compatibility compatibility) {
    if (requires.contains(id)) {
      return Optional.of("it requires itself, so build it without that requirement");
    }

    List<String> missing =
        requires.stream().filter(required -> !locked.contains(required)).toList();
    if (missing.isEmpty()) {
      return Optional.empty();
    }
    if (missing.stream().anyMatch(compatibility.minima()::containsKey)) {
      var ids = new TreeSet<String>(CodePointOrder.INSTANCE);
      ids.add(id);
      ids.addAll(missing);
      var needs =
          missing.stream()
              .map(required -> {
                var minimum = compatibility.minima().get(required);
                return minimum == null ? required : required + " " + minimum + " or later";
              })
              .toList();
      return Optional.of(
          "it requires "
              + String.join(" and ", needs)
              + ", which the world does not lock. "
              + Compatibility.commands(ids));
    }
    return Optional.of(
        "it requires "
            + String.join(" and ", missing)
            + ", which the world does not lock, so add "
            + (missing.size() == 1 ? "that component" : "those components")
            + " first");
  }

  /// The `authoring` member: the API level and entry class it names and the packages it offers,
  /// whose meaning the worker judges and the schema does not.
  private static Authoring authoring(Tree member) {
    member.object(List.of("api", "entry", "exports"), List.of());
    return new Authoring(
        member.member("api").string(LEVEL, "must be an API level"),
        member.member("entry").string(JAVA_NAME, "must be a binary name"),
        unique(member.member("exports"), JAVA_NAME, "must be a package name"));
  }

  /// The `studio` member. The level is Studio's and the class is in a jar no process of the engine
  /// reads, so the schema is all the engine judges of either.
  private static Studio studio(Tree member) {
    member.object(List.of("api", "entry"), List.of());
    return new Studio(
        member.member("api").string(LEVEL, "must be an API level"),
        member.member("entry").string(JAVA_NAME, "must be a binary name"));
  }

  /// The cause of the first part rule the jar breaks, which the registry applies after every other
  /// rule of the component: a part its `component.json` declares and the jar does not hold, and
  /// then an entry under `META-INF/assembly/` that no member declares and that is no file of the
  /// library the jar carries.
  static Optional<Cause> partRefusal(Held jar) {
    Descriptor descriptor = jar.descriptor();
    var declared = new TreeSet<String>(CodePointOrder.INSTANCE);
    if (descriptor.authoring().isPresent()) declared.add(AUTHORING_PART);
    if (descriptor.studio().isPresent()) declared.add(STUDIO_PART);

    if (!jar.parts().containsAll(declared)) {
      return Optional.of(Cause.MISSING_PART);
    }
    declared.addAll(CarriedLibrary.entries(jar.parts()));
    if (!declared.containsAll(jar.parts())) {
      return Optional.of(Cause.UNDECLARED_PART);
    }
    return Optional.empty();
  }

  /// The strings of an array, each matching a pattern and none twice.
  private static List<String> unique(Tree array, Pattern pattern, String rule) {
    var strings = new LinkedHashSet<String>();
    for (Tree element : array.array()) {
      if (!strings.add(element.string(pattern, rule))) {
        throw element.mismatch("must not repeat an item");
      }
    }
    return List.copyOf(strings);
  }

  /// An API level that matched its pattern, read as its three numbers.
  private record Level(ComponentVersion number) {
    /// The descriptor has already checked the spelling and the size of each part.
    Level(String text) {
      this(ComponentVersion.parse(text).orElseThrow());
    }

    /// Whether the engine accepts the level.
    boolean accepted() {
      return Api.accepts(number.major(), number.minor(), number.patch());
    }
  }
}
