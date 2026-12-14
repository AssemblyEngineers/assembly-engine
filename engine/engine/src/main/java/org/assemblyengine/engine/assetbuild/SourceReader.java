package org.assemblyengine.engine.assetbuild;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.render.asset.VersionFile;
import org.jspecify.annotations.Nullable;

/// Reads the sources of an asset archive, one after another, in two readings.
///
/// The survey inflates every entry a source takes and keeps none of its bytes. It judges each
/// source: one that cannot be used earns one finding and gives nothing, and the first cause that
/// holds is a nested jar's size, a path with nothing at it, a file that is not a zip file (an entry
/// that cannot be inflated included), a name read twice and, for the client jar, a version file
/// that is missing, wrong or without assets. A jar that is refused has its nested jars left unread.
/// The findings are kept with the place of their source in the order of reading, so that a refusal
/// found late takes the place of the findings below it.
///
/// The copy runs only when the archive will be written. It reads the sources that survived again,
/// in the same order, and keeps in a scratch file the bytes of the entries the archive holds and no
/// others, so the scratch file never passes the bound on the archive's entries.
final class SourceReader {
  private static final int BLOCK = 65_536;
  private static final String NESTED = "!/";

  private final String game;
  private final Path scratchFolder;
  // Present in the copy only.
  private final @Nullable Copying copying;
  // The block entries are inflated through, shared by the entries of a run since a run reads one
  // entry at a time and a jar may have thousands.
  private final byte[] block = new byte[BLOCK];
  private final List<ReadSource> sources = new ArrayList<>();
  private final List<Pending> findings = new ArrayList<>();
  private int sequence;

  /// A finding and the place of its source in the order of reading.
  private record Pending(int sequence, Finding finding) {}

  /// A zip file being read, with the names it goes by.
  private record Jar(ZipFile zip, Kind kind, String name, String label, int level, int sequence)
      implements AutoCloseable {
    @Override
    public void close() throws EngineIoException {
      try {
        zip.close();
      } catch (IOException e) {
        throw new EngineIoException(name, "reading the file", e);
      }
    }
  }

  /// The entries of a jar whose names the run reads, and whether one of those names is there twice.
  private record Names(SortedMap<String, ZipEntry> read, boolean duplicate) {}

  /// What a jar gives: the entries it takes and, for a client jar, the `id` of its version file.
  private record Contents(SortedMap<String, Held> taken, Optional<String> version) {}

  /// What the copy knows from the survey: the sources that survived, by name in the order the
  /// survey met them (a name may belong to two sources, such as a pack given twice) and by place,
  /// the merge that says which source's entry the archive holds, and where the bytes go.
  private record Copying(
      Scratch kept,
      Merged merged,
      Map<String, ArrayDeque<ReadSource>> byName,
      Map<Integer, ReadSource> byPlace) {
    /// The next surveyed source of this name, if the survey kept one.
    Optional<ReadSource> take(String name) {
      ArrayDeque<ReadSource> named = byName.get(name);
      return named == null ? Optional.empty() : Optional.ofNullable(named.poll());
    }

    /// Whether the archive holds the entry of this name that the source at this place gives.
    boolean holds(int place, String entry) {
      Merged.Winner winner = Objects.requireNonNull(merged.winners().get(entry));
      return winner.source().sequence() == place;
    }
  }

  /// How the bytes of a nested jar came out.
  private enum Extraction {
    WHOLE,
    TOO_LARGE,
    DAMAGED
  }

  private SourceReader(String game, Path scratchFolder, @Nullable Copying copying) {
    this.game = game;
    this.scratchFolder = scratchFolder;
    this.copying = copying;
  }

  /// A reader that surveys the sources of a build of this game version. Its scratch files, which
  /// hold the nested jars one at a time, lie in the folder.
  static SourceReader survey(String game, Path scratchFolder) {
    return new SourceReader(game, scratchFolder, null);
  }

