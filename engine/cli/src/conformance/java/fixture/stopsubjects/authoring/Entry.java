package fixture.stopsubjects.authoring;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Returns the configured stops from an isolated authoring part calling only the exposed API.
public final class Entry implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            new Name("route"), List.of(new Name("platform")), (_, job) -> solve(job)));
  }

  /// Loads the test driver's isolated controls and returns the requested solver outcome.
  private static Outcome solve(Job job) {
    try (var input = new DataInputStream(Files.newInputStream(Path.of("solver-stops")))) {
      String member = input.readUTF();
      String summary = input.readUTF();
      var stops = new ArrayList<Stop>();
      for (int left = input.readInt(); left > 0; left--) stops.add(stop(input));

      diagnostics(input);
      var stores = new ArrayList<StoreFile>();
      for (int left = input.readInt(); left > 0; left--) {
        stores.add(
            new StoreFile(StoreName.parse(input.readUTF()), ByteBuffer.wrap(new byte[] {1})));
      }
      if (input.readBoolean()) awaitRelease(job);
      return member.isEmpty()
          ? new Stopped(summary, stops)
          : new Solution(new Name(member), ByteBuffer.wrap(new byte[] {2}), summary, stops, stores);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Leaves only the requested diagnostic artifacts in the isolated job directory.
  private static void diagnostics(DataInputStream input) throws IOException {
    int count = input.readInt();
    if (count == 0) return;

    try (var paths = Files.list(Path.of(".ae-world/jobs"))) {
      Path directory = paths.filter(Files::isDirectory).toList().getFirst();
      for (int left = count; left > 0; left--) {
        Files.writeString(directory.resolve(input.readUTF()), "{}\n", StandardCharsets.UTF_8);
      }
    }
  }

  /// Holds a live job after it pins its binding, allowing the client to publish a newer compile.
  private static void awaitRelease(Job job) {
    job.progress(1);
    Path released = Path.of("solver-stops-release");
    while (!Files.exists(released) && !job.cancelled()) {
      try {
        Thread.sleep(10);
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("stop fixture was interrupted", interrupted);
      }
    }
  }

  /// Uses the exact constructor for each supplied setting path.
  private static Stop stop(DataInputStream input) throws IOException {
    String reason = input.readUTF();
    var box = new Box(position(input), position(input));
    if (!input.readBoolean()) return new Stop(reason, box);

    var element = new Name(input.readUTF());
    var member = new Name(input.readUTF());
    if (!input.readBoolean()) return new Stop(reason, box, new StopSubject(element, member));
    int row = input.readInt();
    var subject =
        input.readBoolean()
            ? new StopSubject(element, member, row, new Name(input.readUTF()))
            : new StopSubject(element, member, row);
    return new Stop(reason, box, subject);
  }

  private static Position position(DataInputStream input) throws IOException {
    return new Position(input.readLong(), input.readLong(), input.readLong());
  }
}
