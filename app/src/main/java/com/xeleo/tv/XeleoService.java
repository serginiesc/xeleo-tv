package com.xeleo.tv;

import android.accessibilityservice.AccessibilityService;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.HashMap;
import java.util.Map;

/**
 * XELEO TV's helper service. Accessibility services keep running while apps come and go and may do a few things an
 * ordinary app cannot, so this is where they live:
 * - the remote's Settings key opens the quick settings panel (so does a long press on Home, where the system lets it
 *   through; the onn keeps it);
 * - the system power menu (restart, power off) for the panel's Reiniciar tile;
 * - the sleep timer, which puts the TV to sleep with GLOBAL_ACTION_LOCK_SCREEN;
 * - the recent apps on Home: every app that comes to the screen, however it was opened;
 * - the remote's app buttons the person assigned (RemoteKeys).
 *
 * Enable over adb:
 *   settings put secure enabled_accessibility_services com.xeleo.tv/.XeleoService
 *   settings put secure accessibility_enabled 1
 */
public class XeleoService extends AccessibilityService {

    private static XeleoService running;
    private GameAlerts alerts;
    private InputWatcher inputs;
    /** The app on screen now, from window changes; Home skips game alerts (it shows the game itself). */
    private volatile String foreground = "";

    static boolean homeOnScreen() {
        XeleoService s = running;
        return s != null && s.getPackageName().equals(s.foreground);
    }

    String foregroundPackage() {
        return foreground;
    }

    /** ControlReceiver INPUT_TEST: the card for an input that was just connected, to see how it looks. */
    static boolean testInputCard() {
        XeleoService s = running;
        if (s == null || s.inputs == null) return false;
        s.inputs.showCard("HDMI 2");
        return true;
    }