  /// A reader that copies the entries the merge holds, out of the sources the survey kept, into the
  /// scratch file.
  static SourceReader copy(
      Path scratchFolder, List<ReadSource> surveyed, Merged merged, Scratch kept) {
    var byName = new TreeMap<String, ArrayDeque<ReadSource>>(CodePointOrder.INSTANCE);
    var byPlace = new TreeMap<Integer, ReadSource>();
    for (ReadSource source : surveyed) {
      byName.computeIfAbsent(source.name(), _ -> new ArrayDeque<>()).add(source);
      byPlace.put(source.sequence(), source);
    }
    return new SourceReader("", scratchFolder, new Copying(kept, merged, byName, byPlace));
  }

  /// The sources read and not refused, lowest first, a jar before the jars nested in it.
  List<ReadSource> sources() {
    return List.copyOf(sources);
  }

  /// The findings of the sources refused, in the order of reading.
  List<Finding> findings() {
    return findings.stream()
        .sorted(Comparator.comparingInt(Pending::sequence))
        .map(Pending::finding)
        .toList();
  }

  /// Reads the file at `file` as a source of the kind, which findings call `path` and the manifest
  /// calls `label`.
  void read(Kind kind, String path, String label, Path file) throws EngineIoException {
    if (copying != null) {
      Optional<ReadSource> known = copying.take(path);
      if (known.isPresent()) {
        readZip(file, kind, path, label, 1, known.get().sequence());
      }
      return;
    }

    int at = sequence++;
    if (!Files.exists(file)) {
      refuse(at, Cause.MISSING, path);
    } else if (!Files.isRegularFile(file)) {
      refuse(at, Cause.NOT_A_ZIP, path);
    } else {
      probe(file, path);
      readZip(file, kind, path, label, 1, at);
    }
  }

  /// Refuses an input that is not a source, such as a folder of mods that is missing, in its place
  /// in the order of reading.
  void refuse(Cause cause, String name) {
    refuse(sequence++, cause, name);
  }

  /// Refuses the sources whose entry past the bound could not be inflated to its end and that a
  /// higher source replaced. An entry the archive keeps is refused for its size and the damage
  /// after the bound does not matter, but an entry that is replaced is read to its end like any
  /// other, and damage there makes its source not a zip file.
  ///
  /// The sources are judged from the highest down, so that a source refused here replaces nothing
  /// below it, and the jars nested in it, which come after it, are refused with it.
  void refuseDamagedReplaced() {
    var claimed = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    for (ReadSource source : List.copyOf(sources).reversed()) {
      if (hasDamagedReplaced(source, claimed)) {
        for (ReadSource below : List.copyOf(sources)) {
          if (below.sequence() > source.sequence() && below.sequence() <= source.end()) {
            below.entries().keySet().forEach(name -> claimed.merge(name, -1, Integer::sum));
          }
        }
        refuseBelow(source.sequence(), source.end(), source.name());
      } else {
        source.entries().keySet().forEach(name -> claimed.merge(name, 1, Integer::sum));
      }
    }
  }

  /// Whether the source has an entry that passed the bound, whose data ended in a failure to
  /// inflate, and that a source above it supplies.
  private static boolean hasDamagedReplaced(ReadSource source, Map<String, Integer> claimed) {
    for (Map.Entry<String, Held> entry : source.entries().entrySet()) {
      if (entry.getValue() instanceof Held.TooLarge(boolean damaged)
          && damaged
          && claimed.getOrDefault(entry.getKey(), 0) > 0) {
        return true;
      }
    }
    return false;
  }

  /// Has the system grant the read before the zip reader is opened on the file. A refusal of the
  /// system is a failure of the run, and the zip reader folds it into failures of its own.
  private static void probe(Path file, String path) throws EngineIoException {
    try {
      Files.newInputStream(file).close();
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the file", e);
    }
  }

  /// Opens the zip file and reads it as the jar of this name, or refuses it when it is no zip file.
  private void readZip(Path file, Kind kind, String name, String label, int level, int at)
      throws EngineIoException {
    ZipFile zip;
    try {
      zip = new ZipFile(file.toFile());
    } catch (ZipException | EOFException _) {
      refuse(at, Cause.NOT_A_ZIP, name);
      return;
    } catch (IOException e) {
      throw new EngineIoException(name, "reading the file", e);
    }

    try (var jar = new Jar(zip, kind, name, label, level, at)) {
      if (copying == null) {
        surveyJar(jar);
      } else {
        copyJar(jar, copying);
      }
    }
  }

