package org.assemblyengine.engine.apply;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.command.IndexVerified;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;

/// `ae index verify` below the command line: reads the receipt store and the whole ownership index
/// under the index lock, after it completes a change a stop left half made, and answers whether
/// they agree with their contracts. It reads no plan, sends no request and loads no extension code.
public final class IndexVerifier {
  private final Path site;

  /// A verifier of the index of the site in the directory.
  public IndexVerifier(Path site) {
    this.site = Objects.requireNonNull(site, "site");
  }

  /// Verifies the index. The lock is held from before the store is read until the answer is known,
  /// so no merge or unmerge changes either in between.
  ///
  /// @throws EngineIoException when a file of the site cannot be read or written
  public Outcome<IndexVerified> verify() throws EngineIoException {
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var store = new ReceiptStore(site);
      return switch (IndexFiles.settled(lock, site, store)) {
        case Outcome.Refused<List<StoredReceipt>> refused -> refused.refusedAs();
        case Outcome.Done<List<StoredReceipt>> receipts ->
            switch (IndexReader.whole(site, receipts.value())) {
              case Reading.Refused<IndexView> refused ->
                  new Outcome.Refused<>(List.of(refused.refusal().finding(Code.INDEX)));
              case Reading.Accepted<IndexView> index -> verified(index.value());
            };
      };
    }
  }

  /// The verified counts and the receipt, when the index has a manifest.
  private static Outcome<IndexVerified> verified(IndexView view) {
    Optional<String> receipt = view.manifest().writtenBy();

    return new Outcome.Done<>(new IndexVerified(view.chunks().size(), receipt, view.recordCount()));
  }
}
