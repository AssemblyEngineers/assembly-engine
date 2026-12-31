package org.assemblyengine.engine.receipt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.assemblyengine.engine.core.EngineFault;

/// The packaged release label follows the writer, independently of the server and plan versions.
final class ReceiptVersion {
  private ReceiptVersion() {}

  /// Read the build's release label only when preparing a new world receipt.
  static String current() {
    try (var input = ReceiptVersion.class.getResourceAsStream("version.txt")) {
      if (input == null) {
        throw new EngineFault("receipt-version-is-packaged", "Missing version.txt");
      }
      return new String(input.readAllBytes(), StandardCharsets.UTF_8).strip();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
