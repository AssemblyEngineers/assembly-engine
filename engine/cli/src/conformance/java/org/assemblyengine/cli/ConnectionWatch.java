package org.assemblyengine.cli;

import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/// A proxy selector that goes direct and remembers where each connection was meant to go. A
/// connection of any kind asks the selector for a route first, so a run that leaves no request here
/// contacted nobody.
final class ConnectionWatch extends ProxySelector {
  private final List<URI> requests = new CopyOnWriteArrayList<>();

  /// Runs a command while this selector is the default one, and restores the earlier one.
  CaseFiles.Run run(List<String> arguments, Path work) {
    ProxySelector before = ProxySelector.getDefault();
    ProxySelector.setDefault(this);
    try {
      return CaseFiles.run(arguments, work);
    } finally {
      ProxySelector.setDefault(before);
    }
  }

  List<URI> requests() {
    return List.copyOf(requests);
  }

  @Override
  public List<Proxy> select(URI uri) {
    requests.add(uri);
    return List.of(Proxy.NO_PROXY);
  }

  @Override
  public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
}
