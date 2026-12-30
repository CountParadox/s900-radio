#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <string.h>
#include <termios.h>
#include <unistd.h>
#define F(n) Java_org_s900_radio_Port_##n
/* 57600 or 115200, 8N1 raw, no flow control. Returns the descriptor, or -errno. */
JNIEXPORT jint JNICALL F(open)(JNIEnv *e, jclass c, jstring p, jint baud) {
  const char *s = (*e)->GetStringUTFChars(e, p, 0);
  int fd = open(s, O_RDWR | O_NOCTTY | O_NONBLOCK), er = errno;
  (*e)->ReleaseStringUTFChars(e, p, s);
  if (fd < 0) return -er;
  struct termios t;
  if (tcgetattr(fd, &t)) { er = errno; close(fd); return -er; }
  cfmakeraw(&t);
  t.c_cflag &= ~(CSTOPB | PARENB | CRTSCTS);
  t.c_cflag |= CS8 | CLOCAL | CREAD;
  speed_t v = baud == 115200 ? B115200 : B57600; cfsetispeed(&t, v); cfsetospeed(&t, v);
  t.c_cc[VMIN] = 0; t.c_cc[VTIME] = 0;
  tcflush(fd, TCIOFLUSH);
  if (tcsetattr(fd, TCSANOW, &t)) { er = errno; close(fd); return -er; }
  return fd;
}
JNIEXPORT jint JNICALL F(read)(JNIEnv *e, jclass c, jint fd, jbyteArray b, jint ms) {
  struct pollfd p = { fd, POLLIN, 0 };
  int r = poll(&p, 1, ms);
  if (r <= 0) return r < 0 && errno != EINTR ? -errno : 0;
  if (!(p.revents & POLLIN)) return -EIO;
  jbyte t[512]; int max = (*e)->GetArrayLength(e, b);
  r = read(fd, t, max < 512 ? max : 512);
  if (r < 0) return errno == EAGAIN ? 0 : -errno;
  (*e)->SetByteArrayRegion(e, b, 0, r, t);
  return r;
}
JNIEXPORT jint JNICALL F(write)(JNIEnv *e, jclass c, jint fd, jbyteArray b) {
  int n = (*e)->GetArrayLength(e, b), o = 0;
  jbyte *d = (*e)->GetByteArrayElements(e, b, 0);
  while (o < n) {
    int r = write(fd, d + o, n - o);
    if (r > 0) o += r;
    else if (errno == EAGAIN) { struct pollfd p = { fd, POLLOUT, 0 }; if (poll(&p, 1, 500) <= 0) break; }
    else if (errno != EINTR) break;
  }
  (*e)->ReleaseByteArrayElements(e, b, d, JNI_ABORT);
  return o == n ? n : -EIO;
}
JNIEXPORT void JNICALL F(close)(JNIEnv *e, jclass c, jint fd) { close(fd); }
/* Writes a short value to a /proc control. Returns 0 or -errno. */
JNIEXPORT jint JNICALL F(control)(JNIEnv *e, jclass c, jstring p, jstring v) {
  const char *s = (*e)->GetStringUTFChars(e, p, 0), *t = (*e)->GetStringUTFChars(e, v, 0);
  int r = 0, fd = open(s, O_RDWR | O_NONBLOCK);
  if (fd < 0) r = -errno;
  else { if (write(fd, t, strlen(t)) < 0) r = -errno; close(fd); }
  (*e)->ReleaseStringUTFChars(e, p, s); (*e)->ReleaseStringUTFChars(e, v, t);
  return r;
}
