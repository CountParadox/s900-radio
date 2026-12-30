package org.s900.radio;

import java.util.*;

/** Keys the user has taught, and the logic that works out which signal a newly pressed key sends. No Android calls. */
final class Keys {
    /** Signals this phone's firmware broadcasts: id, pressed, released. Some never send the second one. */
    static final String[][] CASTS = {
        { "b:side", "com.dfl.s02.pttDown", "com.dfl.s02.pttup" },
        { "b:p0", "android.intent.action.P0.down", "android.intent.action.P0.up" },
        { "b:p1", "android.intent.action.P1volume.down", "android.intent.action.P1volume.up" },
        { "b:p2", "android.intent.action.P2.down", "android.intent.action.P2.up" },
        { "b:ptt", "android.intent.action.PTT.down", "android.intent.action.PTT.up" },
        { "b:sos", "android.intent.action.BSOS.down", "android.intent.action.BSOS.up" },
        { "b:swptt", "android.intent.action.SWPTT.down", "android.intent.action.SWPTT.up" },
        { "b:swpoc", "android.intent.action.SWPOC.down", "android.intent.action.SWPOC.up" },
        { "b:volup", "android.intent.action.volumeUpKey.down", "android.intent.action.volumeUpKey.up" },
        { "b:voldown", "android.intent.action.volumeDownKey.down", "android.intent.action.volumeDownKey.up" } };
    static final String MAIN = "b:side";
    static final String[] ACTS = { "ptt", "next", "prev", "tgup", "tgdown", "scan", "monitor", "zone", "power", "volup", "voldown", "none" };
    static final String[] NAMES = { "Push to talk", "Next channel", "Previous channel", "Talkgroup up", "Talkgroup down", "Scan on or off", "Open squelch on or off", "Next zone", "High or low power", "Volume up", "Volume down", "Nothing" };
    /** The jobs a key can have on this radio. */
    static List<String> acts() { List<String> a = new ArrayList<>(Arrays.asList(ACTS)); if (!Model.me.scan) a.remove("scan"); return a; }
    static String name(String act) { int i = Arrays.asList(ACTS).indexOf(act); return i < 0 ? "Nothing" : NAMES[i]; }

    /** The next talkgroup number up or down, wrapping round. "All" (0) is left out because it cannot transmit. */
    static long step(Collection<Long> groups, long now, int d) {
        TreeSet<Long> t = new TreeSet<>(groups); t.remove(0L); if (t.isEmpty()) return now;
        Long r = d > 0 ? t.higher(now) : t.lower(now); return r != null ? r : d > 0 ? t.first() : t.last();
    }

    static final class Key {
        String signal, label, act; boolean up;
        Key(String s, String l, String a, boolean u) { signal = s; label = l; act = a; up = u; }
        boolean everywhere() { return signal.startsWith("b:"); }
    }
    final List<Key> all = new ArrayList<>();

    /**
     * This phone's own controls, as captured from it: signal, name, first action, and whether it reports a release.
     * The "b:" ones are sent with the screen off too. The big side key is separate.
     */
    static final String[][] PRESET = {
        { "b:volup", "Knob right", "volup", "" }, { "b:voldown", "Knob left", "voldown", "" }, { "b:p0", "Left side, top button", "ptt", "1" }, { "b:p1", "Left side, first below PTT", "tgup", "1" },
        { "b:p2", "Left side, second below PTT", "tgdown", "1" }, { "k:27:212", "Right side button", "scan", "1" }, { "b:sos", "Orange button, held down", "none", "1" }, { "k:271:18", "Orange button, short press", "none", "1" } };
    /** The A3 Pro, as seen from it: the knob sends its own key codes. Its volume buttons also work as normal volume keys, so they get no second job. */
    static final String[][] PRESET_A3 = { { "b:ptt", "PTT button", "ptt", "1" }, { "k:279:115", "Knob right", "volup", "" }, { "k:280:114", "Knob left", "voldown", "" }, { "b:p1", "Volume up button", "none", "1" }, { "b:p2", "Volume down button", "none", "1" } };
    /** The same presses also arrive as key codes while the app is open. Those are dropped so that nothing happens twice. */
    static final String[][] TWIN = { { "k:142:88", MAIN }, { "k:268:0", MAIN }, { "k:131:59", "b:volup" }, { "k:269:0", "b:volup" }, { "k:132:60", "b:voldown" }, { "k:270:0", "b:voldown" }, { "k:267:231", "b:p0" }, { "k:24:115", "b:p1" }, { "k:25:114", "b:p2" } };
    static final String[][] TWIN_A3 = { { "k:278:61", "b:ptt" }, { "k:24:115", "b:p1" }, { "k:25:114", "b:p2" } };
    static String twin(String sig) { for (String[] t : Model.me.twins()) if (t[0].equals(sig)) return t[1]; return null; }
    static boolean preset(String sig) { for (String[] p : Model.me.keys()) if (p[0].equals(sig)) return true; return false; }
    static String key(int code, int scan) { return "k:" + code + ":" + scan; }
    /** The big side key also shows up as these key codes. They are never a different key. */
    static boolean main(String sig) { return sig.equals(MAIN) || MAIN.equals(twin(sig)); }

    Key find(String sig) { for (Key k : all) if (k.signal.equals(sig)) return k; return null; }
    void put(Key k) { Key o = find(k.signal); if (o == null) all.add(k); else all.set(all.indexOf(o), k); }
    String save() { StringBuilder b = new StringBuilder(); for (Key k : all) b.append(k.signal).append('\t').append(k.act).append('\t').append(k.up ? 1 : 0).append('\t').append(k.label.replaceAll("\\s+", " ")).append('\n'); return b.toString(); }
    static Keys load(String s) {
        Keys r = new Keys(); for (String[] p : Model.me.keys()) r.put(new Key(p[0], p[1], p[2], !p[3].isEmpty()));
        for (String l : s.split("\n")) { String[] p = l.split("\t", 4); if (p.length != 4 || main(p[0])) continue; if (twin(p[0]) != null) p[0] = twin(p[0]); Key was = r.find(p[0]); boolean up = was != null ? was.up : p[2].equals("1"); r.put(new Key(p[0], p[3], Arrays.asList(ACTS).contains(p[1]) && (up || !p[1].equals("ptt")) ? p[1] : "none", up)); }
        return r;
    }

    /** Collects what one press sends, then picks the best signal: one with a release, and a broadcast over a key code. */
    static final class Learner {
        private final Map<String, boolean[]> seen = new LinkedHashMap<>(); private long first = -1, last;
        void add(String sig, boolean down, long t) {
            if (main(sig) || twin(sig) != null) return; boolean[] s = seen.get(sig); if (s == null) { if (!down) return; seen.put(sig, s = new boolean[1]); }
            if (!down) s[0] = true; if (first < 0) first = t; last = t;
        }
        boolean done(long t) { if (first < 0 || t - last < 600) return false; for (boolean[] s : seen.values()) if (s[0]) return true; return t - first > 3000; }
        /** Signal and whether it has a release, or null. */
        Key best() {
            Key r = null; int top = -1;
            for (Map.Entry<String, boolean[]> e : seen.entrySet()) { int v = (e.getValue()[0] ? 2 : 0) + (e.getKey().startsWith("b:") ? 1 : 0); if (v > top) { top = v; r = new Key(e.getKey(), "", "none", e.getValue()[0]); } }
            return r;
        }
        String text() { return seen.keySet().toString(); }
    }
}
