package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.engine.solve.PartClasses;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.platform.commons.util.ExceptionUtils;

/// A job case: the solved element and its kind's members, then the solves of one worker, each what
/// its solver does and what `ae serve` sends, in the order they happen, and what the worker gives
/// `ae serve`. The solver is scripted by the lines, and what the worker gave is compared with them.
final class JobCases {
  private static final String COMPONENT = "fixture.roads";
  private static final Box CELL = new Box(new Position(0, 0, 0), new Position(0, 0, 0));

  private JobCases() {}

  static void run(List<String> lines) throws InterruptedException {
    Name element = new Name(lines.getFirst().split(" ", -1)[1]);
    var dataFiles = new ArrayList<Name>();
    int at = 1;
    while (lines.get(at).startsWith("member ")) {
      String[] fields = lines.get(at).split(" ", -1);
      if (fields[2].equals("DATA_FILE")) {
        dataFiles.add(new Name(fields[1]));
      }
      at++;
    }

    while (at < lines.size()) {
      assertEquals("start", lines.get(at), "a solve begins with start");
      int end = at + 1;
      while (end < lines.size() && !lines.get(end).equals("start")) {
        end++;
      }
      solve(lines.subList(at + 1, end), element, dataFiles);
      at = end;
    }
  }

  /// One solve: the solver acts out the lines before its end, ends as its end line says, and the
  /// lines after `gives` are progress it reports late.
  private static void solve(List<String> lines, Name element, List<Name> dataFiles)
      throws InterruptedException {
    int gives = 0;
    while (!lines.get(gives).startsWith("gives ")) {
      gives++;
    }
    List<String> acts = lines.subList(0, gives - 1);
    String ending = lines.get(gives - 1);

    var sent = Collections.synchronizedList(new ArrayList<String>());
    var job = new AtomicReference<SolveJob>();
    var seen = Collections.synchronizedList(new ArrayList<String>());
    var channel = new AtomicReference<Job>();
    var release = new CountDownLatch(1);
    var solver =
        new SolverDeclaration(
            new Name("solve"),
            List.of(new Name("route")),
            (problem, given) -> {
              channel.set(given);
              for (String act : acts) {
                seen.add(act(act, given, job.get(), sent));
              }
              return ended(ending, release);
            });
    var offered = new OfferedSolver(COMPONENT, solver);
    var loader =
        new PartClassLoader(
            COMPONENT, new PartClasses.Read(new TreeMap<>()), JobCases.class.getClassLoader());
    var catalog =
        new Catalog(
            List.of(COMPONENT),
            List.of(),
            List.of(offered),
            List.of(),
            new TreeMap<>(Map.of(COMPONENT, loader)),
            new Calls());
    job.set(new SolveJob(catalog, (done, total) -> sent.add(progress(done, total))));

    var end = new AtomicReference<JobEnd>();
    Thread solving =
        Thread.ofPlatform()
            .start(() -> end.set(job.get().run(offered, (Problem) null, element, dataFiles)));
    if (ending.equals("hangs")) {
      // A solve that does not return gives nothing while it holds the worker.
      assertTrue(!solving.join(java.time.Duration.ofMillis(300)), "a hung solve has not returned");
      assertEquals("gives nothing", lines.get(gives), "a hung solve gives nothing");
      release.countDown();
      assertTrue(solving.join(java.time.Duration.ofSeconds(10)), "the released solve returned");
    } else {
      assertTrue(solving.join(java.time.Duration.ofSeconds(10)), "the solve returned");
      assertEquals(lines.get(gives), "gives " + given(end.get()), "what the worker gave");
    }
    // Each act is written as it should turn out, so what the scripted solver saw is the line again.
    assertEquals(acts, seen, "what the solver's calls gave");

    for (String late : lines.subList(gives + 1, lines.size())) {
      int before = sent.size();
      String result = act(late, channel.get(), job.get(), sent);
      assertEquals(late, result, "a progress after the solve");
      assertEquals(before, sent.size(), "nothing after the solve reaches ae serve");
    }
  }

  /// Does one act of a solve and gives the line that describes what happened.
  private static String act(String line, Job job, SolveJob running, List<String> sent) {
    String[] fields = line.split(" ", -1);
    return switch (fields[0]) {
      case "progress" -> {
        int before = sent.size();
        long done = Long.parseLong(fields[1]);
        try {
          if (fields[2].equals("-")) {
            job.progress(done);
          } else {
            job.progress(done, Long.parseLong(fields[2]));
          }
        } catch (IllegalArgumentException refused) {
          yield "progress " + fields[1] + " " + fields[2] + " IllegalArgumentException";
        }
        boolean reached =
            sent.size() == before + 1 && sent.getLast().equals(fields[1] + " " + fields[2]);
        yield "progress " + fields[1] + " " + fields[2] + (reached ? " sent" : " dropped");
      }
      case "cancel" -> {
        running.cancel();
        yield "cancel";
      }
      case "cancelled" -> "cancelled " + job.cancelled();
      default -> throw new AssertionError("no act " + line);
    };
  }

  /// What the solver does at its end.
  private static Outcome ended(String line, CountDownLatch release) {
    String[] fields = line.split(" ", 3);
    return switch (fields[0]) {
      case "returns" ->
          switch (fields[1]) {
            case "solution" -> {
              String[] parts = line.split(" ", -1);
              yield new Solution(
                  new Name(parts[2]),
                  ByteBuffer.wrap(new byte[] {1}),
                  "solved",
                  stops(Integer.parseInt(parts[3])));
            }
            case "stopped" -> new Stopped("no route", stops(Integer.parseInt(fields[2])));
            case "null" -> null;
            default -> throw new AssertionError("no end " + line);
          };
      case "throws" -> {
        throw ExceptionUtils.throwAsUncheckedException(
            throwable(fields[1], fields.length > 2 ? fields[2] : null));
      }
      case "hangs" -> {
        try {
          release.await(1, TimeUnit.MINUTES);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
        yield new Stopped("released", List.of());
      }
      default -> throw new AssertionError("no end " + line);
    };
  }

  private static List<Stop> stops(int count) {
    var stops = new ArrayList<Stop>();
    for (int i = 0; i < count; i++) {
      stops.add(new Stop("stop " + i, CELL));
    }
    return stops;
  }

  private static Throwable throwable(String name, String message) {
    try {
      Class<?> type = Class.forName(name);
      return message == null
          ? (Throwable) type.getConstructor().newInstance()
          : (Throwable) type.getConstructor(String.class).newInstance(message);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError("cannot make " + name, e);
    }
  }

  /// A progress as the case writes it.
  private static String progress(long done, OptionalLong total) {
    return done + " " + (total.isPresent() ? Long.toString(total.getAsLong()) : "-");
  }

  /// What the worker gave, as the case writes it after `gives`.
  private static String given(JobEnd end) {
    return switch (end) {
      case JobEnd.Done done -> "done " + done.solution().stops().size();
      case JobEnd.Proposed _ -> throw new AssertionError("a solve proposes no survey");
      case JobEnd.Stopped stopped -> "stopped " + stopped.outcome().stops().size();
      case JobEnd.Failed failed -> "failed " + failed.summary();
      case JobEnd.Ended _ -> "ended";
    };
  }
}
