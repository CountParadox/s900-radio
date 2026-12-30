package org.s900.radio;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.location.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class MainActivity extends Activity {
    static final int BG = 0xFF101413, PANEL = 0xFF1B2220, LINE = 0xFF2E3835, TXT = 0xFFEFF3EE, DIM = 0xFF9FABA6, AMBER = 0xFFFFB547, GREEN = 0xFF56D987, RED = 0xFFFF7A6B;
    private static final String[] TABS = { "Radio", "Channels", "Nearby", "More" };
    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout page; private final TextView[] tab = new TextView[4]; private int at; private Db db; private SharedPreferences prefs;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b); db = Db.get(this); prefs = getSharedPreferences("s", 0);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(PANEL);
        LinearLayout root = col(); root.setBackgroundColor(BG); page = new FrameLayout(this); root.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bar = row(); bar.setBackgroundColor(PANEL);
        for (int i = 0; i < 4; i++) { int k = i; tab[i] = text(TABS[i], 14, DIM); tab[i].setGravity(Gravity.CENTER); press(tab[i], () -> show(k)); bar.addView(tab[i], new LinearLayout.LayoutParams(0, dp(48), 1)); }
        root.addView(bar); setContentView(root); show(Math.max(0, Math.min(3, getIntent().getIntExtra("tab", 0))));
    }
    @Override protected void onNewIntent(Intent i) { if (i.getBooleanExtra("soundcheck", false) && s() != null) s().soundCheck(); if (i.hasExtra("tab")) show(Math.max(0, Math.min(3, i.getIntExtra("tab", 0)))); }
    @Override protected void onStart() { super.onStart(); RadioService.view = this::refresh; if (RadioService.me == null) power(true); if (!prefs.getString("call", "").isEmpty()) askMic(); refresh(); }
    private boolean asked;
    private void askMic() { if (!asked && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) { asked = true; requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO }, 2); } }
    @Override protected void onStop() { super.onStop(); if (s() != null) s().screenGone(); RadioService.view = null; }
    private void power(boolean on) { Intent i = new Intent(this, RadioService.class); if (!on) stopService(i); else if (Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i); }
    private RadioService s() { return RadioService.me; }

    private void show(int t) {
        at = t; for (int i = 0; i < 4; i++) { tab[i].setTextColor(i == t ? AMBER : DIM); tab[i].setTypeface(null, i == t ? Typeface.BOLD : Typeface.NORMAL); }
        if (s() != null) s().screenGone(); page.removeAllViews(); name = null; sstvText = null; findView = null; statusView = null; sq = null;
        page.addView(t == 4 ? sstv() : t == 0 ? radio() : t == 1 ? channels() : t == 2 ? nearby() : more()); refresh();
    }
    @Override public void onBackPressed() { if (at == 4) show(3); else if (at != 0) show(0); else moveTaskToBack(true); }
    @Override public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (!f && s() != null) s().screenGone(); }
    /** The knob sets the radio's volume, taught keys do their job, and everything else is left to Android. */
    private boolean key(KeyEvent e) {
        int k = e.getKeyCode(); RadioService r = s(); if (r == null) return false; boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (Keys.twin(Keys.key(k, e.getScanCode())) != null) return true;
        if (r.keyCode(e)) return true;
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN) { if (down) r.level(Radio.VOLUME, k == KeyEvent.KEYCODE_VOLUME_UP ? 1 : -1); return true; }
        if (down && e.getRepeatCount() == 0 && k != KeyEvent.KEYCODE_BACK && getCurrentFocus() == null) r.log("Key " + k + " scan " + e.getScanCode() + " is not taught");
        return false;
    }
    @Override public boolean onKeyUp(int k, KeyEvent e) { return key(e) || super.onKeyUp(k, e); }
    @Override public boolean onKeyDown(int k, KeyEvent e) { return key(e) || super.onKeyDown(k, e); }

    // Teaching: listen for one press, then ask what it should do
    private void teach() {
        RadioService r = s(); if (r == null) { toast("Turn the radio on first"); return; }
        Keys.Learner l = new Keys.Learner();
        AlertDialog d = dialog().setTitle("Press a key").setMessage("Press the key once and let go. Nothing will transmit.\n\nThe big side key is already in the list, so it is ignored here.").setNegativeButton("Cancel", null).create();
        d.setOnKeyListener((x, k, e) -> { if (k == KeyEvent.KEYCODE_BACK) return false;
            if (e.getRepeatCount() == 0) l.add(Keys.key(k, e.getScanCode()), e.getAction() == KeyEvent.ACTION_DOWN, SystemClock.uptimeMillis()); return true; });
        r.ptt(false); r.learner = l; r.teaching = true;
        long t0 = SystemClock.uptimeMillis();
        Runnable[] poll = new Runnable[1]; poll[0] = () -> { if (!d.isShowing()) return; long t = SystemClock.uptimeMillis();
            if (l.done(t)) { Keys.Key k = l.best(); r.log("Taught " + k.signal + " from " + l.text() + (k.up ? "" : ", no release")); d.dismiss(); Keys.Key old = r.keys.find(k.signal); if (old != null) { toast("You already have that key"); pick(old); } else { k.label = "Key " + (r.keys.all.size() + 1); nameKey(k); } }
            else { if (t - t0 > 15000) d.setMessage("Nothing yet. If you did press a key, Android is not passing it to apps, so it cannot be used from here."); ui.postDelayed(poll[0], 200); } };
        d.setOnDismissListener(x -> { r.learner = null; r.teaching = false; r.changed(); }); d.show(); ui.postDelayed(poll[0], 200);
    }
    private void nameKey(Keys.Key k) {
        LinearLayout l = col(); l.setPadding(dp(20), dp(8), dp(20), 0); EditText e = field(l, "Name, such as Top side key", k.label, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); e.setSelectAllOnFocus(true);
        dialog().setTitle("Got it").setView(l).setPositiveButton("Next", (d, w) -> { String n = e.getText().toString().trim(); if (!n.isEmpty()) k.label = n; pick(k); }).setNegativeButton("Cancel", null).show();
    }
    private void pickMain() {
        dialog().setTitle("Big side key").setSingleChoiceItems(Keys.NAMES, Arrays.asList(Keys.ACTS).indexOf(prefs.getString("mainact", "ptt")), (d, i) -> { d.dismiss(); if (s() != null) s().setMain(Keys.ACTS[i]); else prefs.edit().putString("mainact", Keys.ACTS[i]).apply(); if (at == 3) show(3); }).setNegativeButton("Cancel", null).show();
    }
    private void pick(Keys.Key k) {
        List<String> a = Keys.acts(); if (!k.up) a.remove("ptt"); String[] n = new String[a.size()]; for (int i = 0; i < n.length; i++) n[i] = Keys.name(a.get(i));
        dialog().setTitle(k.label + (k.up ? "" : " (cannot be PTT: it sends no release)")).setSingleChoiceItems(n, a.indexOf(k.act), (d, i) -> { d.dismiss(); k.act = a.get(i); if (s() == null) return; s().keys.put(k); s().saveKeys(); if (at == 3) show(3); })
            .setNeutralButton(Keys.preset(k.signal) ? null : "Forget key", (d, w) -> { if (s() == null) return; s().keys.all.remove(k); s().saveKeys(); if (at == 3) show(3); }).setNegativeButton("Cancel", null).show();
    }

    // ---- Radio
    private TextView zone, count, name, freq, detail, state, who, sq, vol, scan, heard, group, talk; private MeterView meter; private Button off;
    private View radio() {
        LinearLayout l = col(); l.setPadding(dp(16), dp(10), dp(16), dp(12));
        LinearLayout z = row(); zone = text("", 15, AMBER); zone.setPadding(0, dp(8), dp(12), dp(8)); press(zone, this::pickZone); z.addView(zone, new LinearLayout.LayoutParams(0, -2, 1)); count = text("", 14, DIM); z.addView(count); l.addView(z);
        name = text("", 24, TXT); name.setTypeface(null, Typeface.BOLD); name.setMaxLines(2); name.setEllipsize(TextUtils.TruncateAt.END); l.addView(name);
        freq = text("", 46, AMBER); freq.setTypeface(Typeface.create("sans-serif-condensed", Typeface.NORMAL)); freq.setFontFeatureSettings("tnum"); freq.setIncludeFontPadding(false); freq.setPadding(0, dp(4), 0, dp(2)); l.addView(freq);
        detail = text("", 14, DIM); l.addView(detail);
        group = button("", this::pickGroup); group.setGravity(Gravity.CENTER_VERTICAL | Gravity.LEFT); LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(-1, dp(50)); gp.topMargin = dp(10); l.addView(group, gp);
        meter = new MeterView(this); LinearLayout.LayoutParams m = new LinearLayout.LayoutParams(-1, dp(16)); m.topMargin = dp(12); l.addView(meter, m);
        state = text("", 18, TXT); state.setPadding(0, dp(8), 0, 0); l.addView(state); who = text("", 14, DIM); l.addView(who);
        off = button("Try again", () -> { if (s() == null) power(true); else s().start(); }); l.addView(off, new LinearLayout.LayoutParams(-1, dp(48)));
        talk = button("Hold to talk", null); talk.setTextSize(18); LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(68)); tp.topMargin = dp(10); l.addView(talk, tp);
        talk.setOnTouchListener((v, e) -> { int a = e.getActionMasked(); if (s() == null) return true;
            if (a == MotionEvent.ACTION_DOWN) { v.getParent().requestDisallowInterceptTouchEvent(true); s().ptt(true); } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) s().ptt(false); return true; });
        LinearLayout n = row(); n.setPadding(0, dp(10), 0, 0);
        n.addView(button("Previous", () -> { if (s() != null) s().move(-1); }), new LinearLayout.LayoutParams(0, dp(58), 1));
        scan = button("Scan", () -> { if (s() != null) s().toggleScan(); }); if (Model.me.scan) n.addView(scan, gap(new LinearLayout.LayoutParams(0, dp(58), 1)));
        n.addView(button("Next", () -> { if (s() != null) s().move(1); }), gap(new LinearLayout.LayoutParams(0, dp(58), 1))); l.addView(n);
        TextView h = text("Last heard", 14, DIM); h.setPadding(0, dp(14), 0, dp(2)); l.addView(h); heard = text("", 14, TXT); heard.setLineSpacing(dp(4), 1); l.addView(heard);
        return scroll(l);
    }
    private TextView stepper(LinearLayout to, int op) {
        LinearLayout r = row(); r.setPadding(0, dp(8), 0, 0); TextView t = text("", 16, TXT); r.addView(t, new LinearLayout.LayoutParams(0, -2, 1)); String w = op == Radio.SQUELCH ? "Squelch" : "Volume";
        Button a = button("−", () -> { if (s() != null) s().level(op, -1); }), b = button("+", () -> { if (s() != null) s().level(op, 1); }); a.setContentDescription(w + " down"); b.setContentDescription(w + " up"); a.setTextSize(22); b.setTextSize(22);
        r.addView(a, new LinearLayout.LayoutParams(dp(68), dp(46))); r.addView(b, gap(new LinearLayout.LayoutParams(dp(68), dp(46)))); to.addView(r); return t;
    }
    private void refresh() {
        RadioService r = s();
        if (r != null && r.askCb) { r.askCb = false; dialog().setTitle("CB transmit: last resort only").setMessage("This radio is not type approved for UHF CB. Transmitting on CB with it breaks the class licence rules, and must only be done as a last resort, such as an emergency when nothing else works.\n\nCall 000 first if you can. Channels 5 and 35 are for emergencies, but emergency services do not monitor them.\n\nThis notice is shown once. CB always uses low power.").setPositiveButton("I understand", (d, w) -> { if (s() != null) s().cbAccepted(); }).setNegativeButton("Cancel", null).show(); }
        if (at == 3) { if (sq != null) { sq.setText("Squelch  " + (r == null ? "" : r.squelch == 0 ? "open" : "" + r.squelch)); vol.setText("Volume  " + (r == null ? "" : "" + r.volume)); } if (statusView != null) statusView.setText(r == null ? "Radio off" : r.error != null ? r.error : r.info.isEmpty() ? "Starting" : r.info); if (findView != null && r != null) { findView.setText(r.findText); findButton.setText(r.finding ? "Stop search" : "Start search"); saveFound.setVisibility(r.foundCc >= 0 && !r.finding ? View.VISIBLE : View.GONE); } return; }
        if (at == 4) { showSstv(r); return; }
        if (at != 0 || name == null) return;
        Channel c = r == null ? null : r.now; boolean empty = r != null && r.list.isEmpty();
        zone.setText((r == null ? "Radio off" : r.zone) + "  ▾"); count.setText(r == null || empty ? "" : (r.index + 1) + " of " + r.list.size());
        name.setText(r == null ? "The radio is off" : empty ? "No channels here yet" : c == null ? "Starting" : c.name); freq.setText(c == null || empty ? "" : Channel.mhz(c.hz)); detail.setText(c == null || empty ? "" : c.detail() + (c.note.isEmpty() ? "" : "\n" + c.note));
        boolean bad = r == null || r.error != null; off.setVisibility(bad ? View.VISIBLE : View.GONE); off.setText(r == null ? "Turn radio on" : "Try again");
        state.setText(r == null ? "" : r.error != null ? r.error : !r.ready ? "Starting the radio" : r.finding ? "DMR finder running" : r.receiving ? "Receiving" : r.scanning ? "Scanning" : r.monitor ? "Squelch open" : r.confirmed ? "Listening" : "Tuning");
        state.setTextColor(bad ? RED : r.receiving ? GREEN : TXT); who.setText(r != null && r.error != null ? "If BiMR is open, force stop it in More, then try again." : r == null ? "" : r.who);
        meter.set(r == null || !r.ready ? -1 : r.rssi, r != null && r.receiving); scan.setText(r != null && r.scanning ? "Stop scan" : "Scan"); scan.setTextColor(r != null && r.scanning ? AMBER : TXT);
        talk.setVisibility(r != null && c != null && !empty ? View.VISIBLE : View.GONE);
        if (r != null) { String b = r.sending ? null : r.blocked(); if (b == RadioService.TUNING && System.currentTimeMillis() - r.tunedAt < 1500) b = null; talk.setText(r.sending ? "Release to stop" : b == null ? "Hold to talk" : b); talk.setTextColor(r.sending ? BG : b == null ? RED : DIM); ((GradientDrawable) ((RippleDrawable) talk.getBackground()).getDrawable(0)).setColor(r.sending ? RED : PANEL); }
        if (r != null && r.sending) { state.setText(r.picture != null ? r.picture.text() : r.onAir ? "Transmitting  " + (System.currentTimeMillis() - r.sendStart) / 1000 + " s" : "Keying"); state.setTextColor(RED); who.setText(Channel.mhz(c.tx) + (r.high() && !c.zone.equals(Db.CB) ? "  high power" : "  low power") + (c.dmr ? "  TG " + c.tg : c.tone > 0 ? "  " + Channel.toneText(c.tone) : "")); }
        else if (r != null && !r.txText.isEmpty() && !r.receiving) who.setText(r.txText);
        if (r != null && !r.sending && !r.flash.isEmpty()) { state.setText(r.flash); state.setTextColor(AMBER); }
        group.setVisibility(c != null && !empty && c.dmr ? View.VISIBLE : View.GONE); if (c != null) group.setText("TG  " + Channel.groupName(c.tg) + "  ▾");
        StringBuilder h = new StringBuilder(); int n = 0; SimpleDateFormat f = new SimpleDateFormat("HH:mm:ss", Locale.US);
        if (r != null) for (RadioService.Heard x : r.heard) { if (n++ == 8) break; h.append(f.format(new Date(x.last))).append("  ").append(x.channel).append(x.who.isEmpty() ? "" : "  " + x.who).append(x.count > 1 ? "  ×" + x.count : "").append('\n'); }
        heard.setText(h.length() == 0 ? "Nothing yet" : h.toString().trim());
    }
    private void pickGroup() {
        RadioService r = s(); if (r == null || r.now == null || !r.now.dmr) return; List<Long> g = new ArrayList<>(); g.add(0L); for (long x : db.groups()) g.add(x); for (long x : Channel.VK) if (!g.contains(x)) g.add(x); if (!g.contains(r.now.tg)) g.add(1, r.now.tg);
        String[] n = new String[g.size() + 1]; for (int i = 0; i < g.size(); i++) n[i] = Channel.groupName(g.get(i)); n[g.size()] = "Another number";
        dialog().setTitle("Talkgroup").setSingleChoiceItems(n, g.indexOf(r.now.tg), (d, i) -> { d.dismiss(); if (i < g.size()) { if (s() != null) s().group(g.get(i)); } else otherGroup(); }).show();
    }
    private void otherGroup() {
        LinearLayout l = col(); l.setPadding(dp(20), dp(8), dp(20), 0); EditText e = field(l, "Talkgroup number", "", InputType.TYPE_CLASS_NUMBER);
        AlertDialog d = dialog().setTitle("Talkgroup").setView(l).setPositiveButton("Listen", null).setNegativeButton("Cancel", null).show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> { double g = num(e); if (!(g >= 1 && g <= 16777215)) { e.setError("1 to 16777215"); return; } d.dismiss(); db.addGroup((long) g); if (s() != null) s().group((long) g); });
    }
    private void pickZone() {
        if (s() == null) return; List<String> z = db.zones(); int k = z.indexOf(s().zone);
        dialog().setTitle("Zone").setSingleChoiceItems(z.toArray(new String[0]), k, (d, i) -> { d.dismiss(); s().setZone(z.get(i)); if (at == 1) show(1); }).show();
    }

    // ---- Channels
    private View channels() {
        LinearLayout l = col(); l.setPadding(dp(16), dp(8), dp(16), 0); String z = s() == null ? prefs.getString("zone", Db.MINE) : s().zone; List<Channel> cs = db.channels(z);
        LinearLayout t = row(); TextView zn = text(z + "  ▾", 18, AMBER); zn.setPadding(0, dp(10), 0, dp(10)); press(zn, this::pickZone); t.addView(zn, new LinearLayout.LayoutParams(0, -2, 1)); t.addView(button("Add", () -> edit(blank(z))), new LinearLayout.LayoutParams(-2, dp(44))); l.addView(t);
        if (cs.isEmpty()) { TextView e = text(Db.FAV.equals(z) ? "Tap the star on a channel to keep it here." : Db.REPEATERS.equals(z) ? "Pick some in Nearby and they will be saved here." : "Tap Add to make a channel.", 15, DIM); e.setPadding(0, dp(24), 0, 0); l.addView(e); return l; }
        ListView v = new ListView(this); v.setDivider(new ColorDrawable(LINE)); v.setDividerHeight(1); v.setVerticalScrollBarEnabled(false);
        v.setAdapter(new Rows<Channel>(cs) { View row(Channel c) {
            LinearLayout r = row0(); LinearLayout x = col(); TextView n = text(c.name, 16, c.skip ? DIM : TXT); n.setSingleLine(); n.setEllipsize(TextUtils.TruncateAt.END); x.addView(n);
            x.addView(text(Channel.mhz(c.hz) + "   " + c.detail() + (c.note.isEmpty() ? "" : "\n" + c.note) + (c.skip && Model.me.scan ? "\nSkipped when scanning" : "") + (Model.me.badge(c).isEmpty() ? "" : "\n" + Model.me.badge(c)), 13, DIM)); r.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
            TextView star = text(c.fav ? "★" : "☆", 24, c.fav ? AMBER : DIM); star.setGravity(Gravity.CENTER); star.setContentDescription(c.fav ? "Remove from favourites" : "Add to favourites"); press(star, () -> { c.fav = !c.fav; db.save(c); if (s() != null) s().reload(); show(1); }); r.addView(star, new LinearLayout.LayoutParams(dp(48), dp(48))); return r; } });
        v.setOnItemClickListener((p, w, i, id) -> { if (s() != null) { s().reload(); s().select(i); show(0); } });
        v.setOnItemLongClickListener((p, w, i, id) -> { edit(cs.get(i)); return true; });
        l.addView(text("Tap to listen. Hold to edit.", 13, DIM)); l.addView(v, new LinearLayout.LayoutParams(-1, 0, 1)); return l;
    }
    private Channel blank(String z) { Channel c = new Channel(); c.zone = z.equals(Db.FAV) || z.equals(Db.CB) ? Db.MINE : z; return c; }
    private void edit(Channel c) {
        boolean cb = c.zone.equals(Db.CB); LinearLayout l = col(); l.setPadding(dp(20), dp(8), dp(20), 0);
        EditText nm = field(l, "Name", c.name, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS), zn = field(l, "Zone", c.zone, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS), fr = field(l, "Receive frequency, MHz", c.hz == 0 ? "" : Channel.mhz(c.hz), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        CheckBox dm = check(l, "DMR", c.dmr), wd = check(l, "Wide FM, 25 kHz", c.wide), tr = check(l, "Only open for the tone", c.toneRx);
        String[] tn = new String[Channel.TONES.length + 1]; tn[0] = "No tone"; for (int i = 1; i < tn.length; i++) tn[i] = Channel.toneText(Channel.TONES[i - 1]);
        Spinner ts = spin(l, tn, Channel.toneIndex(c.tone) + 1); LinearLayout dl = col(); l.addView(dl);
        EditText cc = field(dl, Model.me.slots ? "Colour code, 0 to 15" : "Colour code, always 1 on this radio", "" + c.cc, InputType.TYPE_CLASS_NUMBER), tg = field(dl, Model.me.groupList ? "Talkgroup, or 0 for all VKDMR groups" : "Talkgroup to call, or 0 to only listen", "" + c.tg, InputType.TYPE_CLASS_NUMBER); Spinner sl = spin(dl, new String[] { "Slot 1", "Slot 2", "Either slot" }, c.slot); CheckBox sk = check(l, "Skip when scanning", c.skip);
        Runnable vis = () -> { boolean d = dm.isChecked(); dl.setVisibility(d ? View.VISIBLE : View.GONE); for (View v : new View[] { wd, tr, ts }) v.setVisibility(d || v == wd && !Model.me.width ? View.GONE : View.VISIBLE); }; if (!Model.me.slots) sl.setVisibility(View.GONE); if (!Model.me.scan) sk.setVisibility(View.GONE); dm.setOnCheckedChangeListener((a, b) -> vis.run()); vis.run();
        if (cb) for (View v : new View[] { nm, zn, fr, dm, wd }) v.setEnabled(false);
        AlertDialog.Builder b = dialog().setTitle(c.id == 0 ? "New channel" : cb ? c.name : "Edit channel").setView(scroll(l)).setPositiveButton("Save", null).setNegativeButton("Cancel", null);
        if (c.id != 0 && !cb) b.setNeutralButton("Delete", (d, w) -> dialog().setMessage("Delete " + c.name + "?").setPositiveButton("Delete", (x, y) -> { db.delete(c); if (s() != null) s().reload(); show(1); }).setNegativeButton("Keep", null).show());
        AlertDialog d = b.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            double f = num(fr); int hz = (int) (Math.round(f * 1e6 / 1250) * 1250); double k = num(cc), g = num(tg);
            if (!Channel.inRange(hz)) { fr.setError("This radio covers 400 to 480 MHz"); return; }
            if (dm.isChecked() && !(k >= 0 && k <= 15)) { cc.setError("0 to 15"); return; } if (dm.isChecked() && !Model.me.slots && k != 1 && k != c.cc) { cc.setError(Model.COLOUR); return; } if (dm.isChecked() && !(g >= 0 && g <= 16777215)) { tg.setError("0 to 16777215"); return; }
            String z = zn.getText().toString().trim(); if (z.equals(Db.FAV) || z.equals(Db.CB) && !cb) { zn.setError("Pick another zone name"); return; }
            int shift = c.hz == 0 ? 0 : c.tx - c.hz; c.hz = hz; c.tx = hz + shift; c.name = nm.getText().toString().trim(); if (c.name.isEmpty()) c.name = Channel.mhz(hz); c.zone = z.isEmpty() ? Db.MINE : z; c.dmr = dm.isChecked(); c.wide = !c.dmr && wd.isChecked();
            c.tone = c.dmr || ts.getSelectedItemPosition() == 0 ? 0 : Channel.TONES[ts.getSelectedItemPosition() - 1]; c.toneRx = c.tone > 0 && tr.isChecked(); if (c.dmr) { c.cc = (int) k; c.tg = (long) g; c.slot = sl.getSelectedItemPosition(); } c.skip = sk.isChecked();
            if (c.note.startsWith("Colour code not listed")) c.note = "";
            db.save(c); d.dismiss(); if (s() != null) { boolean live = s().now != null && s().now.id == c.id; s().reload(); if (live && !s().scanning) s().tune(c); } show(1);
        });
    }

    // ---- Nearby
    private static final int[] KM = { 25, 50, 100, 250 }; private int mode; private final Set<String> ticked = new HashSet<>(); private boolean loading; private String loadText;
    private View nearby() {
        LinearLayout l = col(); l.setPadding(dp(16), dp(10), dp(16), 0); double lat = prefs.getFloat("lat", -33.8688f), lon = prefs.getFloat("lon", 151.2093f); boolean here = prefs.contains("lat"); int km = prefs.getInt("km", 50);
        LinearLayout t = row(); t.addView(text(here ? "From your location" : "From Sydney CBD", 15, TXT), new LinearLayout.LayoutParams(0, -2, 1)); t.addView(button(here ? "Update" : "Use my location", this::locate), new LinearLayout.LayoutParams(-2, dp(44))); l.addView(t);
        LinearLayout f = row(); f.setPadding(0, dp(6), 0, dp(6)); String[] m = { "All", "FM", "DMR" };
        for (int i = 0; i < 3; i++) { int k = i; Button b = button(m[i], () -> { mode = k; show(2); }); if (mode == i) b.setTextColor(AMBER); f.addView(b, i == 0 ? new LinearLayout.LayoutParams(0, dp(44), 1) : gap(new LinearLayout.LayoutParams(0, dp(44), 1))); }
        f.addView(button(km + " km", () -> { int i = 0; while (i < KM.length && KM[i] != km) i++; prefs.edit().putInt("km", KM[(i + 1) % KM.length]).apply(); show(2); }), gap(new LinearLayout.LayoutParams(0, dp(44), 1.3f))); l.addView(f);
        int total = db.repeaterCount();
        if (total == 0 || loading) {
            TextView e = text(loading ? "Downloading the repeater list. It is about 11 MB." : loadText != null ? loadText : "Download the repeater list once, then it works offline. It is about 11 MB.", 15, DIM); e.setPadding(0, dp(20), 0, dp(12)); l.addView(e);
            if (loading) l.addView(new ProgressBar(this)); else l.addView(button("Download repeaters", this::download), new LinearLayout.LayoutParams(-1, dp(52))); return l;
        }
        List<Repeater> rs = new ArrayList<>(); for (Repeater r : db.near(lat, lon, km)) if (mode == 0 || r.dmr == (mode == 2)) rs.add(r);
        Button save = button("", null); Runnable lab = () -> { int n = 0; for (Repeater r : rs) if (ticked.contains(r.key())) n++; save.setText(n == 0 ? "Tick repeaters to save" : "Save " + n + (n == 1 ? " repeater" : " repeaters")); save.setEnabled(n > 0); save.setTextColor(n > 0 ? AMBER : DIM); };
        ListView v = new ListView(this); v.setDivider(new ColorDrawable(LINE)); v.setDividerHeight(1); v.setVerticalScrollBarEnabled(false);
        v.setAdapter(new Rows<Repeater>(rs) { View row(Repeater r) {
            LinearLayout w = row0(); boolean have = db.hasChannel(r.hz, r.dmr, r.toChannel().name); CheckBox c = new CheckBox(MainActivity.this); c.setClickable(false); c.setFocusable(false); c.setChecked(have || ticked.contains(r.key())); c.setEnabled(!have); w.addView(c);
            LinearLayout x = col(); TextView n = text(r.call + "  " + r.place, 16, TXT); n.setSingleLine(); n.setEllipsize(TextUtils.TruncateAt.END); x.addView(n);
            x.addView(text(Channel.mhz(r.hz) + "   " + r.mode + (r.dmr ? r.colour() >= 0 ? "   CC " + r.colour() : "   CC not listed" : r.tone > 0 ? "   " + Channel.toneText(r.tone) : "") + (Model.me.badge(r.toChannel()).isEmpty() ? "" : "   " + Model.me.badge(r.toChannel())) + (have ? "   Saved" : ""), 13, DIM)); w.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
            w.addView(text(String.format(Locale.US, r.km < 10 ? "%.1f km" : "%.0f km", r.km), 14, DIM)); return w; } });
        v.setOnItemClickListener((p, w, i, id) -> { Repeater r = rs.get(i); if (db.hasChannel(r.hz, r.dmr, r.toChannel().name)) return; if (!ticked.remove(r.key())) ticked.add(r.key()); ((BaseAdapter) v.getAdapter()).notifyDataSetChanged(); lab.run(); });
        save.setOnClickListener(q -> { int n = 0; for (Repeater r : rs) if (ticked.remove(r.key())) { db.save(r.toChannel()); n++; } if (s() != null) s().reload(); toast(n + " saved to the Repeaters zone"); show(2); }); lab.run();
        if (rs.isEmpty()) { TextView e = text("No UHF repeaters in this range. Try a larger distance.", 15, DIM); e.setPadding(0, dp(20), 0, 0); l.addView(e, new LinearLayout.LayoutParams(-1, 0, 1)); } else l.addView(v, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, dp(52)); sp.topMargin = sp.bottomMargin = dp(6); l.addView(save, sp); return l;
    }
    private void locate() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) { requestPermissions(new String[] { Manifest.permission.ACCESS_FINE_LOCATION }, 1); return; }
        LocationManager m = (LocationManager) getSystemService(LOCATION_SERVICE); Location best = null; boolean any = false;
        for (String p : m.getProviders(true)) { Location q = m.getLastKnownLocation(p); if (q != null && (best == null || q.getTime() > best.getTime())) best = q; }
        LocationListener ls = new LocationListener() { public void onLocationChanged(Location q) { here(q); } public void onStatusChanged(String a, int b, Bundle c) { } public void onProviderEnabled(String a) { } public void onProviderDisabled(String a) { } };
        for (String p : new String[] { LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER }) if (m.getAllProviders().contains(p) && m.isProviderEnabled(p)) { any = true; m.requestSingleUpdate(p, ls, Looper.getMainLooper()); }
        if (best != null) here(best); toast(any ? "Getting your location" : "Turn on location in Android settings first");
    }
    private void here(Location q) { prefs.edit().putFloat("lat", (float) q.getLatitude()).putFloat("lon", (float) q.getLongitude()).apply(); if (at == 2 && !isFinishing()) show(2); }
    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) { if (c == 1 && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) locate(); if (c == 2 && (r.length == 0 || r[0] != PackageManager.PERMISSION_GRANTED)) toast("Without microphone access, others may not hear your voice"); }
    private void download() {
        if (loading) return; loading = true; loadText = null; if (at == 2) show(2);
        new Thread(() -> {
            String e = null; Map<String, Repeater> m = new HashMap<>(); boolean one = false;
            try { try (Reader r = open("https://hearham.com/api/repeaters/v1")) { Repeater.hearham(r, m); one = true; } } catch (Exception x) { e = "hearham: " + x.getMessage(); }
            try { try (Reader r = open("https://api.brandmeister.network/v2/device?repeater=true")) { Repeater.brandmeister(r, m); } } catch (Exception x) { e = (e == null ? "" : e + ". ") + "BrandMeister: " + x.getMessage(); }
            if (one && !m.isEmpty()) db.replaceRepeaters(m.values()); String err = e; boolean ok = one; int n = m.size();
            ui.post(() -> { loading = false; if (s() != null) s().log("Repeater download: " + n + (err == null ? "" : ", " + err)); if (ok) { prefs.edit().putLong("updated", System.currentTimeMillis()).apply(); toast(n + " UHF repeaters ready" + (err == null ? "" : ", without " + err)); } else loadText = "The download did not work. Check the connection and try again.\n" + err; if (at >= 2) show(at); });
        }).start();
    }
    private boolean loadingIds;
    private void ids(boolean world) {
        loadingIds = true; show(3);
        new Thread(() -> { String e = null; int n = 0; try (Reader r = open("https://radioid.net/static/user.csv")) { n = db.loadIds((BufferedReader) r, world); } catch (Exception x) { e = x.getMessage(); }
            String err = e; int c = n; ui.post(() -> { loadingIds = false; if (s() != null) s().log("Callsign list: " + c + (err == null ? "" : ", " + err)); if (err == null) { prefs.edit().putLong("idsat", System.currentTimeMillis()).apply(); toast(c + " callsigns saved"); } else toast("The callsign list did not download: " + err); if (at == 3) show(3); }); }).start();
    }
    private static Reader open(String u) throws IOException { HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection(); c.setConnectTimeout(20000); c.setReadTimeout(60000); c.setRequestProperty("User-Agent", "S900Radio/1.0 (Android; personal project)"); if (c.getResponseCode() != 200) throw new IOException("server answered " + c.getResponseCode()); return new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"), 65536); }

    // ---- More
    private TextView statusView, findView; private Button findButton, saveFound;
    private View more() {
        LinearLayout l = col(); l.setPadding(dp(16), dp(2), dp(16), dp(16));
        head(l, "Sound"); sq = stepper(l, Radio.SQUELCH); vol = stepper(l, Radio.VOLUME); TextView vk = text("The top knob sets this too.", 13, DIM); vk.setPadding(0, dp(6), 0, 0); l.addView(vk);
        head(l, "Your station"); EditText cs = field(l, "Callsign", prefs.getString("call", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS), di = field(l, "DMR ID, from radioid.net", prefs.getInt("dmrid", 0) == 0 ? "" : "" + prefs.getInt("dmrid", 0), InputType.TYPE_CLASS_NUMBER);
        l.addView(button("Save station", () -> { String c = cs.getText().toString().trim().toUpperCase(Locale.US); double id = di.getText().length() == 0 ? 0 : num(di);
            if (!c.matches("[A-Z0-9/]{3,10}") || !c.matches(".*[0-9].*")) { cs.setError("Enter your callsign"); return; } if (!(id == 0 || id >= 1000 && id <= 16776415)) { di.setError("Check the ID"); return; }
            prefs.edit().putString("call", c).putInt("dmrid", (int) id).apply(); if (s() != null) s().identity(c, (int) id); hideKeys(); askMic(); String p = id == 0 ? null : db.person("" + (int) id);
            toast(p != null && !p.startsWith(c) ? "Saved, but that ID is listed to " + p : "Station saved"); show(3); }), new LinearLayout.LayoutParams(-1, dp(48)));
        head(l, "Transmit"); CheckBox hp = check(l, "High power", prefs.getBoolean("high", false)); hp.setOnClickListener(v -> { if (s() != null) s().power(hp.isChecked()); else prefs.edit().putBoolean("high", hp.isChecked()).apply(); });
        l.addView(text("Transmits on 430 to 450 MHz, for up to 3 minutes at a time. " + (Model.me == Model.A3PRO ? "On this radio, DMR transmits on simplex with colour code 1 only, and UHF CB is receive-only." : "UHF CB transmit is a last resort: this radio is not type approved for it."), 13, DIM));
        head(l, "Keys"); if (Model.me.sideKey) { CheckBox sk = check(l, "Use the big side key", prefs.getBoolean("mainkey", false)); sk.setOnClickListener(v -> { if (s() != null) s().setSide(sk.isChecked()); else prefs.edit().putBoolean("mainkey", sk.isChecked()).apply(); show(3); });
        l.addView(text("If it sticks or chatters, leave it off. The on-screen button always works.", 13, DIM));
        TextView big = text("Big side key\n" + Keys.name(prefs.getString("mainact", "ptt")) + (prefs.getBoolean("mainkey", false) ? "" : ", switched off above"), 16, TXT); big.setPadding(0, dp(10), 0, dp(10)); press(big, this::pickMain); l.addView(big, new LinearLayout.LayoutParams(-1, -2)); }
        boolean local = false; for (Keys.Key k : s() == null ? Keys.load(prefs.getString("keys", "")).all : s().keys.all) { local |= !k.act.equals("none") && !k.everywhere(); TextView t = text(k.label + "\n" + Keys.name(k.act) + (k.act.equals("none") || k.everywhere() ? "" : KeyService.on ? ", while the screen is on" : ", only in this app"), 16, TXT); t.setPadding(0, dp(10), 0, dp(10)); press(t, () -> { if (s() == null) toast("Turn the radio on first"); else pick(k); }); l.addView(t, new LinearLayout.LayoutParams(-1, -2)); }
        l.addView(button("Add another key", this::teach), new LinearLayout.LayoutParams(-1, dp(48)));
        if (local && !KeyService.on) { LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(48)); p.topMargin = dp(8); l.addView(button("Use keys in other apps too", () -> dialog().setTitle("Accessibility permission").setMessage("Android only lets an accessibility service see keys while another app is open. On the next screen, turn on S900 Radio. It takes only the keys you taught it and does not read the screen.").setPositiveButton("Open settings", (d, w) -> { try { startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (ActivityNotFoundException x) { toast("Open Accessibility in Android settings"); } }).setNegativeButton("Cancel", null).show()), p); }
        head(l, "SSTV"); l.addView(text("Sends a picture as sound on an FM amateur channel. Pick the channel first.", 13, DIM)); l.addView(button("Send a picture", this::source), new LinearLayout.LayoutParams(-1, dp(48)));
        if (Model.me.finder) { head(l, "DMR finder"); l.addView(text("Hold PTT on the other radio while this tries each colour code and common talkgroups. It can take over a minute, so release and press again as needed.", 14, DIM));
        EditText fr = field(l, "Frequency, MHz", prefs.getString("find", "439.0000"), InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        findButton = button("Start search", () -> { RadioService r = s(); if (r == null || !r.ready) { toast("Turn the radio on first"); return; } if (r.finding) { r.stopFind("Search stopped"); return; } int hz = (int) Math.round(num(fr) * 1e6); if (!Channel.inRange(hz)) { fr.setError("400 to 480 MHz"); return; } prefs.edit().putString("find", fr.getText().toString()).apply(); hideKeys(); r.find(hz); }); l.addView(findButton, new LinearLayout.LayoutParams(-1, dp(52)));
        findView = text("", 15, TXT); findView.setPadding(0, dp(8), 0, 0); l.addView(findView);
        saveFound = button("Save as a channel", () -> { RadioService r = s(); if (r == null) return; Channel c = new Channel(); c.dmr = true; c.wide = false; c.hz = c.tx = (int) Math.round(num(fr) * 1e6); c.cc = r.foundCc; c.tg = r.foundTg; c.name = "DMR TG " + c.tg; db.save(c); r.foundCc = -1; r.setZone(Db.MINE); for (int i = 0; i < r.list.size(); i++) if (r.list.get(i).id == c.id) r.select(i); show(0); }); l.addView(saveFound, new LinearLayout.LayoutParams(-1, dp(52))); }
        head(l, "Repeater list"); long up = prefs.getLong("updated", 0); l.addView(text(db.repeaterCount() == 0 ? "Not downloaded yet" : db.repeaterCount() + " UHF repeaters worldwide, updated " + new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(up)), 14, DIM));
        l.addView(button(loading ? "Downloading" : "Update repeater list", this::download), new LinearLayout.LayoutParams(-1, dp(48)));
        head(l, "Callsign list"); int ids = db.idCount(); l.addView(text(ids == 0 ? "Download it once to show callsigns and names in place of DMR IDs, even offline. It is about 17 MB." : ids + " DMR IDs saved, updated " + new SimpleDateFormat("d MMM yyyy", Locale.US).format(new Date(prefs.getLong("idsat", 0))), 14, DIM));
        l.addView(button(loadingIds ? "Downloading" : ids == 0 ? "Download callsign list" : "Update callsign list", () -> { if (loadingIds) return; dialog().setTitle("Which callsigns?").setItems(new String[] { "Australia and New Zealand", "Worldwide" }, (d, i) -> ids(i == 1)).show(); }), new LinearLayout.LayoutParams(-1, dp(48)));
        head(l, "Radio"); l.addView(text(Model.me.name, 16, TXT)); statusView = text("", 14, DIM); statusView.setTextIsSelectable(true); l.addView(statusView);
        l.addView(button(s() == null ? "Turn radio on" : "Turn radio off", () -> { power(s() == null); ui.postDelayed(() -> show(3), 400); }), new LinearLayout.LayoutParams(-1, dp(48)));
        l.addView(button("Send a log mark", () -> { if (s() != null) { s().log("==== MARK"); toast("Marked"); } }), new LinearLayout.LayoutParams(-1, dp(48)));
        l.addView(button("Force stop BiMR", () -> { try { startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:com.boxchiptt.boxchipbimr"))); } catch (ActivityNotFoundException e) { toast("BiMR is not installed"); } }), new LinearLayout.LayoutParams(-1, dp(48)));
        head(l, "About"); TextView about = text("Version " + RadioService.version(this) + ", for the Boxchip S900A+ and A3 Pro. Transmitting needs an amateur licence, and is your responsibility.\n\nRepeaters: hearham.com, whose Australian data comes from the Wireless Institute of Australia with permission, and BrandMeister. Callsigns: RadioID.net. Check details before relying on them.\n\nBiMR and this app share one radio, so only run one at a time.", 14, DIM); l.addView(about); return scroll(l);
    }

    // ---- SSTV
    private Bitmap photo; private int[] shot; private TextView sstvText; private Button sstvSend, sstvTone; private java.io.File camera;
    private void source() {
        dialog().setTitle("Send a picture").setItems(new String[] { "Take a photo", "Choose from the gallery" }, (d, i) -> { try {
            if (i == 1) { startActivityForResult(Intent.createChooser(new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), "Picture"), 21); return; }
            camera = new java.io.File(getExternalFilesDir(null), "photo.jpg"); camera.delete(); StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build()); // lets the camera app be given a plain file path
            startActivityForResult(new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE).putExtra(android.provider.MediaStore.EXTRA_OUTPUT, Uri.fromFile(camera)), 20);
        } catch (ActivityNotFoundException e) { toast("No app can do that"); } }).show();
    }
    @Override protected void onActivityResult(int q, int result, Intent data) {
        if (q != 20 && q != 21 || result != RESULT_OK) return; Uri u = q == 20 ? camera == null ? null : Uri.fromFile(camera) : data == null ? null : data.getData(); if (u == null) return;
        toast("Loading the picture");
        new Thread(() -> { Bitmap b = null; try { b = load(u); } catch (IOException | RuntimeException | OutOfMemoryError e) { if (s() != null) s().log("Picture: " + e); } Bitmap g = b; ui.post(() -> { if (g == null) toast("That picture could not be opened"); else { photo = g; show(4); } }); }).start();
    }
    private Bitmap load(Uri u) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true; try (InputStream i = getContentResolver().openInputStream(u)) { BitmapFactory.decodeStream(i, null, o); }
        int n = 1; while (Math.min(o.outWidth, o.outHeight) / (n * 2) >= 512) n *= 2; o = new BitmapFactory.Options(); o.inSampleSize = n; Bitmap b; try (InputStream i = getContentResolver().openInputStream(u)) { b = BitmapFactory.decodeStream(i, null, o); } if (b == null) return null;
        int turn = 0; if (Build.VERSION.SDK_INT >= 24) try (InputStream i = getContentResolver().openInputStream(u)) { int k = new android.media.ExifInterface(i).getAttributeInt("Orientation", 1); turn = k == 3 ? 180 : k == 6 ? 90 : k == 8 ? 270 : 0; } catch (IOException e) { }
        if (turn == 0) return b; Matrix m = new Matrix(); m.postRotate(turn); return Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
    }
    /** The picture exactly as it will be sent, with the callsign across the top. */
    private Bitmap frame(int mode, boolean whole) {
        int h = Sstv.LINES[mode], top = 16; Bitmap b = Bitmap.createBitmap(320, h, Bitmap.Config.ARGB_8888); Canvas c = new Canvas(b); c.drawColor(0xFF000000); Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        float a = 320f / photo.getWidth(), d = (h - top) / (float) photo.getHeight(), k = whole ? Math.min(a, d) : Math.max(a, d), w = photo.getWidth() * k, v = photo.getHeight() * k; c.save(); c.clipRect(0, top, 320, h); c.drawBitmap(photo, null, new RectF((320 - w) / 2, top + (h - top - v) / 2, (320 + w) / 2, top + (h - top + v) / 2), p); c.restore();
        p.setColor(0xFFFFFFFF); p.setTypeface(Typeface.DEFAULT_BOLD); p.setTextSize(14); c.drawText(prefs.getString("call", ""), 6, 13, p); String t = Sstv.MODES[mode]; c.drawText(t, 314 - p.measureText(t), 13, p); return b;
    }
    private View sstv() {
        LinearLayout l = col(); l.setPadding(dp(16), dp(2), dp(16), dp(16)); head(l, "Send a picture"); int mode = Math.max(0, Math.min(2, prefs.getInt("sstv", 0))); boolean whole = prefs.getBoolean("whole", false);
        Bitmap f = frame(mode, whole); shot = new int[320 * f.getHeight()]; f.getPixels(shot, 0, 320, 0, 0, 320, f.getHeight()); ImageView v = new ImageView(this); v.setImageBitmap(f); v.setAdjustViewBounds(true); v.setScaleType(ImageView.ScaleType.FIT_CENTER); v.setContentDescription("The picture to send"); l.addView(v, new LinearLayout.LayoutParams(-1, dp(230)));
        sstvText = text("", 15, TXT); sstvText.setPadding(0, dp(8), 0, dp(4)); l.addView(sstvText);
        sstvSend = button("", () -> { RadioService r = s(); if (r == null) { toast("Turn the radio on first"); return; } if (r.sending) { r.ptt(false); return; } r.sendPicture(r.new Picture(shot, mode, prefs.getInt("gain", 50) / 100f)); }); l.addView(sstvSend, new LinearLayout.LayoutParams(-1, dp(60)));
        LinearLayout m = row(); m.setPadding(0, dp(8), 0, 0); m.addView(button(Sstv.MODES[mode] + "  ▾", () -> { String[] n = new String[3]; for (int i = 0; i < 3; i++) n[i] = Sstv.MODES[i] + ", " + Sstv.seconds(i) + " seconds"; dialog().setTitle("Mode").setSingleChoiceItems(n, mode, (d, i) -> { d.dismiss(); prefs.edit().putInt("sstv", i).apply(); show(4); }).show(); }), new LinearLayout.LayoutParams(0, dp(48), 1)); m.addView(button("Another picture", this::source), gap(new LinearLayout.LayoutParams(0, dp(48), 1))); l.addView(m);
        CheckBox w = check(l, "Show the whole picture, with borders", whole); w.setOnClickListener(x -> { prefs.edit().putBoolean("whole", w.isChecked()).apply(); show(4); });
        head(l, "Sound"); SeekBar g = new SeekBar(this); g.setMax(100); g.setProgress(prefs.getInt("gain", 50)); g.setContentDescription("Sound level"); TextView gt = text("Level " + g.getProgress() + "%", 14, DIM); l.addView(gt); l.addView(g, new LinearLayout.LayoutParams(-1, dp(44)));
        g.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() { public void onProgressChanged(SeekBar b, int n, boolean u) { gt.setText("Level " + n + "%"); } public void onStartTrackingTouch(SeekBar b) { } public void onStopTrackingTouch(SeekBar b) { prefs.edit().putInt("gain", b.getProgress()).apply(); } });
        if (!Model.me.soundRoutes) { sstvTone = null; l.addView(text("The picture is played through the loudspeaker into the microphone, so it is loud. This has not been tested on this radio.", 13, DIM)); return scroll(l); }
        int rt = s() == null ? 0 : s().route(); l.addView(button("Sound route: " + (rt + 1) + "  ▾", this::pickRoute), new LinearLayout.LayoutParams(-1, dp(48))); l.addView(text(RadioService.ROUTE[rt], 13, DIM));
        sstvTone = button("Find the best sound route", () -> { RadioService r = s(); if (r != null) r.sendPicture(r.new Picture(null, 0, prefs.getInt("gain", 50) / 100f)); }); LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-1, dp(48)); tp.topMargin = dp(8); l.addView(sstvTone, tp);
        l.addView(text("Transmits for about 15 seconds: one beep for route 1, two for route 2, and so on. Note which ones the other radio plays.", 13, DIM)); return scroll(l);
    }
    private void pickRoute() { if (s() == null) return; String[] n = new String[RadioService.ROUTE.length]; for (int i = 0; i < n.length; i++) n[i] = (i + 1) + ".  " + RadioService.ROUTE[i]; dialog().setTitle("Which one did the other radio play best?").setSingleChoiceItems(n, s().route(), (d, i) -> { d.dismiss(); prefs.edit().putInt("route", i).apply(); if (s() != null) s().log("Sound route " + (i + 1) + " chosen"); show(4); }).setNegativeButton("Cancel", null).show(); }
    private void showSstv(RadioService r) {
        if (r != null && r.tested) { r.tested = false; pickRoute(); }
        if (sstvText == null) return; String no = r == null ? "The radio is off" : r.sending ? null : r.noPicture(); boolean on = r != null && r.sending;
        sstvText.setText(on ? r.picture != null ? r.picture.text() : "Transmitting" : no != null ? no + "." : (r.txText.isEmpty() ? "" : r.txText + ". ") + "Ready on " + r.now.name + ", " + Channel.mhz(r.now.tx) + "."); sstvText.setTextColor(on ? RED : no != null ? AMBER : TXT);
        sstvSend.setText(on ? "Stop" : "Transmit picture"); sstvSend.setEnabled(on || no == null); sstvSend.setTextColor(on || no == null ? RED : DIM); if (sstvTone == null) return; sstvTone.setEnabled(!on && no == null); sstvTone.setTextColor(!on && no == null ? TXT : DIM);
    }

    // ---- Small helpers
    private abstract class Rows<T> extends BaseAdapter { final List<T> l; Rows(List<T> l) { this.l = l; } public int getCount() { return l.size(); } public T getItem(int i) { return l.get(i); } public long getItemId(int i) { return i; } public View getView(int i, View v, ViewGroup g) { return row(l.get(i)); } abstract View row(T t); }
    private LinearLayout row0() { LinearLayout r = row(); r.setPadding(0, dp(9), 0, dp(9)); r.setMinimumHeight(dp(56)); r.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS); return r; }
    private AlertDialog.Builder dialog() { return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert); }
    private void head(LinearLayout l, String t) { TextView h = text(t, 18, AMBER); h.setPadding(0, dp(18), 0, dp(4)); l.addView(h); }
    private EditText field(LinearLayout l, String label, String v, int type) { TextView t = text(label, 13, DIM); t.setPadding(0, dp(8), 0, 0); l.addView(t); EditText e = new EditText(this); e.setText(v); e.setInputType(type); e.setTextColor(TXT); e.setSingleLine(); e.setContentDescription(label); l.addView(e); return e; }
    private CheckBox check(LinearLayout l, String t, boolean on) { CheckBox c = new CheckBox(this); c.setText(t); c.setTextColor(TXT); c.setChecked(on); c.setMinHeight(dp(44)); l.addView(c); return c; }
    private Spinner spin(LinearLayout l, String[] v, int i) { Spinner s = new Spinner(this, Spinner.MODE_DIALOG); s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, v)); s.setSelection(Math.max(0, i)); s.setMinimumHeight(dp(44)); l.addView(s); return s; }
    private static double num(EditText e) { try { return Double.parseDouble(e.getText().toString().trim()); } catch (NumberFormatException x) { return -1; } }
    private void hideKeys() { View f = getCurrentFocus(); if (f != null) ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(f.getWindowToken(), 0); }
    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams gap(LinearLayout.LayoutParams p) { p.leftMargin = dp(8); return p; }
    private LinearLayout col() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }
    private ScrollView scroll(View v) { ScrollView s = new ScrollView(this); s.setVerticalScrollBarEnabled(false); s.addView(v); return s; }
    private TextView text(String s, int sp, int c) { TextView t = new TextView(this); t.setText(s); t.setTextSize(sp); t.setTextColor(c); return t; }
    private void press(View v, Runnable r) { v.setOnClickListener(x -> r.run()); }
    private Button button(String s, Runnable r) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); b.setTextSize(15); b.setTextColor(TXT); b.setStateListAnimator(null); b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(dp(12), 0, dp(12), 0);
        GradientDrawable d = new GradientDrawable(); d.setColor(PANEL); d.setStroke(1, LINE); d.setCornerRadius(dp(6)); b.setBackground(new RippleDrawable(android.content.res.ColorStateList.valueOf(0x44FFFFFF), d, null)); if (r != null) press(b, r); return b;
    }
}
