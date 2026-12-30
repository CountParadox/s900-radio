package org.s900.radio;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import java.util.*;

final class Db extends SQLiteOpenHelper {
    static final String CB = "UHF CB", MINE = "My channels", REPEATERS = "Repeaters", FAV = "Favourites";
    private static Db one;
    static synchronized Db get(Context c) { if (one == null) one = new Db(c.getApplicationContext()); return one; }
    private Db(Context c) { super(c, "radio.db", null, 5); }

    @Override public void onCreate(SQLiteDatabase d) {
        d.execSQL("create table channel(id integer primary key, zone text, name text, note text, hz int, tx int, dmr int, wide int, tone real, tonerx int, cc int, slot int, tg int, fav int, skip int)");
        d.execSQL("create table repeater(k text primary key, name text, place text, mode text, hz int, tx int, dmr int, tone real, cc int, lat real, lon real, src text)");
        d.execSQL("create table if not exists ids(id integer primary key, call text, name text, place text)");
        d.execSQL("create table if not exists tgs(id integer primary key)");
        for (int n = 1; n <= 80; n++) d.insert("channel", null, values(Channel.cb(n)));
        Channel a = new Channel(); a.name = "Direct FM"; a.hz = a.tx = 439000000; d.insert("channel", null, values(a));
        Channel b = new Channel(); b.name = "Direct DMR"; b.hz = b.tx = 439000000; b.dmr = true; b.wide = false; b.tg = 99; d.insert("channel", null, values(b)); calling(d);
    }
    private static void calling(SQLiteDatabase d) { Channel c = new Channel(); c.name = "DMR calling"; c.note = "Simplex"; c.hz = c.tx = 439200000; c.dmr = true; c.wide = false; c.slot = 0; c.tg = 99; d.insert("channel", null, values(c)); }
    @Override public void onUpgrade(SQLiteDatabase d, int a, int b) {
        d.execSQL("create table if not exists ids(id integer primary key, call text, name text, place text)");
        d.execSQL("create table if not exists tgs(id integer primary key)");
        if (a < 2) { d.execSQL("update channel set tg=0, note='' where dmr=1 and tg=9 and (zone='Repeaters' or name='Direct DMR')"); calling(d); }
        if (a < 3) d.execSQL("update channel set tg=1 where dmr=1 and tg=0 and name='Direct DMR'");
        if (a < 5) { d.execSQL("update channel set tg=1101, slot=0 where dmr=1 and tg=1 and name='Direct DMR'"); d.execSQL("insert or ignore into tgs values(1101)"); }
    }

    private static ContentValues values(Channel c) {
        ContentValues v = new ContentValues();
        v.put("zone", c.zone); v.put("name", c.name); v.put("note", c.note); v.put("hz", c.hz); v.put("tx", c.tx); v.put("dmr", c.dmr ? 1 : 0); v.put("wide", c.wide ? 1 : 0);
        v.put("tone", c.tone); v.put("tonerx", c.toneRx ? 1 : 0); v.put("cc", c.cc); v.put("slot", c.slot); v.put("tg", c.tg); v.put("fav", c.fav ? 1 : 0); v.put("skip", c.skip ? 1 : 0);
        return v;
    }
    void save(Channel c) { if (c.id == 0) c.id = getWritableDatabase().insert("channel", null, values(c)); else getWritableDatabase().update("channel", values(c), "id=" + c.id, null); }
    void delete(Channel c) { getWritableDatabase().delete("channel", "id=" + c.id, null); }

    List<Channel> channels(String zone) {
        List<Channel> l = new ArrayList<>();
        boolean f = FAV.equals(zone);
        try (Cursor q = getReadableDatabase().rawQuery("select id,zone,name,note,hz,tx,dmr,wide,tone,tonerx,cc,slot,tg,fav,skip from channel where " + (f ? "fav=1" : "zone=?") + " order by " + (CB.equals(zone) ? "id" : "name collate nocase"), f ? null : new String[] { zone })) {
            while (q.moveToNext()) {
                Channel c = new Channel(); c.id = q.getLong(0); c.zone = q.getString(1); c.name = q.getString(2); c.note = q.getString(3); c.hz = q.getInt(4); c.tx = q.getInt(5); c.dmr = q.getInt(6) == 1; c.wide = q.getInt(7) == 1;
                c.tone = q.getDouble(8); c.toneRx = q.getInt(9) == 1; c.cc = q.getInt(10); c.slot = q.getInt(11); c.tg = q.getLong(12); c.fav = q.getInt(13) == 1; c.skip = q.getInt(14) == 1; l.add(c);
            }
        }
        return l;
    }
    List<String> zones() {
        LinkedHashSet<String> z = new LinkedHashSet<>(Arrays.asList(FAV, REPEATERS, MINE));
        try (Cursor q = getReadableDatabase().rawQuery("select distinct zone from channel order by zone collate nocase", null)) { while (q.moveToNext()) if (!q.getString(0).equals(CB)) z.add(q.getString(0)); }
        z.add(CB);
        return new ArrayList<>(z);
    }
    boolean hasChannel(int hz, boolean dmr, String name) {
        try (Cursor q = getReadableDatabase().rawQuery("select 1 from channel where hz=? and dmr=? and name=? limit 1", new String[] { "" + hz, dmr ? "1" : "0", name })) { return q.moveToFirst(); }
    }

