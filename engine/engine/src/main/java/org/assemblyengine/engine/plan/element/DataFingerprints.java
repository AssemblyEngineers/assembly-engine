package org.assemblyengine.engine.plan.element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.canonical.json.Fingerprint;

/// One review repeatedly captures the same data for the editor inputs, the model and the named
/// element digests. Each capture still supplies its own bytes. Only a complete byte match can reuse
/// a fingerprint, even when a proposal replaces a file at the same path.
public final class DataFingerprints {
  private static final ScopedValue<DataFingerprints> REVIEW = ScopedValue.newInstance();
  static final ScopedValue<Consumer<byte[]>> HASHED = ScopedValue.newInstance();
  static final ScopedValue<Consumer<Fingerprint>> STREAMED = ScopedValue.newInstance();
  private static final int BYTE_LIMIT = 64 * 1024 * 1024;
  private static final int FILE_LIMIT = 4096;
  private final Map<Path, Map.Entry<byte[], Fingerprint>> storeFiles = new LinkedHashMap<>();
  private final TreeMap<byte[], Fingerprint> captured =
      new TreeMap<>(
          Comparator.<byte[]>comparingInt(bytes -> bytes.length)
              .thenComparing(Arrays::compareUnsigned));
  private final Function<byte[], Fingerprint> hash;
  private int remaining = BYTE_LIMIT;

  DataFingerprints(Function<byte[], Fingerprint> hash) {
    this.hash = hash;
  }

  /// Give the staged compiles one bounded set of retained captures.
  public static <T, X extends Throwable> T sharing(ScopedValue.CallableOp<T, X> operation)
      throws X {
    return new DataFingerprints(
            bytes -> {
              if (HASHED.isBound()) HASHED.get().accept(bytes.clone());
              return Fingerprint.of(bytes);
            })
        .during(operation);
  }

  <T, X extends Throwable> T during(ScopedValue.CallableOp<T, X> operation) throws X {
    return ScopedValue.where(REVIEW, this).call(operation);
  }

  /// Outside a review the caller needs no retained copy.
  public static Fingerprint of(byte[] bytes) {
    return REVIEW.isBound() ? REVIEW.get().fingerprint(bytes) : Fingerprint.of(bytes);
  }

  /// A fresh stream supplies its bytes even on a hit. A size hint can only bound a read, never
  /// establish identity. Oversize files remain streaming, including files that grow.
  public static Fingerprint of(InputStream input, long size) throws IOException {
    if (!REVIEW.isBound() || size < 0 || size > BYTE_LIMIT) return streaming(input);
    byte[] bytes = input.readNBytes((int) size + 1);
    if (bytes.length <= size) return of(bytes);
    return streaming(new SequenceInputStream(new ByteArrayInputStream(bytes), input));
  }

  /// Count actual uncached stream digests separately, without retaining the stream.
  private static Fingerprint streaming(InputStream input) throws IOException {
    var fingerprint = Fingerprint.of(input);
    if (STREAMED.isBound()) STREAMED.get().accept(fingerprint);
    return fingerprint;
  }

  /// Index only the review's private byte keys, within its existing file count limit.
  public static Fingerprint store(Path path, byte[] bytes) {
    if (!REVIEW.isBound()) return Fingerprint.of(bytes);
    var review = REVIEW.get();
    var fingerprint = review.fingerprint(bytes);
    var entry = review.captured.ceilingEntry(bytes);
    if (entry != null
        && Arrays.equals(entry.getKey(), bytes)
        && (review.storeFiles.size() < FILE_LIMIT || review.storeFiles.containsKey(path))) {
      review.storeFiles.put(path, entry);
    }
    return fingerprint;
  }

  /// Compare a store file to exact retained bytes with the store's existing scratch buffer. A miss
  /// leaves the channel at its start so the ordinary bounded stream digest can run.
  public static Fingerprint store(
      Path path,
      SeekableByteChannel channel,
      int size,
      ByteBuffer block,
      ScopedValue.CallableOp<Fingerprint, IOException> fallback)
      throws IOException {
    if (REVIEW.isBound()) {
      var review = REVIEW.get();
      var entry = review.storeFiles.get(path);
      if (entry != null && entry.getKey().length == size) {
        if (matches(channel, block, entry.getKey())) return entry.getValue();
        channel.position(0);
      }
    }
    var fingerprint = fallback.call();
    if (STREAMED.isBound()) STREAMED.get().accept(fingerprint);
    return fingerprint;
  }

  /// Read from the pinned file itself, even when its size and path are unchanged.
  private static boolean matches(SeekableByteChannel channel, ByteBuffer block, byte[] bytes)
      throws IOException {
    for (int offset = 0; offset < bytes.length; ) {
      block.clear().limit(Math.min(bytes.length - offset, block.capacity()));
      int count = channel.read(block);
      if (count <= 0
          || Arrays.mismatch(
                  bytes,
                  offset,
                  offset + count,
                  block.array(),
                  block.arrayOffset(),
                  block.arrayOffset() + count)
              >= 0) return false;
      offset += count;
    }
    return true;
  }

  /// The retained key is private and the fingerprint is computed from that very copy. A caller may
  /// replace or reuse its array without changing the meaning of the key.
  private synchronized Fingerprint fingerprint(byte[] bytes) {
    var saved = captured.get(bytes);
    if (saved != null) return saved;
    if (bytes.length > remaining || captured.size() == FILE_LIMIT) return hash.apply(bytes);
    var copy = bytes.clone();
    var fingerprint = hash.apply(copy);
    captured.put(copy, fingerprint);
    remaining -= copy.length;
    return fingerprint;
  }
}
