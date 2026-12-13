package io.github.abdurazaaqmohammed.feature.system.appops;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * JVM coverage of AppOps elevated routing: an enabled-but-unavailable
 * channel must fall through to the next priority (ROOT &gt; DHIZUKU &gt;
 * SHIZUKU), and only the absence of any available enabled channel may
 * resolve to NONE (the error case in execElevated).
 */
public class AppOpsRoutingTest {

    private static AppOpsEngine.ElevatedChannel resolve(
            boolean rootEnabled, boolean rootAvailable,
            boolean dhizukuEnabled, boolean dhizukuGranted,
            boolean shizukuEnabled, boolean shizukuReady) {
        return AppOpsEngine.resolveElevatedChannel(rootEnabled, rootAvailable,
                dhizukuEnabled, dhizukuGranted, shizukuEnabled, shizukuReady);
    }

    @Test
    public void highestPriorityAvailableChannelWins() {
        assertEquals(AppOpsEngine.ElevatedChannel.ROOT,
                resolve(true, true, true, true, true, true));
        assertEquals(AppOpsEngine.ElevatedChannel.DHIZUKU,
                resolve(false, false, true, true, true, true));
        assertEquals(AppOpsEngine.ElevatedChannel.SHIZUKU,
                resolve(false, false, false, false, true, true));
    }

    @Test
    public void enabledButUnavailableRootFallsThroughToDhizuku() {
        assertEquals(AppOpsEngine.ElevatedChannel.DHIZUKU,
                resolve(true, false, true, true, true, true));
    }

    @Test
    public void enabledButUnavailableRootAndDhizukuFallThroughToShizuku() {
        assertEquals(AppOpsEngine.ElevatedChannel.SHIZUKU,
                resolve(true, false, true, false, true, true));
        assertEquals(AppOpsEngine.ElevatedChannel.SHIZUKU,
                resolve(true, false, false, false, true, true));
    }

    @Test
    public void availableButDisabledChannelsNeverWin() {
        // Availability without the user's channel switch on is not routing.
        assertEquals(AppOpsEngine.ElevatedChannel.DHIZUKU,
                resolve(false, true, true, true, true, true));
        assertEquals(AppOpsEngine.ElevatedChannel.SHIZUKU,
                resolve(false, true, false, true, true, true));
    }

    @Test
    public void noneOnlyWhenNoEnabledChannelIsAvailable() {
        assertEquals(AppOpsEngine.ElevatedChannel.NONE,
                resolve(true, false, true, false, true, false));
        assertEquals(AppOpsEngine.ElevatedChannel.NONE,
                resolve(false, false, false, false, false, false));
        assertEquals(AppOpsEngine.ElevatedChannel.NONE,
                resolve(false, true, false, true, false, true));
    }
}