    void replaceRepeaters(Collection<Repeater> l) {
        SQLiteDatabase d = getWritableDatabase(); d.beginTransaction();
        try {
            d.delete("repeater", null, null);
            for (Repeater r : l) {
                ContentValues v = new ContentValues(); v.put("k", r.key()); v.put("name", r.call); v.put("place", r.place); v.put("mode", r.mode); v.put("hz", r.hz); v.put("tx", r.tx); v.put("dmr", r.dmr ? 1 : 0); v.put("tone", r.tone); v.put("cc", r.cc); v.put("lat", r.lat); v.put("lon", r.lon); v.put("src", r.src);
                d.insertWithOnConflict("repeater", null, v, SQLiteDatabase.CONFLICT_REPLACE);
            }
            d.setTransactionSuccessful();
        } finally { d.endTransaction(); }
    }
    /** Replaces the callsign list from RadioID's CSV. Rolls back if the download is cut short. */
    int loadIds(java.io.BufferedReader r, boolean world) throws java.io.IOException {
        SQLiteDatabase d = getWritableDatabase(); d.beginTransactionNonExclusive(); int n = 0, all = 0;
        try {
            d.delete("ids", null, null); SQLiteStatement q = d.compileStatement("insert or replace into ids values(?,?,?,?)");
            for (String s; (s = r.readLine()) != null; ) {
                String[] f = Repeater.person(s); if (f == null) continue; all++;
                if (!world && !s.startsWith("505") && !s.startsWith("530")) continue;
                q.bindLong(1, Long.parseLong(f[0])); q.bindString(2, f[1]); q.bindString(3, f[2]); q.bindString(4, f[3]); q.executeInsert(); n++;
            }
            if (all < 100000) throw new java.io.IOException("the list was incomplete");
            d.setTransactionSuccessful(); return n;
        } finally { d.endTransaction(); }
    }
    /** Talkgroups the user has typed in, offered in the selector from then on. */
    List<Long> groups() { List<Long> l = new ArrayList<>(); try (Cursor q = getReadableDatabase().rawQuery("select id from tgs order by id", null)) { while (q.moveToNext()) l.add(q.getLong(0)); } return l; }
    void addGroup(long g) { getWritableDatabase().execSQL("insert or ignore into tgs values(" + g + ")"); }
    int idCount() { try (Cursor q = getReadableDatabase().rawQuery("select count(*) from ids", null)) { q.moveToFirst(); return q.getInt(0); } }
    /** "VK2ABC Sam", or null if the ID is not in the list. */
    String person(String id) { try (Cursor q = getReadableDatabase().rawQuery("select call,name from ids where id=?", new String[] { id })) { return q.moveToFirst() ? (q.getString(0) + " " + q.getString(1)).trim() : null; } }
    int repeaterCount() { try (Cursor q = getReadableDatabase().rawQuery("select count(*) from repeater", null)) { q.moveToFirst(); return q.getInt(0); } }
    List<Repeater> near(double lat, double lon, int km) {
        List<Repeater> l = new ArrayList<>(); double dy = km / 110.0, dx = dy / Math.max(.1, Math.cos(Math.toRadians(lat)));
        try (Cursor q = getReadableDatabase().rawQuery("select name,place,mode,hz,tx,dmr,tone,cc,lat,lon,src from repeater where lat between ? and ? and lon between ? and ?", new String[] { "" + (lat - dy), "" + (lat + dy), "" + (lon - dx), "" + (lon + dx) })) {
            while (q.moveToNext()) {
                Repeater r = new Repeater(); r.call = q.getString(0); r.place = q.getString(1); r.mode = q.getString(2); r.hz = q.getInt(3); r.tx = q.getInt(4); r.dmr = q.getInt(5) == 1; r.tone = q.getDouble(6); r.cc = q.getInt(7); r.lat = q.getDouble(8); r.lon = q.getDouble(9); r.src = q.getString(10);
                r.km = Repeater.distance(lat, lon, r.lat, r.lon); if (r.km <= km) l.add(r);
            }
        }
        Collections.sort(l, (a, b) -> Double.compare(a.km, b.km));
        return l;
    }
}
