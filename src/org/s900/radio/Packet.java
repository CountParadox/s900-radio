package org.s900.radio;

/** Frame: A5 50, type, opcode, length (BE), checksum (BE), payload. Checksum is the Internet one's-complement sum. */
final class Packet {
    static final int READ = 0, WRITE = 1, REPORT = 2, REPLY = 0x80;
    final int type, op; final byte[] data;
    Packet(int type, int op, byte[] data) { this.type = type; this.op = op; this.data = data == null ? new byte[0] : data; }

    static int sum(byte[] h, int off, byte[] d) {
        long s = 0;
        for (int i = 0; i < 8; i += 2) s += (h[off + i] & 255) << 8 | h[off + i + 1] & 255;
        for (int i = 0; i < d.length; i += 2) s += (d[i] & 255) << 8 | (i + 1 < d.length ? d[i + 1] & 255 : 0);
        while (s >> 16 != 0) s = (s & 0xffff) + (s >> 16);
        return (int) ~s & 0xffff;
    }
    byte[] encode() {
        byte[] b = new byte[8 + data.length];
        b[0] = (byte) 0xA5; b[1] = 0x50; b[2] = (byte) type; b[3] = (byte) op;
        b[4] = (byte) (data.length >> 8); b[5] = (byte) data.length;
        int c = sum(b, 0, data);
        b[6] = (byte) (c >> 8); b[7] = (byte) c;
        System.arraycopy(data, 0, b, 8, data.length);
        return b;
    }
    int u16(int o) { return data.length < o + 2 ? -1 : (data[o] & 255) << 8 | data[o + 1] & 255; }
    int i32(int o) { return data.length < o + 4 ? 0 : u16(o) << 16 | u16(o + 2); }

    /** Reassembles frames from serial chunks and skips noise. */
    static final class Decoder {
        private byte[] b = new byte[4096]; private int n; int bad;
        void add(byte[] src, int len) {
            if (n + len > b.length) n = 0;
            System.arraycopy(src, 0, b, n, len); n += len;
        }
        Packet next() {
            int o = 0;
            try {
                while (n - o >= 8) {
                    int len = (b[o + 4] & 255) << 8 | b[o + 5] & 255;
                    if ((b[o] & 255) != 0xA5 || b[o + 1] != 0x50 || len > 1024) { o++; continue; }
                    if (n - o < 8 + len) return null;
                    byte[] d = java.util.Arrays.copyOfRange(b, o + 8, o + 8 + len);
                    if (sum(b, o, d) != 0) { bad++; o++; continue; }
                    Packet p = new Packet(b[o + 2] & 255, b[o + 3] & 255, d);
                    o += 8 + len;
                    return p;
                }
                return null;
            } finally { System.arraycopy(b, o, b, 0, n - o); n -= o; }
        }
    }
}
