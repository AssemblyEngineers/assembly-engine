package org.assemblyengine.cli;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.ScalarText;

/// What `ae` prints below a refusal or a failure that a person can only solve by setting up their
/// Minecraft server or `servers.json`. The line above it, which every rendering has, names the
/// problem. These texts say what to install and what to write, so that nobody has to know the
/// format of the file before the first command works.
final class ServerSetup {
  /// The last description line of each command that needs a server. Its help goes on with [#guide].
  static final String HELP =
      "The server needs the sync mod, a Fabric mod through which ae reads and changes a Minecraft"
          + " world. How to set it up:";

  private static final String NOT_JSON =
      """
      Check for a missing quote, a comma too many or too few, a name given twice, a number that is
      not whole, and a path with \\ in it, where JSON needs \\\\. Save the file as UTF-8, without a
      byte order mark.
      """;

  private ServerSetup() {}

  /// Where a person reads how to set up a server for the `ae` they run, which may be older than the
  /// latest release.
  static String guide() {
    return "https://assemblyengine.org/docs/" + ToolVersion.current() + "/guides/connect-a-server/";
  }

  private static String guideLine() {
    return "How to set up a server: " + guide() + "\n";
  }

  /// What to do about a finding, or nothing for a finding that is not about `servers.json`.
  static String after(Finding finding, Path world) {
    if (finding instanceof Finding.Plain plain && plain.code() == Code.SERVERS_FILE) {
      String wrong = "What is wrong: " + Lines.printable(plain.detail()) + ".\n";
      return wrong + (plain.cause() == Cause.NOT_A_VALUE ? NOT_JSON : "") + example(world);
    }
    if (finding.code() == Code.UNKNOWN_SERVER && finding.cause() == Cause.SITE_NOT_LISTED) {
      return "Add the folder of this world to the `sites` of that server: " + json(world) + "\n";
    }
    return "";
  }

  /// What to do about a failure, by what is not set up yet.
  static String after(EngineIoException.Setup missing, Path world) {
    return switch (missing) {
      case SERVERS_FILE ->
          """
          There is no such file yet. It tells `ae` how to reach your Minecraft servers, and you write
          it yourself. Keep it outside the world's folder, since it holds the server's key. A relative
          path after --servers starts at the world's folder, so --servers ../servers.json names a file
          next to that folder.
          """
              + example(world);
      case SYNC_SERVER ->
          """
          Nothing on this computer answers at that port. A Minecraft server with the sync mod has to
          be running there. The sync mod is the Fabric mod through which `ae` reads and changes a
          world. Its port is in config/assembly-sync.properties in the server's folder, and is 28741
          if that file names none.
          """
              + guideLine();
    };
  }

  /// A whole file the reader accepts for this world, with only the key and the port to fill in.
  private static String example(Path world) {
    return """
    A file with one server looks like this:

    {
      "sandbox": {
        "port": 28741,
        "key": "your-key",
        "sandbox": true,
        "sites": [{world}]
      }
    }

    The name before the braces is the one that --server takes. The port and the key are those in
    config/assembly-sync.properties in the server's folder. Write "sandbox": true for a server
    that is only for tests, and false for one that people play on.
    """
            .replace("{world}", json(world))
        + guideLine();
  }

  /// A folder as a JSON string. A folder's name may hold what would change the terminal, and both
  /// escapes are ones that JSON reads back.
  private static String json(Path world) {
    String path = ScalarText.replaced(world.toAbsolutePath().normalize().toString());
    return Lines.printable(
        new String(CanonicalJson.write(new JsonString(path)), StandardCharsets.UTF_8));
  }
}