    /** ControlReceiver SPORTS_TEST: a sample alert card, to see how it looks. */
    static boolean testAlert() {
        XeleoService s = running;
        if (s == null || s.alerts == null) return false;
        s.alerts.test();
        return true;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    /** When the TV goes to sleep, in System.currentTimeMillis(); 0 when no timer is set. */
    private static long sleepAt;
    private final Runnable sleep = () -> {
        sleepAt = 0;
        performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    };

    /** Packages with a TV launch entry, so only real apps (not dialogs or system UI) count as recent. */
    private final Map<String, Boolean> launchable = new HashMap<>();
    private String lastApp;

    /** Opens the system power menu (Restart, Power off). False when the service is not running. */
    static boolean showPowerMenu() {
        return running != null && running.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }

    /** Starts (minutes > 0) or cancels (0) the sleep timer. False when the service is not running. */
    static boolean setSleepTimer(int minutes) {
        XeleoService s = running;
        if (s == null) return false;
        s.handler.removeCallbacks(s.sleep);
        if (minutes <= 0) {
            sleepAt = 0;
        } else {
            sleepAt = System.currentTimeMillis() + minutes * 60_000L;
            s.handler.postDelayed(s.sleep, minutes * 60_000L);
        }
        return true;
    }

    /** Minutes left on the sleep timer, rounded up; 0 when none is set. */
    static int sleepMinutesLeft() {
        if (sleepAt == 0) return 0;
        long left = sleepAt - System.currentTimeMillis();
        return left <= 0 ? 0 : (int) ((left + 59_999) / 60_000);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = this;
        Sports.init(this);
        alerts = new GameAlerts(this);
        inputs = new InputWatcher(this);
        inputs.start();
        ownHome = classicAndroidTv();
        homeElsewhere = homeIsElsewhere();
        // The TV has just come on showing Google's home screen: XELEO goes over it. Only then: the service also
        // reconnects later (an update, Android restarting it), and that mustn't pull anyone out of an app.
        if (homeElsewhere && android.os.SystemClock.elapsedRealtime() < 180_000) handler.postDelayed(this::goHome, 1500);
    }

    // ---------------------------------------------------------------- Home, with Google's home screen left on
    //
    // Google TV's assistant (Gemini) takes the account from Google's own home screen: with that app turned off it
    // closes as soon as it opens ("AccountIdMissing"). So that app may stay on, and then Android sends Home to it,
    // whatever home screen is chosen. XELEO keeps Home from here instead: the Home key opens XELEO, and Google's
    // home screen is covered whenever it comes up by itself (Back out of an app, or the TV coming on) — but not when
    // the assistant has just been asked something, since it shows some of its answers there.

    private static final String ASSISTANT = "com.google.android.katniss";
    private static final long ASSISTANT_MS = 45_000;
    /** Home would open another home screen than XELEO; looked up again at every press of Home. */
    private boolean homeElsewhere;
    private boolean homeTaken;
    /** When the assistant was last on screen or asked for, in uptimeMillis. */
    private static volatile long assistantAt = -ASSISTANT_MS;
    /** Google's home screen is on screen because the assistant sent the person there: it is left alone. */
    private static volatile boolean googleHomeAllowed;

    /** XELEO's Home is on screen again: the next time Google's comes up by itself, it is covered. */
    static void homeShown() {
        googleHomeAllowed = false;
    }

    /**
     * With Google TV's home screen turned off (install.sh --replace-google-home) the assistant closes as it opens,
     * without a word: says why, on Home's Gemini button and on the remote's microphone. True if it had to.
     */
    static boolean assistantNotice(android.content.Context c) {
        try {
            if (c.getPackageManager().getApplicationInfo("com.google.android.apps.tv.launcherx",
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS).enabled) return false;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;   // not a Google TV
        }
        android.widget.Toast.makeText(c, "Gemini no puede contestar: el inicio de Google está apagado en esta tele. "
                + "Se prende desde la computadora, instalando XELEO otra vez con --restore-google-home.",
                android.widget.Toast.LENGTH_LONG).show();
        return true;
    }

    /** Whether Google's home screen is there and on: its panel (Google Home, Wi-Fi, Bluetooth) can be opened. */
    static boolean googlePanelThere(android.content.Context c) {
        try {
            return running != null && c.getPackageManager().getApplicationInfo("com.google.android.apps.tv.launcherx", 0).enabled;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /** Google's own panel, the one its home opens on a held Home; XELEO stays out of its way as with the assistant. */
    static boolean googlePanel() {
        if (running == null) return false;
        assistantAsked();
        return running.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS);
    }

    /** Home's Gemini button was pressed. */
    static void assistantAsked() {
        assistantAt = android.os.SystemClock.uptimeMillis();
    }

    private static boolean googleHome(String pkg) {
        return "com.google.android.apps.tv.launcherx".equals(pkg) || "com.google.android.tvlauncher".equals(pkg);
    }

    private boolean homeIsElsewhere() {
        try {
            android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            return r != null && r.activityInfo != null && !getPackageName().equals(r.activityInfo.packageName);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** XELEO's Home: Android's own way where that leads here, and XELEO opened by name where it leads to Google's. */
    private void goHome() {
        if (homeElsewhere) {
            try {
                // Without ACTION_MAIN, so it doesn't stand in for the home screen the assistant answers to.
                startActivity(new Intent(this, HomeActivity.class).addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                return;
            } catch (RuntimeException ignored) {
            }
        }
        performGlobalAction(GLOBAL_ACTION_HOME);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        handler.removeCallbacks(sleep);
        sleepAt = 0;
        if (alerts != null) alerts.stop();
        alerts = null;
        if (inputs != null) inputs.stop();
        inputs = null;
        running = null;
        return super.onUnbind(intent);
    }

    /**
     * Whether XELEO times the Home key itself: on Android TV's classic launcher (the Philips NeoViu) a long press on
     * Home opens the system's "all apps", which is Settings' list once that launcher is off, and the remote sends no
     * repeats to tell a long press by. There Home is taken whole: a short press goes home, a long one opens quick settings.
     */
    private boolean ownHome;
    private boolean homeLong;
    private final Runnable homeHeld = () -> {
        homeLong = true;
        HomeActivity.openQuickSettings(this);
    };

    private boolean classicAndroidTv() {
        try {
            getPackageManager().getPackageInfo("com.google.android.tvlauncher",
                    android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS);
            return true;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // A held volume key. On some TVs (a TCL with its 100 steps) a key that passes through this service's filter
    // isn't repeated by the system: one step a press. The first step is the system's; if the volume then stays put
    // while the key is still down, the steps are made here until it is let go.
    private int volumeDir;
    private int volumeSeen;
    private long volumeSince;
    private final Runnable volumeCheck = () -> {
        android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
        if (volumeDir == 0 || am == null || am.isVolumeFixed()) return;
        // Moved on its own since the first step: this TV repeats the key itself.
        if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) != volumeSeen) return;
        handler.post(this.volumeStep);
    };
    private final Runnable volumeStep = new Runnable() {
        @Override
        public void run() {
            android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
            // Ten seconds at most: a key-up that never arrives mustn't leave the volume climbing.
            if (volumeDir == 0 || am == null || android.os.SystemClock.uptimeMillis() - volumeSince > 10_000) return;
            try {
                am.adjustSuggestedStreamVolume(volumeDir, android.media.AudioManager.USE_DEFAULT_STREAM_TYPE,
                        android.media.AudioManager.FLAG_SHOW_UI);
            } catch (RuntimeException ignored) {
                return;
            }
            // A TV with few steps (an onn's 25) goes slower than one with a hundred: about three seconds end to end.
            int max = Math.max(1, am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC));
            handler.postDelayed(this, Math.max(70, 3000 / max));
        }
    };

    private void volumeHeld(int key, boolean down, int repeat) {
        // The key's repeats may reach here (an onn) and still move nothing: whether the TV does the work is told
        // by the volume itself, in volumeCheck, not by them.
        if (down && repeat > 0) return;
        handler.removeCallbacks(volumeCheck);
        handler.removeCallbacks(volumeStep);
        volumeDir = 0;
        if (!down) return;   // let go
        volumeDir = key == KeyEvent.KEYCODE_VOLUME_UP ? android.media.AudioManager.ADJUST_RAISE
                : android.media.AudioManager.ADJUST_LOWER;
        volumeSince = android.os.SystemClock.uptimeMillis();
        // What the volume is once the press's own step is in; then, a moment later, whether it moved again.
        handler.postDelayed(() -> {
            android.media.AudioManager am = getSystemService(android.media.AudioManager.class);
            if (am != null) volumeSeen = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC);
        }, 200);
        handler.postDelayed(volumeCheck, 750);
    }

    /** The settings button on a TCL remote (RC902V): a key of TCL's own, which its system ignores without its launcher. */
    static final int TCL_SETTINGS = 4077;

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        // The remote's Settings key: the onn's gear sends KEYCODE_NOTIFICATION, a TCL's its own 4077, others
        // KEYCODE_SETTINGS. Taken here,
        // so Google TV's own panel (which the onn would open, and which isn't there without its launcher) doesn't.
        int key = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (key == KeyEvent.KEYCODE_VOLUME_UP || key == KeyEvent.KEYCODE_VOLUME_DOWN) {
            volumeHeld(key, down && !event.isCanceled(), event.getRepeatCount());
            return false;   // the press itself stays the system's
        }
        // Personalizar > Botones del control waiting for a button: it goes there, and does nothing else.
        RemoteKeys.Listener learn = RemoteKeys.learning;
        if (learn != null && !RemoteKeys.reserved(key)) {
            if (!down && !event.isCanceled()) handler.post(() -> learn.pressed(key));
            return true;
        }
        if (!RemoteKeys.reserved(key)) {
            String app = RemoteKeys.app(this, key);
            if (app != null) {
                if (!down && !event.isCanceled()) RemoteKeys.open(this, app);
                return true;
            }
        }
        // The Philips NeoViu's remote has no settings key; its Menu key sends ALL_APPS, which Android TV hands to the
        // system's home app (its settings, once Google's launcher is off), not to XELEO.
        if (key == KeyEvent.KEYCODE_SETTINGS || key == KeyEvent.KEYCODE_NOTIFICATION || key == TCL_SETTINGS
                || key == KeyEvent.KEYCODE_ALL_APPS) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) HomeActivity.openQuickSettings(this);
            return true;
        }
        if (key == KeyEvent.KEYCODE_ASSIST || key == KeyEvent.KEYCODE_VOICE_ASSIST || key == KeyEvent.KEYCODE_SEARCH) {
            assistantAsked();   // the remote's microphone; the key itself goes on to the assistant
            if (down && event.getRepeatCount() == 0) assistantNotice(this);
            return false;
        }
        if (key == KeyEvent.KEYCODE_HOME && down && event.getRepeatCount() == 0) {
            homeElsewhere = homeIsElsewhere();
            homeTaken = ownHome || homeElsewhere;
        }
        if (homeTaken && key == KeyEvent.KEYCODE_HOME) {
            if (down && event.getRepeatCount() == 0) {
                homeLong = false;
                handler.postDelayed(homeHeld, 500);
            } else if (!down) {
                handler.removeCallbacks(homeHeld);
                // Injected by the system, this Home doesn't come back through here.
                if (!homeLong && !event.isCanceled()) goHome();
            }
            return true;
        }
        // Long press on Home opens quick settings, as on Google TV. The short press passes through untouched;
        // after a long press Android drops the Home release itself, so Home does not cover the panel.
        if (event.getKeyCode() == KeyEvent.KEYCODE_HOME && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 1) {
            HomeActivity.openQuickSettings(this);
        }
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event.getPackageName() == null) return;
        String pkg = event.getPackageName().toString();
        if (ASSISTANT.equals(pkg)) {
            assistantAsked();
        } else if (googleHome(pkg)) {
            if (!googleHomeAllowed) {
                if (android.os.SystemClock.uptimeMillis() - assistantAt < ASSISTANT_MS) {
                    googleHomeAllowed = true;
                } else {
                    homeElsewhere = true;
                    goHome();
                    return;
                }
            }
        } else if (!"com.android.systemui".equals(pkg)) {
            googleHomeAllowed = false;
        }
        if (!"com.android.systemui".equals(pkg)) foreground = pkg;
        if (pkg.equals(lastApp) || pkg.equals(getPackageName())) return;
        Boolean app = launchable.get(pkg);
        if (app == null) {
            app = getPackageManager().getLeanbackLaunchIntentForPackage(pkg) != null;
            launchable.put(pkg, app);
        }
        if (!app) return;
        lastApp = pkg;
        Recents.record(this, pkg);
    }

    @Override
    public void onInterrupt() {
    }
}
