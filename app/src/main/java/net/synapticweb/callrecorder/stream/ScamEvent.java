/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Represents a structured event pushed from the server over the WebSocket stream.
 */
public class ScamEvent {
    private final String type;
    private final double riskScore;
    private final String label;
    private final List<String> indicators;
    private final String text;
    private final String modelVersion;
    private final long timestampMs;

    public ScamEvent(String type, double riskScore, String label, List<String> indicators,
                     String text, String modelVersion, long timestampMs) {
        this.type = type != null ? type : "unknown";
        this.riskScore = riskScore;
        this.label = label != null ? label : "unknown";
        this.indicators = indicators != null
                ? Collections.unmodifiableList(new ArrayList<>(indicators))
                : Collections.emptyList();
        this.text = text != null ? text : "";
        this.modelVersion = modelVersion != null ? modelVersion : "";
        this.timestampMs = timestampMs;
    }

    public static ScamEvent fromJson(String json) throws JSONException {
        JSONObject obj = new JSONObject(json);
        String type = obj.optString("type", "score");
        double riskScore = obj.optDouble("risk_score", 0.0);
        String label = obj.optString("label", "unknown");
        String text = obj.optString("text", "");
        String modelVersion = obj.optString("model_version", "");
        long tsMs = obj.optLong("ts_ms", System.currentTimeMillis());

        List<String> indicators = new ArrayList<>();
        JSONArray arr = obj.optJSONArray("indicators");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                indicators.add(arr.optString(i, ""));
            }
        }
        return new ScamEvent(type, riskScore, label, indicators, text, modelVersion, tsMs);
    }

    public String getType() {
        return type;
    }

    public double getRiskScore() {
        return riskScore;
    }

    public String getLabel() {
        return label;
    }

    public List<String> getIndicators() {
        return indicators;
    }

    public String getText() {
        return text;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public long getTimestampMs() {
        return timestampMs;
    }
}
