package com.authority.cc.billing.application;

import com.authority.cc.billing.domain.AccountingExportCsv;
import com.authority.cc.billing.domain.BillingCreditNote;
import com.authority.cc.billing.domain.BillingInvoice;
import com.authority.cc.billing.domain.BillingReminder;
import com.authority.cc.billing.domain.CreditNoteRules;
import com.authority.cc.billing.domain.DunningRules;
import com.authority.cc.billing.domain.InvoiceStatus;
import com.authority.cc.billing.domain.MultiCurrencyRules;
import com.authority.cc.billing.infrastructure.persistence.BillingStore;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.AccountingEntryRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.CreditNoteRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.InvoiceRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.ReminderRow;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Facturation avancée (L27, CC-ADR-037) : avoirs, relances, export comptable. */
@Service
public class BillingAdvancedService {

    private static final String OP_CREDIT_NOTE_ISSUE = "BILLING_CREDIT_NOTE_ISSUE";
    private static final String OP_REMINDER_SEND = "BILLING_REMINDER_SEND";
    private static final String REF_CREDIT_NOTE = "billing-credit-note:";
    private static final String REF_REMINDER = "billing-reminder:";

    private static final Comparator<AccountingEntryRow> EXPORT_ORDER = Comparator
            .comparing(AccountingEntryRow::currency)
            .thenComparing(AccountingEntryRow::entryDate)
            .thenComparingInt(row -> AccountingExportCsv.typeOrder(row.type()))
            .thenComparing(AccountingEntryRow::number)
            .thenComparing(AccountingEntryRow::invoiceNumber);

    private final BillingStore store;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final int maxExportRows;
    private final List<Integer> dunningDays;
    private final int dunningBatchSize;

    public BillingAdvancedService(
            BillingStore store,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            @Value("${cc.billing.accounting-export.max-rows:10000}") int maxExportRows,
            @Value("${cc.billing.dunning.days:7,14,30}") String rawDunningDays,
            @Value("${cc.billing.dunning.batch-size:500}") int dunningBatchSize) {
        this.store = store;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.maxExportRows = Math.max(1, maxExportRows);
        this.dunningDays = DunningRules.parseDays(rawDunningDays);
        this.dunningBatchSize = Math.max(1, dunningBatchSize);
    }

    // ---- Avoirs ----

    @Transactional
    public CreditNoteView issueCreditNote(
            OperatorPrincipal principal,
            UUID invoiceId,
            Long subtotalMinor,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_CREDIT_NOTE_ISSUE, REF_CREDIT_NOTE);
        if (replay.isPresent()) {
            return creditNote(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (subtotalMinor == null || subtotalMinor <= 0) {
            throw invalid("subtotalMinor must be greater than zero");
        }
        lockInvoice(invoiceId);
        InvoiceRow row = requireInvoice(invoiceId);
        BillingInvoice invoice = row.invoice();
        if (!CreditNoteRules.canIssue(invoice.status())) {
            throw conflict("Credit note cannot be issued for invoice status " + invoice.status());
        }
        long remaining = CreditNoteRules.remainingMinor(invoice.totalMinor(), row.paidMinor(), row.creditedMinor());
        if (remaining <= 0) {
            throw conflict("Invoice has no remaining balance");
        }
        CreditNoteRules.CreditAmounts amounts;
        try {
            amounts = CreditNoteRules.compute(subtotalMinor, invoice.taxRateBp(), remaining);
        } catch (IllegalArgumentException e) {
            throw conflict("Credit note exceeds remaining invoice balance (" + remaining + " " + invoice.currency() + ")");
        }
        Instant now = now();
        int year = now.atZone(ZoneOffset.UTC).getYear();
        String number = store.nextCreditNoteNumber(year);
        BillingCreditNote note = new BillingCreditNote(
                UUID.randomUUID(),
                number,
                invoiceId,
                invoice.customerId(),
                invoice.editionCode(),
                invoice.currency(),
                amounts.subtotalMinor(),
                amounts.taxRateBp(),
                amounts.taxMinor(),
                amounts.totalMinor(),
                reason,
                now,
                principal.operatorId());
        store.insertCreditNote(note);
        CreditNoteView view = creditNote(note.id());
        var operation = operations.record(
                OP_CREDIT_NOTE_ISSUE,
                "BILLING_INVOICE",
                invoiceId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_CREDIT_NOTE + note.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "CREDIT_NOTE_ISSUED",
                "BILLING_CREDIT_NOTE",
                note.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "invoiceId", invoiceId.toString(),
                        "invoiceNumber", invoice.number(),
                        "number", number,
                        "subtotalMinor", String.valueOf(note.subtotalMinor()),
                        "taxMinor", String.valueOf(note.taxMinor()),
                        "totalMinor", String.valueOf(note.totalMinor()),
                        "currency", note.currency()));
        return view;
    }

