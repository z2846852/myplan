package com.z2846852.mydev;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.goterl.lazysodium.SodiumAndroid;
import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TodoSigningNativeTest {
    @Test public void disposableBundleCanBeSealedAndOpenedWithAndroidLibsodium() throws Exception {
        SodiumAndroid sodium = TodoSigningGitHub.sodium();
        byte[] receiverPublic = new byte[32];
        byte[] receiverPrivate = new byte[32];
        assertEquals(0, sodium.crypto_box_keypair(receiverPublic, receiverPrivate));
        try (TodoSigningBundle synthetic = TodoSigningBundle.generate()) {
            byte[] bundle = synthetic.githubPayload();
            byte[] ciphertext = null;
            byte[] decoded = new byte[bundle.length];
            try {
                ciphertext = TodoSigningGitHub.sealedBox(bundle, receiverPublic);
                assertEquals(bundle.length + 48, ciphertext.length);
                assertEquals(0, sodium.crypto_box_seal_open(
                    decoded, ciphertext, ciphertext.length, receiverPublic, receiverPrivate));
                assertTrue("Synthetic sealed box did not roundtrip", java.security.MessageDigest.isEqual(bundle, decoded));
            } finally {
                Arrays.fill(bundle, (byte) 0);
                Arrays.fill(decoded, (byte) 0);
                if (ciphertext != null) Arrays.fill(ciphertext, (byte) 0);
            }
        } finally {
            Arrays.fill(receiverPrivate, (byte) 0);
        }
    }

    @Test public void oneTapEntryOnCleanEmulatorExplainsMissingGitHubPermission() {
        // No PAT, no mock or real GitHub call; this is the actual app UI and offline auth guard.
        try (ActivityScenario<TodoSigningActivity> scenario =
                     ActivityScenario.launch(TodoSigningActivity.class)) {
            boolean[] pressed = {false};
            boolean[] explained = {false};
            for (int retry = 0; retry < 80 && !explained[0]; retry++) {
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    if (!pressed[0]) {
                        TextView entry = findText(root, "一键配置 My Todo 签名");
                        if (entry instanceof Button && entry.isEnabled()) {
                            pressed[0] = entry.performClick();
                        }
                    }
                    explained[0] = findText(root, "现有凭据不能配置此仓库") != null;
                });
                if (!explained[0]) SystemClock.sleep(100);
            }
            assertTrue("One-tap UI did not enter the missing-access recovery route", pressed[0] && explained[0]);
        }
    }

    private static TextView findText(View parent, String startsWith) {
        if (parent instanceof TextView && ((TextView) parent).getText().toString().startsWith(startsWith)) {
            return (TextView) parent;
        }
        if (parent instanceof ViewGroup) {
            ViewGroup children = (ViewGroup) parent;
            for (int i = 0; i < children.getChildCount(); i++) {
                TextView result = findText(children.getChildAt(i), startsWith);
                if (result != null) return result;
            }
        }
        return null;
    }

    @Test public void disposableAvdReusesTheSameLocalSigningIdentityAcrossVaultInstances() throws Exception {
        // CI starts a newly erased emulator, not a user's existing phone or credentials.
        TodoSigningLocalProvisioning first = new TodoSigningLocalProvisioning(
            ApplicationProvider.getApplicationContext());
        String pin;
        try (TodoSigningBundle bundle = first.loadOrCreate()) {
            assertNotNull(bundle);
            pin = bundle.fingerprint();
        }
        TodoSigningLocalProvisioning reopened = new TodoSigningLocalProvisioning(
            ApplicationProvider.getApplicationContext());
        assertEquals(pin, reopened.currentPin());
    }
}
