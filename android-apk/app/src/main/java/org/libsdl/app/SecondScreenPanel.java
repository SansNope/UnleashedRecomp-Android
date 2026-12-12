package org.libsdl.app;

import android.app.ActivityOptions;
import android.app.Presentation;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/**
 * Touch panel for the second screen of dual-screen handhelds (for example the AYN Thor).
 *
 * While the game is in the foreground, the companion page (PanelRootView: header, MAP /
 * ITEMS / STATS / RECORDS and the Finder) is shown on the other display. Its data comes from
 * LivePoller, which runs only while the panel has a display to show on, and only reads.
 *
 * On a device with a single display nothing is started at all: no display listener, no
 * poller, no window.
 *
 * The panel is shown as a Presentation where the system allows one, and as a small
 * Activity launched on the second display otherwise. Either window can take input
 * focus when touched, so both forward gamepad and key events to SDL.
 */
final class SecondScreenPanel {
    private static final String TAG = "SecondScreen";

    private static SDLActivity sGame;
    private static Presentation sPresentation;
    private static SecondScreenActivity sActivity;
    private static boolean sActive;
    /** The panel activity was started and has not reported back yet. */
    private static boolean sLaunching;
    private static final long LAUNCH_LIMIT_MS = 3000L;
    private static long sReshowWindow;
    private static int sReshowCount;
    private static final Runnable sLaunchTimeout = new Runnable() {
        @Override
        public void run() {
            sLaunching = false;
        }
    };
    private static DisplayManager.DisplayListener sListener;
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private SecondScreenPanel() {}

    /** True while the panel is up; the game then ignores focus moving to the panel. */
    static boolean isShowing() {
        return sActive && (sPresentation != null || sActivity != null || sLaunching);
    }

    static void start(SDLActivity game) {
        final DisplayManager dm = (DisplayManager) game.getSystemService(Context.DISPLAY_SERVICE);
        if (dm == null || dm.getDisplays().length < 2) {
            // Single-screen device: the panel stays out of the way entirely.
            return;
        }
        sGame = game;
        sActive = true;
        if (sListener == null) {
            sListener = new DisplayManager.DisplayListener() {
                @Override public void onDisplayAdded(int id) { refresh(); }
                @Override public void onDisplayRemoved(int id) { refresh(); }
                @Override public void onDisplayChanged(int id) {
                    // A presentation dismisses itself when its display changes size or turns.
                    if (sActivity == null && !sLaunching &&
                        (sPresentation == null || !sPresentation.isShowing())) {
                        refresh();
                    }
                }
            };
            dm.registerDisplayListener(sListener, sMain);
        }
        refresh();
    }

    /** Main thread. The poller runs only while a second display is there to show the panel. */
    private static void startPoller() {
        if (sGame == null) {
            return;
        }
        // Before the window: the page finds the poller and its Finder when it is attached.
        try {
            LivePoller.start(sGame);
        } catch (Throwable throwable) {
            Log.w(TAG, "Live data could not start; the panel shows without it", throwable);
        }
    }

    private static void stopPoller() {
        try {
            LivePoller.stop();
        } catch (Throwable throwable) {
            Log.w(TAG, "Live data could not stop cleanly", throwable);
        }
    }

    static void stop() {
        if (!sActive && sGame == null) {
            return;
        }
        sActive = false;
        stopPoller();
        if (sGame != null && sListener != null) {
            DisplayManager dm = (DisplayManager) sGame.getSystemService(Context.DISPLAY_SERVICE);
            dm.unregisterDisplayListener(sListener);
        }
        sListener = null;
        hide();
        sGame = null;
    }

    static void onActivityCreated(SecondScreenActivity activity) {
        clearLaunching();
        if (!sActive) {
            activity.finish();
            return;
        }
        sActivity = activity;
    }

    static void onActivityDestroyed(SecondScreenActivity activity) {
        if (sActivity == activity) {
            sActivity = null;
        }
    }

    private static void clearLaunching() {
        sLaunching = false;
        sMain.removeCallbacks(sLaunchTimeout);
    }

    private static void hide() {
        clearLaunching();
        if (sPresentation != null) {
            // Cleared first, so that the dismiss listener does not open the panel again.
            Presentation presentation = sPresentation;
            sPresentation = null;
            try {
                presentation.dismiss();
            } catch (Exception ignored) {
            }
        }
        if (sActivity != null) {
            sActivity.finish();
            sActivity = null;
        }
    }

    private static Display pickDisplay() {
        if (sGame == null) {
            return null;
        }
        int own = sGame.getWindowManager().getDefaultDisplay().getDisplayId();
        DisplayManager dm = (DisplayManager) sGame.getSystemService(Context.DISPLAY_SERVICE);
        for (Display display : dm.getDisplays()) {
            if (display.getDisplayId() == own) {
                continue;
            }
            if ((display.getFlags() & Display.FLAG_PRIVATE) != 0) {
                continue;
            }
            if (display.getState() == Display.STATE_OFF) {
                continue;
            }
            return display;
        }
        return null;
    }

