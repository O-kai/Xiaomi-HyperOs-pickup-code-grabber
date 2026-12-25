package io.github.okaidev.pickupcode;

import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class PrivacyTest {
    @Test public void keepRawDefaultsTrueAndCanBeTurnedOff() {
        Context app = RuntimeEnvironment.getApplication();
        assertTrue(Privacy.keepRaw(app));
        Privacy.setKeepRaw(app, false);
        assertFalse(Privacy.keepRaw(app));
        Privacy.setKeepRaw(app, true);
    }

    @Test public void redactionKeepsStageButHidesCodesAndPhones() {
        String red = Privacy.redact("code=12-3-4567 phone=13800138000 stage=ok");
        assertTrue(red.contains("<code>"));
        assertTrue(red.contains("<sender>"));
        assertTrue(red.contains("stage=ok"));
        assertFalse(red.contains("12-3-4567"));
        assertFalse(red.contains("13800138000"));
        assertTrue(Privacy.code("12-3-4567").endsWith("…67>"));
        assertTrue(Privacy.path("/data/a/b").startsWith("<path len="));
        assertTrue(Privacy.error(new IllegalStateException("secret")).contains("msgLen="));
    }
}
