package org.assemblyengine.sync.core;

import java.time.Duration;

/// How long the mod waits on a connection that takes no byte of a frame, and how often it looks
/// again. Counting looks rather than reading a clock keeps the wait the same whatever the machine
/// is doing, and a test can shorten both.
///
/// @param writeTimeout the wait after which the mod gives up on a connection
/// @param poll how long each look waits
record StreamTimings(Duration writeTimeout, Duration poll) {
  /// Sixty seconds, looking every tenth of a second.
  static final StreamTimings DEFAULT =
      new StreamTimings(Duration.ofSeconds(60), Duration.ofMillis(100));

  /// How many looks that find nothing make a wait as long as the timeout.
  long looksToGiveUp() {
    return Math.max(1, writeTimeout.toNanos() / poll.toNanos());
  }
}
