package org.assemblyengine.build.fixtures;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/// A decoded offer: the identity compared for retirement and the traversal evidence for binding.
public record CanonicalOffer(Identity identity, boolean traversal) {
  private static final String NAME = "[a-z][a-z0-9_]*";
  private static final Pattern JOB = Pattern.compile("[a-f0-9]{64}");
  private static final Pattern DIGEST = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern DIRECTORY =
      Pattern.compile("data/stores/" + NAME + "(?:\\." + NAME + ")*");
  private static final Pattern STORE_NAME =
      Pattern.compile("(?:" + NAME + "/)?(?=[^/]{1,128}\\z)" + NAME + "(?:\\.[a-z0-9_]+)?");
  private static final Pattern SOURCE =
      Pattern.compile("(?:.*/)?\\.ae/jobs/[0-9a-f]{64}/solution", Pattern.DOTALL);
  private static final Pattern TARGET =
      Pattern.compile("(?:.*/)?data/solved/" + NAME + "\\." + NAME, Pattern.DOTALL);

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("unsupported offer");
  }

  private static void digest(String value) {
    require(value != null && DIGEST.matcher(value).matches());
  }

  /// Retirement compares the normalized operation sequence and guards, not binding violations.
  public record Identity(String job, Solved solved, Optional<Store> store) {
    public Identity {
      require(job != null && JOB.matcher(job).matches());
    }
  }

  /// A staged artifact and its complete site-relative destination.
  public record Move(String source, String destination, String fingerprint) {
    public Move {
      digest(fingerprint);
    }
  }

  /// A guarded solved-file replacement and its retained document.
  public record Solved(
      String design,
      Long version,
      String designFingerprint,
      String previousFingerprint,
      Move move) {
    public Solved {
      require(version == null || version >= Integer.MIN_VALUE && version <= Integer.MAX_VALUE);
      digest(designFingerprint);
      if (previousFingerprint != null) digest(previousFingerprint);
      require(
          SOURCE.matcher(move.source()).matches() && TARGET.matcher(move.destination()).matches());
    }
  }

  /// A companion's qualified store name, which binding checks independently of its endpoints.
  public record Companion(String name, Move move) {
    public Companion {
      require(STORE_NAME.matcher(name).matches());
    }
  }

  /// The store guard and ordered companion operations following the solved replacement.
  public record Store(
      String directory,
      String fingerprint,
      String designFingerprint,
      String solutionFingerprint,
      List<Companion> files) {
    public Store {
      require(DIRECTORY.matcher(directory).matches() && files.size() <= 1024);
      digest(fingerprint);
      digest(designFingerprint);
      digest(solutionFingerprint);
      files = List.copyOf(files);
      for (int i = 1; i < files.size(); i++)
        if (SceneJson.compareCodePoints(files.get(i - 1).name(), files.get(i).name()) > 0)
          throw new IllegalArgumentException("descending move list");
    }
  }

  /// Decodes one offer without filesystem lookup, preserving parent steps separately from identity.
  public static final class Paths {
    private final List<String> root;
    private boolean traversal;

    /// Starts a fresh decode at the trusted absolute site root.
    public Paths(Path root) {
      String absolute =
          root.toAbsolutePath().toString().replace(root.getFileSystem().getSeparator(), "/");
      this.root = java.util.Arrays.stream(absolute.split("/")).filter(s -> !s.isEmpty()).toList();
    }

    /// Returns the decoded, normalized relative name without following any entry.
    public String decode(String text) {
      String raw = absoluteFilePath(text);
      var segments = new ArrayList<String>();
      for (String part : raw.split("/")) {
        String segment = segment(part);
        if (segment.equals("..")) {
          // Binding needs this evidence even when normalization stays within the site.
          traversal = true;
          if (!segments.isEmpty()) segments.removeLast();
        } else if (!segment.isEmpty() && !segment.equals(".")) segments.add(segment);
      }
      require(segments.size() > root.size() && segments.subList(0, root.size()).equals(root));
      return String.join("/", segments.subList(root.size(), segments.size()));
    }

    private static String absoluteFilePath(String text) {
      require(text != null && text.chars().allMatch(c -> c < 128));
      URI uri = URI.create(text);
      String authority = uri.getRawAuthority();
      require(
          "file".equalsIgnoreCase(uri.getScheme())
              && !uri.isOpaque()
              && (authority == null || "localhost".equalsIgnoreCase(authority))
              && uri.getRawQuery() == null
              && uri.getRawFragment() == null);
      String raw = uri.getRawPath();
      if (raw == null || !raw.startsWith("/") || raw.endsWith("/"))
        throw new IllegalArgumentException("expected an absolute file path");
      return raw;
    }

    /// Decodes exactly one UTF-8 segment, never treating an escaped slash as a delimiter.
    private static String segment(String raw) {
      if (!raw.contains("%")) return raw;
      var bytes = ByteBuffer.allocate(raw.length());
      for (int i = 0; i < raw.length(); i++) {
        int c = raw.charAt(i);
        if (c == '%') {
          c = Integer.parseInt(raw, i + 1, i + 3, 16);
          i += 2;
          require(c != '/' && c != 0);
        }
        bytes.put((byte) c);
      }
      try {
        return StandardCharsets.UTF_8.newDecoder().decode(bytes.flip()).toString();
      } catch (CharacterCodingException invalid) {
        throw new IllegalArgumentException("invalid UTF-8", invalid);
      }
    }

    /// Carries traversal evidence into binding without making it part of retirement identity.
    public CanonicalOffer finish(Identity identity) {
      return new CanonicalOffer(identity, traversal);
    }
  }
}
