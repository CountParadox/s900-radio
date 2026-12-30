package org.s900.radio;
final class Port {
    static { System.loadLibrary("s900port"); }
    static native int open(String path, int baud);
    static native int read(int fd, byte[] buf, int timeoutMs);
    static native int write(int fd, byte[] data);
    static native void close(int fd);
    static native int control(String path, String value);
}
