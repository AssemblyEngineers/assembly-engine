// Stands in for `ae serve`: relays this process's streams to a session of EngineHost.
#include <errno.h>
#include <arpa/inet.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
extern char **environ;
static void put(int fd, const void *data, size_t n) {
  const char *p = data;
  while (n) { ssize_t w = write(fd, p, n); if (w < 0) { if (errno == EINTR) continue; exit(141); } p += w; n -= w; }
}
static int get(int fd, void *data, size_t n) {
  char *p = data;
  while (n) { ssize_t r = read(fd, p, n); if (r < 0 && errno == EINTR) continue; if (r <= 0) return 0; p += r; n -= r; }
  return 1;
}
static void number(int fd, uint32_t v) { v = htonl(v); put(fd, &v, 4); }
static void text(int fd, const char *s, size_t n) { number(fd, n); put(fd, s, n); }
int main(int argc, char **argv) {
  struct sockaddr_un a = {.sun_family = AF_UNIX};
  if (argc != 2 || strlen(argv[1]) >= sizeof a.sun_path) return 2;
  strcpy(a.sun_path, argv[1]);
  int s = socket(AF_UNIX, SOCK_STREAM, 0);
  if (connect(s, (struct sockaddr *)&a, sizeof a)) { perror("ae host"); return 74; }
  char cwd[4096];
  if (!getcwd(cwd, sizeof cwd)) return 74;
  text(s, cwd, strlen(cwd));
  uint32_t n = 0;
  for (char **e = environ; *e; e++) if (strchr(*e, '=')) n++;
  number(s, n);
  for (char **e = environ; *e; e++) { char *q = strchr(*e, '='); if (q) { text(s, *e, q - *e); text(s, q + 1, strlen(q + 1)); } }
  static char buf[1 << 16];
  struct pollfd f[2] = {{0, POLLIN, 0}, {s, POLLIN, 0}};
  for (;;) {
    if (poll(f, 2, -1) < 0) { if (errno == EINTR) continue; return 74; }
    if (f[1].revents) {
      unsigned char h[5];
      if (!get(s, h, 5)) return 137;
      uint32_t left = (uint32_t)h[1] << 24 | h[2] << 16 | h[3] << 8 | h[4];
      while (left) {
        uint32_t k = left < sizeof buf ? left : sizeof buf;
        if (!get(s, buf, k)) return 137;
        if (h[0] == 0) return (unsigned char)buf[0];
        put(h[0], buf, k);
        left -= k;
      }
    }
    if (f[0].revents) {
      ssize_t r = read(0, buf, sizeof buf);
      if (r < 0 && errno == EINTR) continue;
      if (r <= 0) { number(s, 0); f[0].fd = -1; } else { number(s, r); put(s, buf, r); }
    }
  }
}
