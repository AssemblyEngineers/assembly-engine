package org.assemblyengine.cli;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;

/// Linux's ordinary-stream provider anchors companion operations at a live procfs descriptor.
record LinuxStoreDirectory(StoreDescriptor descriptor) implements StoreDirectory {

  @Override
  public StoreDirectory child(Path name) throws IOException {
    return new LinuxStoreDirectory(descriptor.directory(name));
  }

  @Override
  public String firstDirectoryOutside(Set<String> names) throws IOException {
    try (var listing = Files.newDirectoryStream(descriptor.alias())) {
      return StoreDirectory.firstDirectoryOutside(this, listing, names);
    }
  }

  @Override
  public boolean isEmpty() throws IOException {
    try (var listing = Files.newDirectoryStream(descriptor.alias())) {
      return !listing.iterator().hasNext();
    }
  }

  @Override
  public BasicFileAttributes attributes(Path name) throws IOException {
    return Files.readAttributes(
        descriptor.alias().resolve(StoreDirectory.name(name)),
        BasicFileAttributes.class,
        NOFOLLOW_LINKS);
  }

  @Override
  public SeekableByteChannel channel(Path name, Set<OpenOption> options) throws IOException {
    return Files.newByteChannel(descriptor.alias().resolve(StoreDirectory.name(name)), options);
  }

  @Override
  public void createChild(Path parent, Path child) throws IOException {
    Files.createDirectory(descriptor.alias().resolve(StoreDirectory.name(child)));
  }

  @Override
  public void deleteFile(Path name) throws IOException {
    Files.delete(descriptor.alias().resolve(StoreDirectory.name(name)));
  }

  @Override
  public void replace(Path source, Path destination) throws IOException {
    Path parent = descriptor.alias();
    Files.move(
        parent.resolve(StoreDirectory.name(source)),
        parent.resolve(StoreDirectory.name(destination)),
        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
  }

  @Override
  public void deleteDirectory(Path name) throws IOException {
    Files.delete(descriptor.alias().resolve(StoreDirectory.name(name)));
  }

  @Override
  public void close() throws IOException {
    descriptor.close();
  }
}
