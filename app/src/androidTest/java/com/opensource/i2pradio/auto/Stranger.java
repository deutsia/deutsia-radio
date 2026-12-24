package com.opensource.i2pradio.auto;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.media.browse.MediaBrowser;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import android.view.KeyEvent;

/**
 * Asks the service for the car as another app does. In Java and with Android's own classes only,
 * because the package of the tests has no others when it runs on its own.
 */
public class Stranger extends Activity {
    private final Bundle answer = new Bundle();
    private MediaBrowser browser;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        answer.putInt("uid", Process.myUid());
        ComponentName service = getIntent().getParcelableExtra("service");
        if ("button".equals(getIntent().getStringExtra("what"))) {
            for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                startService(new Intent(Intent.ACTION_MEDIA_BUTTON).setComponent(service)
                        .putExtra(Intent.EXTRA_KEY_EVENT, new KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PAUSE)));
            }
            answer("sent");
            return;
        }
        Uri picture = getIntent().getParcelableExtra("picture");
        browser = new MediaBrowser(this, service, new MediaBrowser.ConnectionCallback() {
            @Override public void onConnected() { finishWith("connected", picture); }
            @Override public void onConnectionFailed() { finishWith("refused", picture); }
        }, null);
        browser.connect();
    }

    private void finishWith(String result, Uri picture) {
        try {
            getContentResolver().openInputStream(picture).close();
            answer.putString("picture", "opened");
        } catch (Exception e) {
            answer.putString("picture", e.getClass().getSimpleName());
        }
        browser.disconnect();
        answer(result);
    }

    private void answer(String result) {
        answer.putString("result", result);
        ((ResultReceiver) getIntent().getParcelableExtra("answer")).send(0, answer);
        finish();
    }
}
