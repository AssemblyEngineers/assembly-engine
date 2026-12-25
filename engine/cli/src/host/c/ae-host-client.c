// Stands in for `ae serve`: relays this process's streams to a session of EngineHost, whose class
// comment describes the messages. It is native so that a session costs no start of a JVM.
#include <arpa/inet.h>
#include <errno.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

enum { USAGE = 2, IO_FAILED = 74, HOST_GONE = 137, PIPE_CLOSED = 141 };
enum { CAPACITY = 1 << 16 };

// Whether all the bytes were taken before the other end closed.
static int put(int fd, const void *data, size_t size) {
  const char *next = data;
  while (size > 0) {
    ssize_t written = write(fd, next, size);
    if (written < 0 && errno == EINTR) continue;
    if (written < 0) return 0;
    next += written;
    size -= written;
  }
  return 1;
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

static int put_chunk(int fd, const char *data, uint32_t length) {
  uint32_t ordered = htonl(length);
  return put(fd, &ordered, sizeof ordered) && put(fd, data, length);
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

// Sends the input on, up to its end. It has a thread of its own, so that a caller who does not read
// the output yet can go on writing. A host that takes no more has ended the session, and the thread
// that reads from it learns the status.
static void *send_input(void *connection) {
  static char buffer[CAPACITY];
  int host = *(int *)connection;
  for (;;) {
    ssize_t taken = read(STDIN_FILENO, buffer, sizeof buffer);
    if (taken < 0 && errno == EINTR) continue;
    if (!put_chunk(host, buffer, taken > 0 ? taken : 0) || taken <= 0) return NULL;
  }
}

// Copies chunks to the streams they name until the host sends the exit status, and gives that.
static int copy_output(int host) {
  static char buffer[CAPACITY];
  for (;;) {
    unsigned char stream;
    uint32_t left;
    if (!get(host, &stream, sizeof stream) || !get(host, &left, sizeof left)) return HOST_GONE;
    left = ntohl(left);
    while (left > 0) {
      size_t size = left < sizeof buffer ? left : sizeof buffer;
      if (!get(host, buffer, size)) return HOST_GONE;
      if (stream == 0) return (unsigned char)buffer[0];
      if (!put(stream, buffer, size)) return PIPE_CLOSED;
      left -= size;
    }
  }
}

int main(int count, char **arguments) {
  static char directory[CAPACITY];
  if (count != 2) {
    fputs("usage: ae-host-client <socket>\n", stderr);
    return USAGE;
  }
  // A write to a stream that closed has to fail, since the host may have sent the status before.
  signal(SIGPIPE, SIG_IGN);
  int host = connect_to(arguments[1]);
  if (host < 0 || !getcwd(directory, sizeof directory)
      || !put_chunk(host, directory, strlen(directory))) {
    perror("ae-host-client");
    return IO_FAILED;
  }
  pthread_t input;
  if (pthread_create(&input, NULL, send_input, &host) != 0) {
    fputs("ae-host-client: no thread for the input\n", stderr);
    return IO_FAILED;
  }
  return copy_output(host);
}
