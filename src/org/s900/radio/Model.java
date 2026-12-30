package org.s900.radio;

/**
 * What each supported radio can do. The screens and the service ask this instead of testing for a particular radio,
 * so a control that would do nothing is left out, and one rule decides which channels a radio may not transmit on.
 */
final class Model {
    static final Model S900A = new Model("Boxchip S900A+", false), A3PRO = new Model("Boxchip A3 Pro", true);
    /** The radio this is running on. */
    static Model me = A3.here() ? A3PRO : S900A;

    final String name; private final boolean a3;
    /** Scanning and the DMR finder retune constantly. The A3 Pro's module writes every change to its own memory, and cannot change colour code. */
    final boolean scan, finder;
    /** FM width, DMR slot and the list of talkgroups to receive can be set. */
    final boolean width, slots, groupList;
    /** Has the S900A+'s big side key, and its switches between phone sound and transmitter. */
    final boolean sideKey, soundRoutes;
    final int volume;

    private Model(String name, boolean a3) {
        this.name = name; this.a3 = a3; scan = finder = width = slots = groupList = sideKey = soundRoutes = !a3; volume = a3 ? 2 : 7;
    }

    static final String CB = "CB is receive-only on this radio", REPEATER = "DMR repeaters are receive-only on this radio", COLOUR = "This radio only has colour code 1";
    /** Why this radio may not transmit on a channel that the app would otherwise allow, or null. */
    String refuses(Channel c) {
        if (!a3) return null;
        if (c.zone.equals(Db.CB)) return CB; // its FM width is not known, and CB needs narrow
        if (c.dmr && c.cc != 1) return COLOUR;
        return c.dmr && c.tx != c.hz ? REPEATER : null;
    }
    /** The same in a few words for a list, or an empty string. */
    String badge(Channel c) { String r = refuses(c); return r == null ? "" : r.equals(COLOUR) ? "Colour code not supported" : "Receive only"; }

    Radio driver(Radio.Events ev) { return a3 ? new A3(ev) : new Radio(ev); }
    /** Stops any transmission without needing a driver, for when the app crashes. */
    void kill() { if (a3) Port.control(A3.DIR + "digital_intercom", "0"); else Port.control("/proc/dmr_int", "1"); }
    String[][] keys() { return a3 ? Keys.PRESET_A3 : Keys.PRESET; }
    String[][] twins() { return a3 ? Keys.TWIN_A3 : Keys.TWIN; }
}
