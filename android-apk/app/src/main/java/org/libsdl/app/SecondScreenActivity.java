package org.libsdl.app;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Hosts the second-screen touch panel on displays where the system does not allow
 * a Presentation. Started and finished by {@link SecondScreenPanel}.
 */
public class SecondScreenActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(SecondScreenPanel.buildView(this));
        SecondScreenPanel.styleWindow(getWindow());
        SecondScreenPanel.onActivityCreated(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            SecondScreenPanel.styleWindow(getWindow());
        }
    }

    @Override
    protected void onDestroy() {
        SecondScreenPanel.onActivityDestroyed(this);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // The panel stays up for as long as the game is in the foreground.
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        return SecondScreenPanel.forwardKey(event) || super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        return SecondScreenPanel.forwardMotion(event) || super.dispatchGenericMotionEvent(event);
    }
}
