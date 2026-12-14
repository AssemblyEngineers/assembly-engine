package org.assemblyengine.engine.assetbuild;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/// Pins what the guard of scratch files holds: a file is guarded from its guard to its release, and
/// a release holds only for the guard it was given for, so a run that is late with its release
/// cannot unguard the file of a run that took the same name.
class ScratchGuardTest {
  private static final Path FILE = Path.of("guard-test", ".ae-assets-0.tmp");

  @Test
  void aFileIsGuardedFromItsGuardToItsRelease() {
    assertFalse(ScratchGuard.guarded(FILE));

    Object token = ScratchGuard.guard(FILE);
    assertTrue(ScratchGuard.guarded(FILE));

    ScratchGuard.release(FILE, token);
    assertFalse(ScratchGuard.guarded(FILE));
  }

  @Test
  void aLateReleaseDoesNotUnguardTheFileOfARunThatTookTheName() {
    Object first = ScratchGuard.guard(FILE);
    ScratchGuard.release(FILE, first);
    Object second = ScratchGuard.guard(FILE);

    ScratchGuard.release(FILE, first);

    assertTrue(ScratchGuard.guarded(FILE));
    ScratchGuard.release(FILE, second);
    assertFalse(ScratchGuard.guarded(FILE));
  }
}
