package com.authority.cc.shared.web;

import java.time.Instant;

public final class Cursors {

    private Cursors() {}

    public static Instant parse(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(cursor);
        } catch (java.time.format.DateTimeParseException e) {
            throw new com.authority.cc.shared.error.ApiException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", "Invalid cursor");
        }
    }

    public static String format(Instant value) {
        return value.toString();
    }
}
