/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

/**
 * Applies client-side hysteresis and cooldown throttling so repeated high-risk
 * score events from the server do not spam the user with sound/vibration alerts.
 */
public class AlertPolicy {
    private final double threshold;
    private final int requiredConsecutiveWindows;
    private final long cooldownMs;
    private int consecutiveHighRisk = 0;
    private long lastAlertTimeMs = Long.MIN_VALUE;

    public AlertPolicy(double threshold, int requiredConsecutiveWindows, long cooldownMs) {
        this.threshold = threshold;
        this.requiredConsecutiveWindows = Math.max(1, requiredConsecutiveWindows);
        this.cooldownMs = Math.max(0L, cooldownMs);
    }

    /**
     * Returns {@code true} if the UI should raise a high-priority scam alert now.
     */
    public synchronized boolean shouldAlert(ScamEvent event, long nowMs) {
        if (event == null) {
            return false;
        }

        boolean explicitAlert = "alert".equalsIgnoreCase(event.getType());
        if (event.getRiskScore() >= threshold || explicitAlert) {
            consecutiveHighRisk++;
        } else {
            consecutiveHighRisk = 0;
            return false;
        }

        boolean cooldownElapsed = (lastAlertTimeMs == Long.MIN_VALUE) || (nowMs - lastAlertTimeMs >= cooldownMs);
        if ((explicitAlert || consecutiveHighRisk >= requiredConsecutiveWindows) && cooldownElapsed) {
            lastAlertTimeMs = nowMs;
            return true;
        }
        return false;
    }

    public synchronized void reset() {
        consecutiveHighRisk = 0;
        lastAlertTimeMs = Long.MIN_VALUE;
    }
}