    public CreditNotesPage creditNotes(
            String rawEdition, UUID invoiceId, UUID customerId, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<CreditNoteRow> rows = store.listCreditNotes(
                edition,
                invoiceId,
                customerId,
                cursor == null ? null : cursor.at(),
                cursor == null ? null : cursor.id(),
                bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<CreditNoteRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(
                        page.get(page.size() - 1).creditNote().issuedAt(),
                        page.get(page.size() - 1).creditNote().id())
                : null;
        return new CreditNotesPage(page.stream().map(BillingAdvancedService::toCreditNoteView).toList(), next);
    }

    public CreditNoteView creditNote(UUID id) {
        CreditNoteRow row = store.findCreditNoteById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Credit note not found"));
        return toCreditNoteView(row);
    }

    // ---- Relances ----

    @Transactional
    public ReminderView sendReminder(
            OperatorPrincipal principal,
            UUID invoiceId,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_REMINDER_SEND, REF_REMINDER);
        if (replay.isPresent()) {
            return reminder(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        lockInvoice(invoiceId);
        InvoiceRow row = requireInvoice(invoiceId);
        BillingInvoice invoice = row.invoice();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (!DunningRules.eligible(invoice.status(), invoice.dueDate(), row.balanceMinor(), today)) {
            throw conflict("Invoice is not eligible for dunning");
        }
        int existingMax = store.maxReminderLevel(invoiceId);
        int level = DunningRules.nextManualLevel(existingMax);
        if (level == 0) {
            throw conflict("Maximum reminder level already reached");
        }
        Instant now = now();
        UUID reminderId = UUID.randomUUID();
        BillingReminder reminder = new BillingReminder(
                reminderId, invoiceId, level, "MANUAL", reason, now, principal.operatorId());
        if (store.insertReminder(reminder) != 1) {
            throw conflict("Reminder level already exists");
        }
        ReminderView view = reminder(reminderId);
        long overdueDays = DunningRules.daysOverdue(today, invoice.dueDate());
        var operation = operations.record(
                OP_REMINDER_SEND,
                "BILLING_INVOICE",
                invoiceId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_REMINDER + reminderId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "INVOICE_REMINDER_SENT",
                "BILLING_INVOICE",
                invoiceId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "reminderId", reminderId.toString(),
                        "number", invoice.number(),
                        "level", String.valueOf(level),
                        "trigger", "MANUAL",
                        "overdueDays", String.valueOf(overdueDays)));
        return view;
    }

    public List<ReminderView> reminders(UUID invoiceId) {
        if (store.findInvoiceRowById(invoiceId).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found");
        }
        return store.listReminders(invoiceId).stream().map(BillingAdvancedService::toReminderView).toList();
    }

    public ReminderView reminder(UUID id) {
        ReminderRow row = store.findReminderById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Reminder not found"));
        return toReminderView(row);
    }

    @Transactional
    public int runDunningSchedule() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<InvoiceRow> candidates = store.listDunningCandidates(today, dunningBatchSize);
        int created = 0;
        for (InvoiceRow candidate : candidates) {
            UUID invoiceId = candidate.invoice().id();
            if (store.lockInvoice(invoiceId).isEmpty()) {
                continue;
            }
            InvoiceRow row = store.findInvoiceRowById(invoiceId).orElse(null);
            if (row == null) {
                continue;
            }
            BillingInvoice invoice = row.invoice();
            if (!DunningRules.eligible(invoice.status(), invoice.dueDate(), row.balanceMinor(), today)) {
                continue;
            }
            long overdueDays = DunningRules.daysOverdue(today, invoice.dueDate());
            List<Integer> dueLevels = DunningRules.dueLevels(overdueDays, dunningDays);
            if (dueLevels.isEmpty()) {
                continue;
            }
            int maxLevel = store.maxReminderLevel(invoiceId);
            for (int level : dueLevels) {
                if (level <= maxLevel) {
                    continue;
                }
                Instant now = now();
                UUID reminderId = UUID.randomUUID();
                String reason = "Relance automatique niveau " + level + " (J+" + overdueDays + ")";
                BillingReminder reminder = new BillingReminder(
                        reminderId, invoiceId, level, "AUTOMATIC", reason, now, null);
                int inserted = store.insertReminder(reminder);
                maxLevel = level;
                if (inserted != 1) {
                    continue;
                }
                created++;
                audit.append(
                        "SYSTEM",
                        "dunning-scheduler",
                        "INVOICE_REMINDER_SENT",
                        "BILLING_INVOICE",
                        invoiceId.toString(),
                        Map.of(
                                "reminderId", reminderId.toString(),
                                "number", invoice.number(),
                                "level", String.valueOf(level),
                                "trigger", "AUTOMATIC",
                                "overdueDays", String.valueOf(overdueDays)));
            }
        }
        return created;
    }

    // ---- Export comptable ----

