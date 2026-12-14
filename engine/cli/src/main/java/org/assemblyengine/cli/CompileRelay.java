package org.assemblyengine.cli;

import java.io.IOException;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.lsp.CompileChannel;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;

/// The language server's compile channel over the pipe of `ae serve`, which joins the compile
/// process the language server runs to the front that relays its client.
final class CompileRelay implements CompileChannel {
  private final ChildChannel channel;

  CompileRelay(ChildChannel channel) {
    this.channel = channel;
  }

  @Override
  public Optional<Input> take() throws IOException {
    Optional<Delivery> next = channel.take();
    if (next.isEmpty()) {
      return Optional.empty();
    }
    Input input =
        switch (next.orElseThrow()) {
          case Delivery.Message message -> new Message(message.body());
          case Delivery.Begin begin -> new Begin(begin.params(), begin.initialized(), begin.seed());
          case Delivery.Unreadable _ -> new Unreadable();
          case Delivery.Activate _ -> new Activate();
          case Delivery.Retained _, Delivery.Completed _ ->
              throw new IllegalStateException(
                  "the front handed a compile process a worker's input");
        };
    return Optional.of(input);
  }

  @Override
  public void close() throws IOException {
    channel.close();
  }

  @Override
  public void send(JsonObject message) throws IOException {
    channel.send(message);
  }

  @Override
  public void compileStarted(Started started) throws IOException {
    if (started.identity().isPresent()) {
      channel.compileStarted(started.run(), started.versions(), started.identity().orElseThrow());
    } else {
      channel.compileStarted(started.run(), started.versions());
    }
  }

  @Override
  public void compileEnded(int run) throws IOException {
    channel.compileEnded(run);
  }

  @Override
  public void compiled(int compile) throws IOException {
    channel.compiled(compile);
  }

  @Override
  public void published(String path, Diagnostics diagnostics) throws IOException {
    switch (diagnostics) {
      case SOME -> channel.published(path);
      case SYNTAX -> channel.syntaxPublished(path);
      case NONE -> channel.cleared(path);
    }
  }

  @Override
  public void bound(int compile, String snapshot, JsonObject retained) throws IOException {
    channel.bound(compile, snapshot, retained);
  }

  @Override
  public void prepareBound(int compile, String snapshot, JsonObject retained) throws IOException {
    channel.prepareBound(compile, snapshot, retained);
  }

  @Override
  public void resourceFailed(int compile, String snapshot, java.util.Map<String, Integer> versions)
      throws IOException {
    channel.resourceFailed(compile, snapshot, versions);
  }

  @Override
  public void accepted(JsonObject buffer) throws IOException {
    channel.accepted(buffer);
  }

  @Override
  public void closed(String path) throws IOException {
    channel.closed(path);
  }

  @Override
  public void context(JsonObject context) throws IOException {
    channel.context(context);
  }

  @Override
  public void unblocked() throws IOException {
    channel.unblocked();
  }

  @Override
  public void resynchronization(Resynchronization state) throws IOException {
    switch (state) {
      case WAITING -> channel.resynchronizing();
      case DONE -> channel.resynchronized();
    }
  }

  @Override
  public void resynchronizationTaken(Resynchronization state) throws IOException {
    switch (state) {
      case WAITING -> channel.resynchronizationTakenWaiting();
      case DONE -> channel.resynchronizationTakenDone();
    }
  }
}
