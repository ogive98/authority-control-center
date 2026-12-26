package com.authority.cc.shared.crypto;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Référence de secret résolue : `file:<chemin>`, `env:<variable>` ou littéral (développement). */
public record SecretReference(String name, Kind kind, String location, String value) {

    public enum Kind {
        FILE,
        ENV,
        LITERAL
    }

    public static SecretReference resolve(String name, String raw) {
        String reference = raw == null ? "" : raw.trim();
        if (reference.startsWith("file:")) {
            String path = reference.substring("file:".length()).trim();
            if (path.isEmpty()) {
                throw new IllegalStateException("Secret " + name + " has an empty file reference");
            }
            try {
                String content = Files.readString(Path.of(path), StandardCharsets.UTF_8).trim();
                if (content.isEmpty()) {
                    throw new IllegalStateException("Secret " + name + " file reference is empty: " + path);
                }
                return new SecretReference(name, Kind.FILE, path, content);
            } catch (IOException e) {
                throw new IllegalStateException("Secret " + name + " file reference is unreadable: " + path);
            }
        }
        if (reference.startsWith("env:")) {
            String variable = reference.substring("env:".length()).trim();
            if (variable.isEmpty()) {
                throw new IllegalStateException("Secret " + name + " has an empty env reference");
            }
            String content = System.getenv(variable);
            if (content == null || content.trim().isEmpty()) {
                throw new IllegalStateException("Secret " + name + " env reference is missing: " + variable);
            }
            return new SecretReference(name, Kind.ENV, variable, content.trim());
        }
        return new SecretReference(name, Kind.LITERAL, "", reference);
    }

    public boolean opaque() {
        return kind != Kind.LITERAL;
    }

    public boolean writable() {
        return kind == Kind.FILE;
    }

    /** Empreinte SHA-256 tronquée à 16 caractères hexadécimaux, jamais la valeur. */
    public String fingerprint() {
        return fingerprint(value);
    }

    public static String fingerprint(String value) {
        return Hashing.sha256Hex(value == null ? "" : value).substring(0, 16);
    }
}
