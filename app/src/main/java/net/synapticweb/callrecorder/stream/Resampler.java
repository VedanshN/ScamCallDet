/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

/**
 * Converts 16-bit little-endian PCM audio (mono or stereo) at an arbitrary input sample rate
 * to 16 kHz mono 16-bit little-endian PCM for server-side faster-whisper transcription.
 */
public final class Resampler {
    public static final int TARGET_SAMPLE_RATE = 16000;

    private Resampler() {
    }

    /**
     * Downmixes stereo/mono int16 LE PCM and resamples to {@code targetSampleRate} mono int16 LE PCM.
     */
    public static byte[] toMonoResampledPcm16(byte[] pcmBytes, int length,
                                              int inputSampleRate, int channels,
                                              int targetSampleRate) {
        if (pcmBytes == null || length <= 0 || channels <= 0 || inputSampleRate <= 0 || targetSampleRate <= 0) {
            return new byte[0];
        }

        int bytesPerFrame = 2 * channels;
        int frameCount = length / bytesPerFrame;
        if (frameCount == 0) {
            return new byte[0];
        }

        // Step 1: Decode and downmix to mono samples in [-32768, 32767].
        short[] mono = new short[frameCount];
        for (int i = 0; i < frameCount; i++) {
            int base = i * bytesPerFrame;
            int sum = 0;
            for (int c = 0; c < channels; c++) {
                int lo = pcmBytes[base + c * 2] & 0xFF;
                int hi = pcmBytes[base + c * 2 + 1];
                short sample = (short) ((hi << 8) | lo);
                sum += sample;
            }
            mono[i] = (short) (sum / channels);
        }

        if (inputSampleRate == targetSampleRate) {
            return shortsToLittleEndianBytes(mono);
        }

        // Step 2: Linear interpolation resampling.
        int outFrames = (int) Math.max(1, Math.round((double) frameCount * targetSampleRate / inputSampleRate));
        short[] resampled = new short[outFrames];
        double ratio = (double) (frameCount - 1) / Math.max(1, outFrames - 1);

        for (int i = 0; i < outFrames; i++) {
            double srcPos = (outFrames == 1) ? 0.0 : i * ratio;
            int idx = (int) Math.floor(srcPos);
            double frac = srcPos - idx;
            short s0 = mono[Math.min(idx, frameCount - 1)];
            short s1 = mono[Math.min(idx + 1, frameCount - 1)];
            double interpolated = s0 + (s1 - s0) * frac;
            int clamped = (int) Math.round(interpolated);
            if (clamped > Short.MAX_VALUE) {
                clamped = Short.MAX_VALUE;
            } else if (clamped < Short.MIN_VALUE) {
                clamped = Short.MIN_VALUE;
            }
            resampled[i] = (short) clamped;
        }

        return shortsToLittleEndianBytes(resampled);
    }

    private static byte[] shortsToLittleEndianBytes(short[] samples) {
        byte[] out = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            short s = samples[i];
            out[i * 2] = (byte) (s & 0xFF);
            out[i * 2 + 1] = (byte) ((s >> 8) & 0xFF);
        }
        return out;
    }
}
