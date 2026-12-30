package org.s900.radio;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import android.util.JsonReader;
import android.util.JsonToken;

final class Repeater {
    String call, place, mode, src; int hz, tx, cc = -1; boolean dmr; double tone, lat, lon, km;
    String key() { return call + "|" + hz + "|" + dmr; }

    /** One RadioID row as id, callsign, first name, place. Null for the heading or a bad row. */
    static String[] person(String s) {
        String[] f = s.split(",", -1); if (f.length < 7 || f[0].isEmpty() || !Character.isDigit(f[0].charAt(0)) || f[1].isEmpty()) return null;
        for (int i = 0; i < f[0].length(); i++) if (!Character.isDigit(f[0].charAt(i))) return null;
        return new String[] { f[0], f[1].trim(), f[2].trim(), f[f.length - 1].trim() };
    }
    static double distance(double a, double b, double c, double d) {
        double p = Math.toRadians(c - a), q = Math.toRadians(d - b), h = Math.pow(Math.sin(p / 2), 2) + Math.cos(Math.toRadians(a)) * Math.cos(Math.toRadians(c)) * Math.pow(Math.sin(q / 2), 2);
        return 12742 * Math.asin(Math.min(1, Math.sqrt(h)));
    }
    /** Australian amateur DMR repeaters use colour code 1 on the VKDMR network, so an unlisted one there gets 1. */
    int colour() { return cc >= 0 ? cc : lat > -45 && lat < -10 && lon > 112 && lon < 155 ? 1 : -1; }
    Channel toChannel() {
        Channel c = new Channel(); c.zone = Db.REPEATERS; c.name = call + " " + place; c.hz = hz; c.tx = tx; c.dmr = dmr; c.wide = !dmr; c.tone = tone; if (colour() >= 0) c.cc = colour();
        c.note = dmr && colour() < 0 ? "Colour code not listed, using 1" : mode.equals("FM") || dmr ? "" : mode + " repeater"; return c;
    }

    private static final Pattern AT = Pattern.compile("[Rr]epeater at ([^.\\n]+)");
    private static String title(String s) {
        if (!s.equals(s.toUpperCase(Locale.US))) return s;
        StringBuilder b = new StringBuilder(); boolean up = true;
        for (char ch : s.toLowerCase(Locale.US).toCharArray()) { b.append(up ? Character.toUpperCase(ch) : ch); up = !Character.isLetter(ch); }
        return b.toString();
    }
    private static double number(String s) { try { return Double.parseDouble(s.trim()); } catch (RuntimeException e) { return 0; } }
    private static String str(JsonReader j) throws IOException {
        JsonToken t = j.peek();
        if (t == JsonToken.STRING || t == JsonToken.NUMBER) return j.nextString();
        j.skipValue(); return "";
    }

    /** hearham: FM, Fusion and DMR repeaters this module can hear. Its Australian rows come from the WIA, used by permission. */
    static void hearham(Reader in, Map<String, Repeater> out) throws IOException {
        JsonReader j = new JsonReader(in); j.beginArray();
        while (j.hasNext()) {
            Map<String, String> m = new HashMap<>(); j.beginObject(); while (j.hasNext()) { String k = j.nextName(); m.put(k, str(j)); } j.endObject();
            Repeater r = new Repeater(); r.hz = (int) number(get(m, "frequency")); long tx = r.hz + (long) number(get(m, "offset"));
            String mode = get(m, "mode").trim().toUpperCase(Locale.US), text = get(m, "description");
            r.dmr = mode.startsWith("DMR"); boolean fm = mode.contains("FM") || mode.startsWith("YSF");
            r.lat = number(get(m, "latitude")); r.lon = number(get(m, "longitude"));
            if (!Channel.inRange(r.hz) || !(r.dmr || fm) || get(m, "operational").equals("0") || r.lat == 0 && r.lon == 0 || text.contains("at portable")) continue;
            r.tx = Channel.inRange(tx) ? (int) tx : r.hz; r.call = get(m, "callsign").trim(); r.mode = r.dmr ? "DMR" : mode.startsWith("YSF") ? "Fusion/FM" : "FM";
            Matcher at = AT.matcher(text); r.place = title(at.find() ? at.group(1).trim() : get(m, "city").replaceAll(",? *(NSW|VIC|Vic|QLD|Qld|SA|WA|TAS|Tas|ACT|NT)? *Australia$", "").trim());
            r.tone = r.dmr ? 0 : number(get(m, "encode")); if (Channel.toneIndex(r.tone) < 0) r.tone = 0;
            Matcher cc = Pattern.compile("CC *(\\d+)").matcher(get(m, "encode")); if (r.dmr && cc.find()) { int v = Integer.parseInt(cc.group(1)); if (v < 16) r.cc = v; }
            r.src = get(m, "group").equals("WIA") ? "WIA via hearham" : "hearham";
            Repeater old = out.get(r.key()); if (old == null || old.tone == 0 && r.tone > 0) out.put(r.key(), r);
        }
        j.endArray();
    }
    /** BrandMeister: supplies colour codes, and DMR repeaters that hearham lacks. */
    static void brandmeister(Reader in, Map<String, Repeater> out) throws IOException {
        JsonReader j = new JsonReader(in); j.beginArray();
        while (j.hasNext()) {
            Map<String, String> m = new HashMap<>(); j.beginObject(); while (j.hasNext()) { String k = j.nextName(); m.put(k, str(j)); } j.endObject();
            Repeater r = new Repeater(); r.hz = (int) Math.round(number(get(m, "tx")) * 1e6); r.tx = (int) Math.round(number(get(m, "rx")) * 1e6);
            r.lat = number(get(m, "lat")); r.lon = number(get(m, "lng")); r.dmr = true; r.mode = "DMR"; r.call = get(m, "callsign").trim(); r.place = get(m, "city").trim(); r.src = "BrandMeister";
            int cc = (int) number(get(m, "colorcode")); if (cc >= 0 && cc < 16) r.cc = cc;
            if (!Channel.inRange(r.hz) || r.tx == r.hz || r.call.isEmpty()) continue;
            Repeater old = out.get(r.key()); if (old != null) old.cc = r.cc; else if (r.lat != 0 || r.lon != 0) out.put(r.key(), r);
        }
        j.endArray();
    }
    private static String get(Map<String, String> m, String k) { String s = m.get(k); return s == null ? "" : s; }
}