  /// Reads the entries of a jar and either keeps it as a source, with the jars nested in it, or
  /// refuses it with the first cause that holds.
  private void surveyJar(Jar jar) throws EngineIoException {
    Names names = names(jar);

    try {
      Contents contents = contents(jar, names.read());
      Optional<Cause> cause = refusal(jar, names, contents);
      if (cause.isPresent()) {
        refuse(jar.sequence(), cause.get(), jar.name());
        return;
      }
      accept(jar, names.read(), contents);
    } catch (EntryData.Damaged _) {
      refuse(jar.sequence(), Cause.NOT_A_ZIP, jar.name());
    }
  }

  /// Keeps the bytes of the entries of the jar that the archive holds, then goes on to the jars
  /// nested in it.
  private void copyJar(Jar jar, Copying copying) throws EngineIoException {
    Names names = names(jar);
    ReadSource known = Objects.requireNonNull(copying.byPlace().get(jar.sequence()));
    var entries = new TreeMap<String, Held>(CodePointOrder.INSTANCE);
    entries.putAll(known.entries());

    try {
      for (Map.Entry<String, ZipEntry> entry : names.read().entrySet()) {
        if (AssetNames.takes(entry.getKey()) && copying.holds(jar.sequence(), entry.getKey())) {
          Held surveyed = Objects.requireNonNull(known.entries().get(entry.getKey()));
          entries.put(entry.getKey(), copyEntry(jar, entry.getValue(), surveyed, copying.kept()));
        }
      }
    } catch (EntryData.Damaged e) {
      throw changed(jar, new IOException(e));
    }

    sources.add(known.withEntries(entries));
    if (jar.kind() == Kind.MOD) {
      nested(jar, names.read());
    }
  }

  /// The failure of a copy that finds a source other than the survey found it, because a file
  /// changed between the readings, which is a failure to read the file.
  private static EngineIoException changed(Jar jar, IOException cause) {
    return new EngineIoException(jar.name(), "reading the file", cause);
  }

  /// The names the run reads in a jar: the entries it takes, the jars nested in a mod and the
  /// version file of the client. A name read twice would make an entry depend on which one a reader
  /// meets first, but a name the run does not read may be there twice.
  private static Names names(Jar jar) {
    var read = new TreeMap<String, ZipEntry>(CodePointOrder.INSTANCE);
    boolean duplicate = false;
    for (ZipEntry entry : Collections.list(jar.zip().entries())) {
      if (isRead(jar.kind(), entry.getName())) {
        duplicate |= read.putIfAbsent(entry.getName(), entry) != null;
      }
    }
    return new Names(read, duplicate);
  }

  private static boolean isRead(Kind kind, String name) {
    return AssetNames.takes(name)
        || (kind == Kind.MOD && AssetNames.isNestedJar(name))
        || (kind == Kind.CLIENT && name.equals(AssetNames.VERSION));
  }

  /// Inflates the entries the jar gives to judge them, and reads the version file of the client
  /// jar.
  private Contents contents(Jar jar, SortedMap<String, ZipEntry> read)
      throws EntryData.Damaged, EngineIoException {
    var taken = new TreeMap<String, Held>(CodePointOrder.INSTANCE);
    Optional<String> version = Optional.empty();

    for (Map.Entry<String, ZipEntry> entry : read.entrySet()) {
      if (AssetNames.takes(entry.getKey())) {
        taken.put(entry.getKey(), size(jar, entry.getValue()));
      } else if (jar.kind() == Kind.CLIENT && entry.getKey().equals(AssetNames.VERSION)) {
        version = VersionFile.id(versionBytes(jar, entry.getValue()));
      }
    }
    return new Contents(taken, version);
  }

