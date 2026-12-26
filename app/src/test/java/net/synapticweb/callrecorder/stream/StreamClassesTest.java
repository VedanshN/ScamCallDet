/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class StreamClassesTest {

    @Test
    public void ringBuffer_dropsOldestOnOverrun() {
        PcmRingBuffer buf = new PcmRingBuffer(4);
        buf.write(new byte[]{1, 2, 3, 4}, 0, 4);
        buf.write(new byte[]{5, 6}, 0, 2);

        byte[] out = new byte[4];
        int read = buf.read(out, 0, 4);
        assertEquals(4, read);
        assertEquals(3, out[0]);
        assertEquals(4, out[1]);
        assertEquals(5, out[2]);
        assertEquals(6, out[3]);
        assertEquals(2L, buf.getDroppedBytes());
    }

    @Test
    public void resampler_downmixesStereoAndPreservesApproximateDuration() {
        int inputRate = 44100;
        int channels = 2;
        int frames = 4410; // 100 ms
        byte[] stereo = new byte[frames * channels * 2];
        for (int i = 0; i < frames; i++) {
            short left = 1000;
            short right = 3000;
            int base = i * 4;
            stereo[base] = (byte) (left & 0xFF);
            stereo[base + 1] = (byte) ((left >> 8) & 0xFF);
            stereo[base + 2] = (byte) (right & 0xFF);
            stereo[base + 3] = (byte) ((right >> 8) & 0xFF);
        }

        byte[] mono16k = Resampler.toMonoResampledPcm16(stereo, stereo.length, inputRate, channels, 16000);
        int outFrames = mono16k.length / 2;
        assertEquals(1600, outFrames);
        short firstSample = (short) ((mono16k[1] << 8) | (mono16k[0] & 0xFF));
        assertEquals(2000, firstSample);
    }

    @Test
    public void alertPolicy_enforcesHysteresisAndCooldown() {
        AlertPolicy policy = new AlertPolicy(0.7, 2, 10000L);
        ScamEvent high = new ScamEvent("score", 0.85, "high_risk", Collections.singletonList("otp"), "", "v1", 0L);
        ScamEvent low = new ScamEvent("score", 0.1, "benign", Collections.emptyList(), "", "v1", 0L);

        assertFalse(policy.shouldAlert(high, 1000L));
        assertTrue(policy.shouldAlert(high, 2000L));
        // Cooldown blocks immediate re-alert.
        assertFalse(policy.shouldAlert(high, 5000L));
        // Allowed again after cooldown elapsed.
        assertTrue(policy.shouldAlert(high, 12500L));
        // Low risk resets streak.
        assertFalse(policy.shouldAlert(low, 25000L));
        assertFalse(policy.shouldAlert(high, 26000L));
    }
}