    private static void refresh() {
        if (!sActive || sGame == null) {
            return;
        }
        Display display = pickDisplay();
        if (display == null) {
            hide();
            stopPoller();
            return;
        }
        startPoller();
        if (sPresentation != null && sPresentation.isShowing() &&
            sPresentation.getDisplay().getDisplayId() == display.getDisplayId()) {
            return;
        }
        if (sActivity != null || sLaunching) {
            return;
        }
        hide();
        Log.i(TAG, "Second display " + display.getDisplayId() + " (" + display.getName() +
            ") flags=0x" + Integer.toHexString(display.getFlags()));
        try {
            PanelPresentation presentation = new PanelPresentation(sGame, display);
            presentation.show();
            sPresentation = presentation;
            Log.i(TAG, "Panel shown as a presentation");
        } catch (Exception exception) {
            Log.w(TAG, "Presentation refused, launching the panel activity instead", exception);
            sPresentation = null;
            try {
                Intent intent = new Intent(sGame, SecondScreenActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                ActivityOptions options = ActivityOptions.makeBasic();
                options.setLaunchDisplayId(display.getDisplayId());
                // From here until the activity reports back the game must not take the focus
                // moving to the other screen as "paused".
                sLaunching = true;
                sMain.removeCallbacks(sLaunchTimeout);
                sMain.postDelayed(sLaunchTimeout, LAUNCH_LIMIT_MS);
                sGame.startActivity(intent, options.toBundle());
                Log.i(TAG, "Panel shown as an activity");
            } catch (Exception inner) {
                clearLaunching();
                Log.e(TAG, "Could not show the panel on the second display", inner);
            }
        }
    }

    // ---------------------------------------------------------------- input

    /** Routes a key event that reached the panel window to the game. */
    static boolean forwardKey(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN ||
            code == KeyEvent.KEYCODE_VOLUME_MUTE || code == KeyEvent.KEYCODE_HOME ||
            code == KeyEvent.KEYCODE_POWER) {
            return false;
        }
        if (code == KeyEvent.KEYCODE_BACK &&
            !SDLControllerManager.isDeviceSDLJoystick(event.getDeviceId())) {
            return true;
        }
        if (SDLActivity.mBrokenLibraries) {
            return false;
        }
        try {
            return SDLActivity.handleKeyEvent(null, code, event, null);
        } catch (Throwable throwable) {
            return false;
        }
    }

    /** Routes a stick or trigger event that reached the panel window to the game. */
    static boolean forwardMotion(MotionEvent event) {
        if (SDLActivity.mBrokenLibraries) {
            return false;
        }
        if ((event.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
            try {
                return SDLControllerManager.handleJoystickMotionEvent(event);
            } catch (Throwable throwable) {
                return false;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- view

    static View buildView(final Context context) {
        return new PanelRootView(context);
    }

    static void styleWindow(Window window) {
        if (window == null) {
            return;
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON |
            WindowManager.LayoutParams.FLAG_FULLSCREEN);
        window.getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    // ---------------------------------------------------------------- windows

    private static final class PanelPresentation extends Presentation {
        PanelPresentation(Context outer, Display display) {
            super(outer, display);
        }

        @Override
        protected void onCreate(Bundle savedInstanceState) {
            super.onCreate(savedInstanceState);
            setCancelable(false);
            setContentView(buildView(getContext()));
            styleWindow(getWindow());
            setOnDismissListener(new android.content.DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(android.content.DialogInterface dialog) {
                    // Dismissed by the system (display changed), not by hide(): show it again.
                    if (sPresentation == PanelPresentation.this) {
                        sPresentation = null;
                        long now = android.os.SystemClock.elapsedRealtime();
                        if (now - sReshowWindow > 10000L) {
                            sReshowWindow = now;
                            sReshowCount = 0;
                        }
                        if (++sReshowCount > 5) {
                            // A display that keeps refusing: wait for its next change instead.
                            Log.w(TAG, "Presentation dismissed again and again; waiting for the display");
                            return;
                        }
                        Log.i(TAG, "Presentation dismissed by the system, showing the panel again");
                        sMain.post(new Runnable() {
                            @Override
                            public void run() {
                                refresh();
                            }
                        });
                    }
                }
            });
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return forwardKey(event) || super.dispatchKeyEvent(event);
        }

        @Override
        public boolean dispatchGenericMotionEvent(MotionEvent event) {
            return forwardMotion(event) || super.dispatchGenericMotionEvent(event);
        }
    }
}