  /// Inflates one entry and keeps nothing of it. An entry is inflated to the end, however large, so
  /// that damage in it is found. Past the bound on one entry its size alone decides what becomes of
  /// it, and damage after the bound is remembered, not acted on.
  private Held size(Jar jar, ZipEntry entry) throws EntryData.Damaged, EngineIoException {
    long total = 0;

    try (EntryData data = EntryData.open(jar.zip(), entry, jar.name())) {
      for (int n = data.read(block); n >= 0; n = data.read(block)) {
        total += n;
        if (total > Bounds.ENTRY) {
          return pastTheBound(data, block);
        }
      }
    }
    return new Held.Sized((int) total);
  }

  /// Inflates one entry of the archive into the scratch file. The entry must have the size the
  /// survey found, or the file changed between the readings and the bounds judged are no longer the
  /// bounds of what is written.
  private Held copyEntry(Jar jar, ZipEntry entry, Held surveyed, Scratch kept)
      throws EntryData.Damaged, EngineIoException {
    long start = kept.size();
    var crc = new CRC32();
    long total = 0;

    try (EntryData data = EntryData.open(jar.zip(), entry, jar.name())) {
      for (int n = data.read(block); n >= 0; n = data.read(block)) {
        total += n;
        if (!(surveyed instanceof Held.Sized(int length)) || total > length) {
          throw changed(jar, new IOException(entry.getName() + " grew"));
        }
        crc.update(block, 0, n);
        kept.append(block, n);
      }
    }
    if (!(surveyed instanceof Held.Sized(int length)) || total != length) {
      throw changed(jar, new IOException(entry.getName() + " shrank"));
    }
    return new Held.Bytes(start, (int) total, (int) crc.getValue());
  }

  /// Reads an entry that passed the bound to its end, and tells whether its data ended in a failure
  /// to inflate.
  private static Held pastTheBound(EntryData data, byte[] block) throws EngineIoException {
    try {
      int read = data.read(block);
      while (read >= 0) {
        read = data.read(block);
      }
      return new Held.TooLarge(false);
    } catch (EntryData.Damaged _) {
      return new Held.TooLarge(true);
    }
  }

  /// The bytes of a version file. One past the bound on an entry is no accepted file, so it is not
  /// read on and gives no bytes.
  private static byte[] versionBytes(Jar jar, ZipEntry entry)
      throws EntryData.Damaged, EngineIoException {
    var bytes = new ByteArrayOutputStream();
    byte[] block = new byte[BLOCK];

    try (EntryData data = EntryData.open(jar.zip(), entry, jar.name())) {
      for (int n = data.read(block); n >= 0 && bytes.size() <= Bounds.ENTRY; n = data.read(block)) {
        bytes.write(block, 0, n);
      }
    }
    return bytes.size() > Bounds.ENTRY ? new byte[0] : bytes.toByteArray();
  }

  /// The first cause that holds for a jar whose entries could all be inflated, if any.
  private Optional<Cause> refusal(Jar jar, Names names, Contents contents) {
    if (names.duplicate()) {
      return Optional.of(Cause.DUPLICATE_ENTRY);
    }
    if (jar.kind() != Kind.CLIENT) {
      return Optional.empty();
    }

    if (contents.version().isEmpty()) {
      return Optional.of(Cause.NO_VERSION);
    }
    if (!contents.version().get().equals(game)) {
      return Optional.of(Cause.WRONG_GAME);
    }
    return contents.taken().isEmpty() ? Optional.of(Cause.NO_ASSETS) : Optional.empty();
  }

  /// Keeps the jar as a source, then reads the jars nested in a mod, which come after it in the
  /// order of sources.
  private void accept(Jar jar, SortedMap<String, ZipEntry> read, Contents contents)
      throws EngineIoException {
    sources.add(
        new ReadSource(
            jar.kind(), jar.name(), jar.label(), jar.sequence(), jar.sequence(), contents.taken()));

    if (jar.kind() == Kind.MOD) {
      nested(jar, read);
    }
    endSource(jar.sequence(), sequence - 1);
  }

  /// Notes the last place read below the source at this place, unless the source was refused and
  /// removed meanwhile.
  private void endSource(int at, int last) {
    for (int i = 0; i < sources.size(); i++) {
      if (sources.get(i).sequence() == at) {
        sources.set(i, sources.get(i).endingAt(last));
      }
    }
  }

