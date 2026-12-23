package com.authority.cc.slo.domain;

import java.time.Duration;

public enum SloWindow {
    HOUR("1h", Duration.ofHours(1), Duration.ofMinutes(1)),
    DAY("24h", Duration.ofHours(24), Duration.ofMinutes(10)),
    WEEK("7d", Duration.ofDays(7), Duration.ofHours(1)),
    MONTH("28d", Duration.ofDays(28), Duration.ofHours(6));

    private final String key;
    private final Duration duration;
    private final Duration step;

    SloWindow(String key, Duration duration, Duration step) {
        this.key = key;
        this.duration = duration;
        this.step = step;
    }

    public String key() {
        return key;
    }

    public Duration duration() {
        return duration;
    }

    public Duration step() {
        return step;
    }

    public long stepSeconds() {
        return step.toSeconds();
    }

    public int hours() {
        return (int) duration.toHours();
    }

    public static SloWindow parse(String value) {
        if (value != null) {
            for (SloWindow window : values()) {
                if (window.key.equals(value)) {
                    return window;
                }
            }
        }
        throw new IllegalArgumentException("Unsupported window");
    }
}
