package org.assemblyengine.engine.render.asset;

import java.io.EOFException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;

/// The asset archive given with `--assets`: a zip file whose entries have distinct names, with the
/// fingerprint of its bytes.
///
/// Opening it checks that it is such a file and reads its blockstate, model and texture entries
/// into memory for the asset steps, each of which must inflate to at most 64 MiB and all of which
/// together to at most 512 MiB. A run refuses an archive that fails any of these checks.
public record AssetArchive(String fingerprint, Map<String, byte[]> entries) {
  private static final String ASSETS = "assets/";

  /// The most bytes an entry the run reads may inflate to.
  private static final int MOST_BYTES = 67_108_864;

  /// The most bytes the entries the run reads may inflate to together.
  private static final long MOST_TOTAL_BYTES = 536_870_912;

  /// Copies the entry map while keeping the byte arrays the archive read.
  public AssetArchive {
    entries = Map.copyOf(entries);
  }

  /// Opens the archive at a path, which the command line gave and `file` resolves against the
  /// working directory. A path with no file, or one that is not a zip file (a directory included,
  /// which no zip reader opens), is a refusal; a failure to read a file that is there is an I/O
  /// failure.
  public static Outcome<AssetArchive> open(String path, Path file) throws EngineIoException {
    if (!Files.exists(file)) {
      return unreadable(path, Cause.MISSING);
    }
    if (!Files.isRegularFile(file)) {
      return unreadable(path, Cause.NOT_A_ZIP);
    }

    // Streamed, so an archive of any size on disk is hashed without being held.
    Fingerprint fingerprint;
    try (var bytes = Files.newInputStream(file)) {
      fingerprint = Fingerprint.of(bytes);
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the asset archive", e);
    }

    var assets = new LinkedHashMap<String, byte[]>();
    long left = MOST_TOTAL_BYTES;
    try (var zip = new ZipFile(file.toFile())) {
      Set<String> names = new TreeSet<>(CodePointOrder.INSTANCE);
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry entry = entries.nextElement();
        if (!names.add(entry.getName())) {
          return unreadable(path, Cause.DUPLICATE_ENTRY);
        }

        if (isRead(entry.getName())) {
          // A damaged entry makes the file unreadable as a zip file, like a damaged directory. The
          // read stops a byte past the nearer bound, whatever size the zip file records for the
          // entry, so the entries held never pass the bound on their total by more than a byte.
          int most = (int) Math.min(MOST_BYTES, left);
          byte[] content;
          try (var data = zip.getInputStream(entry)) {
            content = data.readNBytes(most + 1);
          }

          if (content.length > MOST_BYTES) {
            return unreadable(path, Cause.ENTRY_TOO_LARGE);
          }
          if (content.length > left) {
            return unreadable(path, Cause.ENTRIES_TOO_LARGE);
          }

          left -= content.length;
          assets.put(entry.getName(), content);
        }
      }
    } catch (ZipException | EOFException _) {
      return unreadable(path, Cause.NOT_A_ZIP);
    } catch (IOException e) {
      throw new EngineIoException(path, "reading the asset archive", e);
    }

    return new Outcome.Done<>(new AssetArchive(fingerprint.text(), assets));
  }

  /// Whether a name is `assets/<ns>/blockstates/<path>.json`, `assets/<ns>/models/<path>.json` or
  /// `assets/<ns>/textures/<path>.png` for some namespace and path, each any text. Each kind's
  /// directory ends with a `/` and no extension holds one, so a name that holds the directory and
  /// ends with the extension holds the directory before the extension.
  private static boolean isRead(String name) {
    if (!name.startsWith(ASSETS)) {
      return false;
    }
    String rest = name.substring(ASSETS.length());
    boolean json = rest.contains("/blockstates/") || rest.contains("/models/");
    return (json && rest.endsWith(".json"))
        || (rest.contains("/textures/") && rest.endsWith(".png"));
  }

  private static Outcome.Refused<AssetArchive> unreadable(String path, Cause cause) {
    return new Outcome.Refused<>(
        List.of(new Finding.Named(Code.RENDER_ASSETS, cause, Place.NONE, path)));
  }
}
