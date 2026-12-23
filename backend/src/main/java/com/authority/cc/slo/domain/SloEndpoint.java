package com.authority.cc.slo.domain;

import java.util.Locale;

public enum SloEndpoint {
    HEALTH("health", "GET", "/control/v1/health"),
    LOGIN("login", "POST", "/control/v1/operator/auth/login"),
    HEARTBEAT("heartbeat", "POST", "/control/v1/installations/heartbeat"),
    LICENSE("license", "GET", "/control/v1/installations/current/license");

    private final String key;
    private final String method;
    private final String path;

    SloEndpoint(String key, String method, String path) {
        this.key = key;
        this.method = method;
        this.path = path;
    }

    public String key() {
        return key;
    }

    public String method() {
        return method;
    }

    public String path() {
        return path;
    }

    public static SloEndpoint match(String httpMethod, String requestPath) {
        for (SloEndpoint endpoint : values()) {
            if (endpoint.method.equalsIgnoreCase(httpMethod) && endpoint.path.equals(requestPath)) {
                return endpoint;
            }
        }
        return null;
    }

    public static SloEndpoint fromKey(String key) {
        String normalized = key == null ? "" : key.toLowerCase(Locale.ROOT);
        for (SloEndpoint endpoint : values()) {
            if (endpoint.key.equals(normalized)) {
                return endpoint;
            }
        }
        throw new IllegalArgumentException("Unknown SLO endpoint: " + key);
    }
}