    public ExportedAccounting exportAccounting(
            OperatorPrincipal principal, LocalDate from, LocalDate to, String rawCurrency) {
        OperatorGuard.requireRead(principal);
        try {
            MultiCurrencyRules.validateExportRange(from, to);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        String currency;
        try {
            currency = MultiCurrencyRules.normalizeOptionalCurrency(rawCurrency);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
        int limit = maxExportRows;
        int fetch = limit + 1;
        List<AccountingEntryRow> merged = new ArrayList<>();
        merged.addAll(store.listInvoiceEntriesForExport(from, to, currency, fetch));
        merged.addAll(store.listCreditNoteEntriesForExport(from, to, currency, fetch));
        merged.addAll(store.listPaymentEntriesForExport(from, to, currency, fetch));
        merged.sort(EXPORT_ORDER);
        boolean truncated = merged.size() > limit;
        List<AccountingEntryRow> kept = truncated ? merged.subList(0, limit) : merged;
        String csv = AccountingExportCsv.render(kept.stream()
                .map(row -> new AccountingExportCsv.Row(
                        row.entryDate(),
                        row.type(),
                        row.number(),
                        row.invoiceNumber(),
                        row.customerName(),
                        row.currency(),
                        row.subtotalMinor(),
                        row.taxRateBp(),
                        row.taxMinor(),
                        row.totalMinor(),
                        row.reference()))
                .toList());
        String sha256 = sha256Hex(csv);
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("from", from.toString());
        metadata.put("to", to.toString());
        metadata.put("currency", currency == null ? "" : currency);
        metadata.put("rowCount", String.valueOf(kept.size()));
        metadata.put("truncated", String.valueOf(truncated));
        metadata.put("sha256", sha256);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "ACCOUNTING_EXPORT_GENERATED",
                "BILLING",
                "accounting-export",
                metadata);
        return new ExportedAccounting(csv, kept.size(), truncated, sha256);
    }

    // ---- Mapping ----

    private static CreditNoteView toCreditNoteView(CreditNoteRow row) {
        BillingCreditNote n = row.creditNote();
        return new CreditNoteView(
                n.id(),
                n.number(),
                n.invoiceId(),
                row.invoiceNumber(),
                n.customerId(),
                row.customerName(),
                n.editionCode(),
                n.currency(),
                n.subtotalMinor(),
                n.taxRateBp(),
                n.taxMinor(),
                n.totalMinor(),
                n.reason(),
                n.issuedAt(),
                n.issuedBy());
    }

    private static ReminderView toReminderView(ReminderRow row) {
        BillingReminder r = row.reminder();
        return new ReminderView(
                r.id(),
                r.invoiceId(),
                row.invoiceNumber(),
                r.level(),
                r.triggerType(),
                r.reason(),
                r.createdAt(),
                r.createdBy());
    }

    // ---- Validation et idempotence ----

    private InvoiceRow requireInvoice(UUID id) {
        return store.findInvoiceRowById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found"));
    }

    private void lockInvoice(UUID id) {
        if (store.lockInvoice(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found");
        }
    }

    private static String normalizeEdition(String raw) {
        return raw == null || raw.isBlank() ? null : com.authority.cc.editions.domain.EditionCodes.normalize(raw);
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static String requireIdempotencyKey(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, "CC.IDEMPOTENCY_REQUIRED", "Idempotency-Key header is required");
        }
        String key = raw.trim();
        if (key.length() > 200) {
            throw invalid("Idempotency-Key is too long");
        }
        return key;
    }

    private Optional<UUID> replayId(String key, String expectedType, String refPrefix) {
        var existing = operations.findByIdempotencyKey(key);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        if (!expectedType.equals(existing.get().operationType())) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotency key already used for another operation");
        }
        String reference = existing.get().resultReference();
        if (reference == null || !reference.startsWith(refPrefix)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
        try {
            return Optional.of(UUID.fromString(reference.substring(refPrefix.length())));
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Idempotent operation result is unavailable");
        }
    }

    private static ApiException invalid(String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CC.VALIDATION_FAILED", detail);
    }

    private static ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", detail);
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private static String formatCursor(Instant at, UUID id) {
        return at + "|" + id;
    }

    private static CursorKey parseCursor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String cursor = raw.trim();
        int sep = cursor.lastIndexOf('|');
        if (sep <= 0 || sep == cursor.length() - 1) {
            throw invalid("Invalid cursor");
        }
        try {
            return new CursorKey(Instant.parse(cursor.substring(0, sep)), UUID.fromString(cursor.substring(sep + 1)));
        } catch (RuntimeException e) {
            throw invalid("Invalid cursor");
        }
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record CursorKey(Instant at, UUID id) {}

    public record CreditNotesPage(List<CreditNoteView> items, String nextCursor) {}

    public record CreditNoteView(
            UUID id,
            String number,
            UUID invoiceId,
            String invoiceNumber,
            UUID customerId,
            String customerName,
            String editionCode,
            String currency,
            long subtotalMinor,
            int taxRateBp,
            long taxMinor,
            long totalMinor,
            String reason,
            Instant issuedAt,
            UUID issuedBy) {}

    public record ReminderView(
            UUID id,
            UUID invoiceId,
            String invoiceNumber,
            int level,
            String trigger,
            String reason,
            Instant createdAt,
            UUID createdBy) {}

    public record ExportedAccounting(String csv, int rowCount, boolean truncated, String sha256) {}
}
