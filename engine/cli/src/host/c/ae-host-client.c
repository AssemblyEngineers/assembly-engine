// Stands in for `ae serve`: relays this process's streams to a session of EngineHost, whose class
// comment describes the messages. It is native so that a session costs no start of a JVM.
#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

enum { USAGE = 2, IO_FAILED = 74, HOST_GONE = 137, PIPE_CLOSED = 141 };

static void put(int fd, const void *data, size_t size) {
  const char *next = data;
  while (size > 0) {
    ssize_t written = write(fd, next, size);
    if (written < 0) {
      if (errno == EINTR) continue;
      exit(PIPE_CLOSED);
    }
    next += written;
    size -= written;
  }
}

// Whether all the bytes came before the host ended the connection.
static int get(int fd, void *data, size_t size) {
  char *next = data;
  while (size > 0) {
    ssize_t taken = read(fd, next, size);
    if (taken < 0 && errno == EINTR) continue;
    if (taken <= 0) return 0;
    next += taken;
    size -= taken;
  }
  return 1;
}

static void put_length(int fd, uint32_t length) {
  uint32_t ordered = htonl(length);
  put(fd, &ordered, sizeof ordered);
}

static int connect_to(const char *path) {
  struct sockaddr_un address = {.sun_family = AF_UNIX};
  if (strlen(path) >= sizeof address.sun_path) {
    errno = ENAMETOOLONG;
    return -1;
  }
  strcpy(address.sun_path, path);
  int host = socket(AF_UNIX, SOCK_STREAM, 0);
  if (host < 0 || connect(host, (struct sockaddr *)&address, sizeof address) != 0) return -1;
  return host;
}

// Copies one chunk to the stream it names. Gives the exit status the host sent, or -1 to go on.
static int from_host(int host, char *buffer, size_t capacity) {
  unsigned char stream;
  uint32_t left;
  if (!get(host, &stream, sizeof stream) || !get(host, &left, sizeof left)) return HOST_GONE;
  left = ntohl(left);
  while (left > 0) {
    size_t size = left < capacity ? left : capacity;
    if (!get(host, buffer, size)) return HOST_GONE;
    if (stream == 0) return (unsigned char)buffer[0];
    put(stream, buffer, size);
    left -= size;
  }
  return -1;
}

int main(int count, char **arguments) {
  static char buffer[1 << 16];
  if (count != 2) {
    fputs("usage: ae-host-client <socket>\n", stderr);
    return USAGE;
  }
  int host = connect_to(arguments[1]);
  if (host < 0 || !getcwd(buffer, sizeof buffer)) {
    perror("ae-host-client");
    return IO_FAILED;
  }
  put_length(host, strlen(buffer));
  put(host, buffer, strlen(buffer));

  struct pollfd waits[2] = {{STDIN_FILENO, POLLIN, 0}, {host, POLLIN, 0}};
  for (;;) {
    if (poll(waits, 2, -1) < 0) {
      if (errno == EINTR) continue;
      return IO_FAILED;
    }
    if (waits[1].revents) {
      int status = from_host(host, buffer, sizeof buffer);
      if (status >= 0) return status;
    }
    if (waits[0].revents) {
      ssize_t taken = read(STDIN_FILENO, buffer, sizeof buffer);
      if (taken < 0 && errno == EINTR) continue;
      put_length(host, taken > 0 ? taken : 0);
      if (taken > 0) {
        put(host, buffer, taken);
      } else {
        waits[0].fd = -1;
      }
    }
  }
}
