package com.authority.cc.support.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Règles pures du support : priorités, SLA dérivés, cycle de vie des tickets, consentements, articles (CC-ADR-019). */
public final class SupportCodes {

    public static final List<String> CATEGORIES = List.of("INCIDENT", "REQUEST", "QUESTION", "CHANGE");
    public static final List<String> PRIORITIES = List.of("P1", "P2", "P3", "P4");
    public static final List<String> STATUSES = List.of("OPEN", "IN_PROGRESS", "WAITING_CUSTOMER", "RESOLVED", "CLOSED");
    public static final List<String> OPEN_STATUSES = List.of("OPEN", "IN_PROGRESS", "WAITING_CUSTOMER");
    public static final List<String> INCIDENT_PRIORITIES = List.of("P1", "P2");
    public static final List<String> CONSENT_SCOPES = List.of("TELEMETRY", "REGISTRY", "ALL");
    public static final List<String> CONSENT_STATUSES = List.of("ACTIVE", "REVOKED");
    public static final List<String> INTERVENTION_KINDS = List.of("REMOTE_SESSION", "ON_SITE", "GUIDANCE", "CONFIGURATION");
    public static final List<String> INTERVENTION_STATUSES = List.of("PLANNED", "COMPLETED", "CANCELLED");
    public static final List<String> ARTICLE_AUDIENCES = List.of("INTERNAL", "CUSTOMER");
    public static final List<String> ARTICLE_STATUSES = List.of("DRAFT", "PUBLISHED", "WITHDRAWN");
    public static final List<String> REMOTE_VIEW_KINDS = List.of("TELEMETRY", "REGISTRY", "COMMANDS", "LICENSE");
    public static final List<String> REMOTE_SESSION_STATUSES = List.of("ACTIVE", "ENDED", "REVOKED", "EXPIRED");

    public static final Pattern SLUG = Pattern.compile("^[a-z][a-z0-9-]{1,59}$");
    public static final Pattern TICKET_NUMBER = Pattern.compile("^SUP-[0-9]{4}-[0-9]{6}$");

    /** Durées SLA par priorité : [réponse, résolution]. */
    private static final Map<String, Duration> RESPONSE_SLA = Map.of(
            "P1", Duration.ofHours(1),
            "P2", Duration.ofHours(4),
            "P3", Duration.ofHours(8),
            "P4", Duration.ofHours(24));
    private static final Map<String, Duration> RESOLUTION_SLA = Map.of(
            "P1", Duration.ofHours(8),
            "P2", Duration.ofHours(24),
            "P3", Duration.ofHours(72),
            "P4", Duration.ofHours(120));

    private static final Map<String, List<String>> TRANSITIONS = Map.of(
            "OPEN", List.of("IN_PROGRESS", "WAITING_CUSTOMER", "RESOLVED"),
            "IN_PROGRESS", List.of("WAITING_CUSTOMER", "RESOLVED"),
            "WAITING_CUSTOMER", List.of("IN_PROGRESS", "RESOLVED"),
            "RESOLVED", List.of("CLOSED", "IN_PROGRESS"),
            "CLOSED", List.of());

    public static final Duration MAX_CONSENT_WINDOW = Duration.ofDays(7);

    private SupportCodes() {}

    public static Duration responseSla(String priority) {
        Duration duration = RESPONSE_SLA.get(priority);
        if (duration == null) {
            throw new IllegalArgumentException("Unknown priority");
        }
        return duration;
    }

    public static Duration resolutionSla(String priority) {
        Duration duration = RESOLUTION_SLA.get(priority);
        if (duration == null) {
            throw new IllegalArgumentException("Unknown priority");
        }
        return duration;
    }

    public static SlaDue slaDue(String priority, Instant createdAt) {
        return new SlaDue(
                createdAt.plus(responseSla(priority)),
                createdAt.plus(resolutionSla(priority)));
    }

    /** Réponse : MET si la première réponse précède l'échéance, BREACHED sinon ; PENDING ou OVERDUE en attente. */
    public static String responseState(Instant firstResponseAt, Instant responseDueAt, Instant now) {
        if (firstResponseAt != null) {
            return firstResponseAt.isAfter(responseDueAt) ? "BREACHED" : "MET";
        }
        return now.isAfter(responseDueAt) ? "OVERDUE" : "PENDING";
    }

    /** Résolution : MET si résolue avant l'échéance, BREACHED sinon ; PENDING ou OVERDUE en attente. */
    public static String resolutionState(Instant resolvedAt, Instant resolutionDueAt, Instant now) {
        if (resolvedAt != null) {
            return resolvedAt.isAfter(resolutionDueAt) ? "BREACHED" : "MET";
        }
        return now.isAfter(resolutionDueAt) ? "OVERDUE" : "PENDING";
    }

    /** État SLA global dérivé : BREACHED > OVERDUE > CLOSED > MET > ON_TRACK. */
    public static String overallSlaState(String status, String responseState, String resolutionState) {
        if ("BREACHED".equals(responseState) || "BREACHED".equals(resolutionState)) {
            return "BREACHED";
        }
        if ("OVERDUE".equals(responseState) || "OVERDUE".equals(resolutionState)) {
            return "OVERDUE";
        }
        if ("CLOSED".equals(status)) {
            return "CLOSED";
        }
        if ("RESOLVED".equals(status) && "MET".equals(resolutionState) && "MET".equals(responseState)) {
            return "MET";
        }
        return "ON_TRACK";
    }

    public static boolean canTransition(String from, String to) {
        List<String> allowed = TRANSITIONS.get(from);
        return allowed != null && allowed.contains(to);
    }

    public static boolean isValidSlug(String slug) {
        return slug != null && SLUG.matcher(slug).matches();
    }

    public static boolean isValidTicketNumber(String number) {
        return number != null && TICKET_NUMBER.matcher(number).matches();
    }

    public static String formatTicketNumber(int year, int sequence) {
        return "SUP-" + String.format("%04d-%06d", year, sequence);
    }

    public static boolean isValidScore(Integer score) {
        return score != null && score >= 1 && score <= 5;
    }

    public static boolean isValidConsentWindow(Instant from, Instant until) {
        return from != null && until != null && until.isAfter(from)
                && !until.isAfter(from.plus(MAX_CONSENT_WINDOW));
    }

    public record SlaDue(Instant responseDueAt, Instant resolutionDueAt) {}
}
