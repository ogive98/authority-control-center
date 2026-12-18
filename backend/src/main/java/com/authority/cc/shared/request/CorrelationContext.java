package com.authority.cc.shared.request;

public final class CorrelationContext {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private CorrelationContext() {}

    public static void set(String id) {
        CURRENT.set(id);
    }

    public static String currentId() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
