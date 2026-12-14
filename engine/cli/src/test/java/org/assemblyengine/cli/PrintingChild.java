package org.assemblyengine.cli;

import java.time.Duration;

/// A child process of `ae serve` whose code prints on standard output a while after it starts, as a
/// component's or a tool's code may: [ServeChild] with one more thread.
public final class PrintingChild {
  /// What the code prints.
  static final String PRINTED = "printed by the code a child runs";

  private PrintingChild() {}

  /// Runs [ServeChild] with the arguments, and prints once it has had time to set its streams.
  public static void main(String[] arguments) {
    Thread.ofPlatform()
        .daemon()
        .start(() -> {
          try {
            Thread.sleep(Duration.ofMillis(500));
          } catch (InterruptedException _) {
            return;
          }
          System.out.println(PRINTED);
          System.out.flush();
        });
    ServeChild.main(arguments);
  }
}
