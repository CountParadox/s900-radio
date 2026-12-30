package org.s900.radio;

import android.accessibilityservice.AccessibilityService;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** Optional. Lets taught keys that only send key codes work outside the app. It takes those keys and ignores the rest. */
public class KeyService extends AccessibilityService {
    static boolean on;
    @Override protected void onServiceConnected() { on = true; }
    @Override public boolean onUnbind(android.content.Intent i) { on = false; if (RadioService.me != null) RadioService.me.keysLost(); return false; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) { }
    @Override public void onInterrupt() { }
    @Override protected boolean onKeyEvent(KeyEvent e) { RadioService r = RadioService.me; return r != null && !r.teaching && r.keyCode(e); }
}