  /// Reads the nested jars of a mod in order of their entry names, each right after the jar that
  /// holds it. A level past the last is not read, whatever the bytes of its entry.
  private void nested(Jar jar, SortedMap<String, ZipEntry> read) throws EngineIoException {
    for (Map.Entry<String, ZipEntry> entry : read.entrySet()) {
      if (!AssetNames.isNestedJar(entry.getKey())) {
        continue;
      }

      String name = jar.name() + NESTED + entry.getKey();
      boolean readable =
          copying == null ? surveyNested(jar, entry, name) : copyNested(jar, entry, name, copying);
      if (!readable) {
        // The entry cannot be inflated, so the jar that holds it is not a zip file, and the jars
        // below it, read before this one, are as if unread.
        refuseBelow(jar.sequence(), sequence - 1, jar.name());
        return;
      }
    }
  }

  /// Surveys one nested jar and tells whether its entry could be inflated. Each nested entry takes
  /// a place in the order of reading, even one too deep to be read.
  private boolean surveyNested(Jar jar, Map.Entry<String, ZipEntry> entry, String name)
      throws EngineIoException {
    int at = sequence++;
    if (jar.level() + 1 > Bounds.LAST_LEVEL) {
      refuse(at, Cause.NESTED_TOO_DEEP, name);
      return true;
    }
    return readNested(jar, entry, name, at);
  }

  /// Copies from one nested jar if the survey kept it, at the place the survey gave it.
  private boolean copyNested(
      Jar jar, Map.Entry<String, ZipEntry> entry, String name, Copying copying)
      throws EngineIoException {
    Optional<ReadSource> known = copying.take(name);
    return known.isEmpty() || readNested(jar, entry, name, known.get().sequence());
  }

  /// Reads one nested jar, and tells whether the entry could be inflated. The bytes go to a scratch
  /// file of their own, since a zip reader needs a file and the jar may be large.
  private boolean readNested(Jar parent, Map.Entry<String, ZipEntry> entry, String name, int at)
      throws EngineIoException {
    try (Scratch bytes = Scratch.create(scratchFolder)) {
      switch (extract(parent, entry.getValue(), bytes)) {
        case DAMAGED -> {
          return false;
        }
        case TOO_LARGE -> refuse(at, Cause.NESTED_TOO_LARGE, name);
        case WHOLE ->
            readZip(
                bytes.path(),
                Kind.MOD,
                name,
                parent.label() + NESTED + entry.getKey(),
                parent.level() + 1,
                at);
      }
      return true;
    }
  }

  /// Inflates a nested jar into the scratch file, stopping at the first byte past the bound on a
  /// nested jar, which is then not read as a jar.
  private static Extraction extract(Jar jar, ZipEntry entry, Scratch target)
      throws EngineIoException {
    byte[] block = new byte[BLOCK];
    long total = 0;

    try (EntryData data = EntryData.open(jar.zip(), entry, jar.name())) {
      for (int n = data.read(block); n >= 0; n = data.read(block)) {
        total += n;
        if (total > Bounds.NESTED_JAR) {
          return Extraction.TOO_LARGE;
        }
        target.append(block, n);
      }
    } catch (EntryData.Damaged _) {
      return Extraction.DAMAGED;
    }
    return Extraction.WHOLE;
  }

  /// Records a finding for the source at this place. The copy refuses nothing: a source it cannot
  /// use is one the survey would have refused.
  private void refuse(int at, Cause cause, String name) {
    if (copying != null) {
      throw new EngineFault("sources-read-twice-agree", name + " is not as it was when read first");
    }
    findings.add(new Pending(at, Findings.of(cause, name)));
  }

  /// Refuses a source that has been read, as not a zip file, and removes it and the sources read
  /// below it, with their findings, since a refused source gives no entry and its refusal undoes
  /// the reading of what it holds. One finding stays for the place.
  private void refuseBelow(int at, int last, String name) {
    sources.removeIf(source -> source.sequence() >= at && source.sequence() <= last);
    findings.removeIf(pending -> pending.sequence() >= at && pending.sequence() <= last);
    refuse(at, Cause.NOT_A_ZIP, name);
  }
}
