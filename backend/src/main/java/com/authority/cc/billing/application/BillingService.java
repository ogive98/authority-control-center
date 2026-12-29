package com.authority.cc.billing.application;

import com.authority.cc.billing.domain.BillingInterval;
import com.authority.cc.billing.domain.BillingInvoice;
import com.authority.cc.billing.domain.BillingMath;
import com.authority.cc.billing.domain.BillingPayment;
import com.authority.cc.billing.domain.BillingPlan;
import com.authority.cc.billing.domain.BillingSubscription;
import com.authority.cc.billing.domain.InvoiceStatus;
import com.authority.cc.billing.domain.MultiCurrencyRules;
import com.authority.cc.billing.domain.VatRules;
import com.authority.cc.billing.infrastructure.persistence.BillingStore;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.CurrencyAmount;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.InvoiceCounts;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.InvoiceRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.MonthlyInvoicedRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.MonthlyPaidRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.OutstandingRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.PaymentTotalsRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.PlanCounts;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.RecentPaymentRow;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.RevenueInput;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.SubscriptionCounts;
import com.authority.cc.billing.infrastructure.persistence.BillingStore.SubscriptionRow;
import com.authority.cc.customers.application.CustomerService;
import com.authority.cc.customers.domain.PlatformCustomer;
import com.authority.cc.editions.application.EditionService;
import com.authority.cc.editions.domain.EditionCodes;
import com.authority.cc.identity.application.OperatorGuard;
import com.authority.cc.identity.application.StepUpService;
import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.operations.application.OperationService;
import com.authority.cc.shared.audit.AuditService;
import com.authority.cc.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Facturation commerciale autonome (DEC-014), séparée du métier ERP ; encaissements manuels uniquement. */
@Service
public class BillingService {

    private static final String OP_PLAN_CREATE = "BILLING_PLAN_CREATE";
    private static final String OP_PLAN_RETIRE = "BILLING_PLAN_RETIRE";
    private static final String OP_SUB_CREATE = "BILLING_SUBSCRIPTION_CREATE";
    private static final String OP_SUB_END = "BILLING_SUBSCRIPTION_END";
    private static final String OP_INVOICE_CREATE = "BILLING_INVOICE_CREATE";
    private static final String OP_INVOICE_ISSUE = "BILLING_INVOICE_ISSUE";
    private static final String OP_INVOICE_VOID = "BILLING_INVOICE_VOID";
    private static final String OP_PAYMENT_RECORD = "BILLING_PAYMENT_RECORD";

    private static final String REF_PLAN = "billing-plan:";
    private static final String REF_SUBSCRIPTION = "billing-subscription:";
    private static final String REF_INVOICE = "billing-invoice:";

    private static final List<String> PLAN_STATUSES = List.of("ACTIVE", "RETIRED");
    private static final List<String> SUBSCRIPTION_STATUSES = List.of("ACTIVE", "ENDED");
    private static final List<String> PAYMENT_METHODS = List.of("BANK_TRANSFER", "CASH", "CHECK", "OTHER");
    private static final int RECENT_PAYMENTS_LIMIT = 10;
    private static final int MONTHLY_WINDOW_MONTHS = 6;

    private final BillingStore store;
    private final CustomerService customers;
    private final EditionService editions;
    private final StepUpService stepUp;
    private final OperationService operations;
    private final AuditService audit;
    private final int defaultDueDays;
    private final String defaultCgvVersion;

    public BillingService(
            BillingStore store,
            CustomerService customers,
            EditionService editions,
            StepUpService stepUp,
            OperationService operations,
            AuditService audit,
            @Value("${cc.billing.default-due-days:30}") int defaultDueDays,
            @Value("${cc.billing.cgv-version:2026.1}") String defaultCgvVersion) {
        this.store = store;
        this.customers = customers;
        this.editions = editions;
        this.stepUp = stepUp;
        this.operations = operations;
        this.audit = audit;
        this.defaultDueDays = defaultDueDays;
        String normalizedCgv = VatRules.normalizeCgvVersion(defaultCgvVersion);
        if (!VatRules.isValidCgvVersion(normalizedCgv)) {
            throw new IllegalStateException("cc.billing.cgv-version is invalid");
        }
        this.defaultCgvVersion = normalizedCgv;
    }

    // ---- Synthèse ----

    public Overview overview(String rawEdition) {
        String edition = normalizeEdition(rawEdition);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        Instant now = now();
        List<RevenueRow> revenue = revenue(edition);
        PlanCounts planCounts = store.planCounts(edition);
        SubscriptionCounts subscriptionCounts = store.subscriptionCounts(edition);
        InvoiceCounts invoiceCounts = store.invoiceCounts(edition, today);
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        byStatus.put("DRAFT", invoiceCounts.draft());
        byStatus.put("ISSUED", invoiceCounts.issued());
        byStatus.put("PAID", invoiceCounts.paid());
        byStatus.put("VOID", invoiceCounts.voidCount());
        List<CurrencyBalance> balances = balances(edition, today);
        InvoiceSummary invoices = new InvoiceSummary(
                invoiceCounts.total(), byStatus, invoiceCounts.overdue(), balances);

        List<PaymentTotalsRow> totals = new ArrayList<>(
                store.paymentTotalsSince(edition, now.minus(Duration.ofDays(30))));
        totals.sort((a, b) -> a.currency().compareTo(b.currency()));
        List<CurrencyPayment> last30d = totals.stream()
                .map(t -> new CurrencyPayment(t.currency(), t.count(), t.totalMinor()))
                .toList();
        List<RecentPayment> recent = store.recentPayments(edition, RECENT_PAYMENTS_LIMIT).stream()
                .map(BillingService::toRecentPayment)
                .toList();
        PaymentSummary payments = new PaymentSummary(last30d, recent);

        return new Overview(
                now,
                edition,
                revenue,
                new PlanSummary(planCounts.total(), planCounts.active(), planCounts.retired()),
                new SubscriptionSummary(
                        subscriptionCounts.total(), subscriptionCounts.active(), subscriptionCounts.ended()),
                invoices,
                payments,
                monthly(edition, today));
    }

    private List<RevenueRow> revenue(String edition) {
        Map<String, RevenueAccumulator> byCurrency = new TreeMap<>();
        for (RevenueInput input : store.activeRevenueInputs(edition)) {
            RevenueAccumulator acc = byCurrency.computeIfAbsent(input.currency(), c -> new RevenueAccumulator());
            long mrr = BillingMath.monthlyMinor(input.unitAmountMinor(), input.quantity(), input.interval());
            acc.mrrMinor += mrr;
            acc.activeSubscriptions++;
            if (input.interval() == BillingInterval.MONTHLY) {
                acc.monthlySubscriptions++;
            } else {
                acc.yearlySubscriptions++;
            }
        }
        List<RevenueRow> rows = new ArrayList<>();
        for (Map.Entry<String, RevenueAccumulator> entry : byCurrency.entrySet()) {
            RevenueAccumulator acc = entry.getValue();
            rows.add(new RevenueRow(
                    entry.getKey(),
                    acc.mrrMinor,
                    BillingMath.annualMinor(acc.mrrMinor),
                    acc.activeSubscriptions,
                    acc.monthlySubscriptions,
                    acc.yearlySubscriptions));
        }
        return rows;
    }

    private List<CurrencyBalance> balances(String edition, LocalDate today) {
        Map<String, Long> invoiced = new TreeMap<>();
        for (CurrencyAmount row : store.invoicedByCurrency(edition)) {
            invoiced.put(row.currency(), row.amountMinor());
        }
        Map<String, Long> paid = new TreeMap<>();
        for (CurrencyAmount row : store.paidByCurrency(edition)) {
            paid.put(row.currency(), row.amountMinor());
        }
        Map<String, OutstandingRow> outstanding = new TreeMap<>();
        for (OutstandingRow row : store.outstandingByCurrency(edition, today)) {
            outstanding.put(row.currency(), row);
        }
        Set<String> currencies = new TreeSet<>();
        currencies.addAll(invoiced.keySet());
        currencies.addAll(paid.keySet());
        currencies.addAll(outstanding.keySet());
        List<CurrencyBalance> out = new ArrayList<>();
        for (String currency : currencies) {
            long invoicedMinor = invoiced.getOrDefault(currency, 0L);
            long paidMinor = paid.getOrDefault(currency, 0L);
            OutstandingRow row = outstanding.get(currency);
            long outstandingMinor = row == null ? 0L : row.outstandingMinor();
            long overdueMinor = row == null ? 0L : row.overdueMinor();
            out.add(new CurrencyBalance(
                    currency,
                    invoicedMinor,
                    paidMinor,
                    outstandingMinor,
                    overdueMinor,
                    BillingMath.collectionRatePercent(paidMinor, invoicedMinor)));
        }
        return out;
    }

    private List<MonthlyActivity> monthly(String edition, LocalDate today) {
        YearMonth current = YearMonth.from(today);
        LocalDate sinceDate = current.minusMonths(MONTHLY_WINDOW_MONTHS - 1).atDay(1);
        TreeMap<String, Map<String, long[]>> table = new TreeMap<>();
        for (MonthlyInvoicedRow row : store.monthlyInvoiced(edition, sinceDate)) {
            long[] cell = table.computeIfAbsent(row.month(), m -> new TreeMap<>())
                    .computeIfAbsent(row.currency(), c -> new long[3]);
            cell[0] += row.invoiceCount();
            cell[1] += row.invoicedMinor();
        }
        for (MonthlyPaidRow row : store.monthlyPaid(edition, sinceDate)) {
            long[] cell = table.computeIfAbsent(row.month(), m -> new TreeMap<>())
                    .computeIfAbsent(row.currency(), c -> new long[3]);
            cell[2] += row.paidMinor();
        }
        TreeSet<String> currencies = new TreeSet<>();
        table.values().forEach(map -> currencies.addAll(map.keySet()));
        if (currencies.isEmpty()) {
            return List.of();
        }
        List<MonthlyActivity> out = new ArrayList<>();
        for (int i = 0; i < MONTHLY_WINDOW_MONTHS; i++) {
            String month = current.minusMonths(MONTHLY_WINDOW_MONTHS - 1 - i).toString();
            Map<String, long[]> byCurrency = table.getOrDefault(month, Map.of());
            for (String currency : currencies) {
                long[] cell = byCurrency.getOrDefault(currency, new long[3]);
                out.add(new MonthlyActivity(month, currency, (int) cell[0], cell[1], cell[2]));
            }
        }
        return out;
    }

    // ---- Plans ----

    public PlansPage plans(String rawEdition, String rawStatus, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String status = normalizeStatus(rawStatus, PLAN_STATUSES, "Unknown plan status");
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<BillingPlan> rows = store.listPlans(
                edition,
                status,
                cursor == null ? null : cursor.at(),
                cursor == null ? null : cursor.id(),
                bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<BillingPlan> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(page.get(page.size() - 1).createdAt(), page.get(page.size() - 1).id())
                : null;
        return new PlansPage(page.stream().map(BillingService::toPlanView).toList(), next);
    }

    @Transactional
    public PlanView createPlan(
            OperatorPrincipal principal,
            String rawCode,
            String rawName,
            String rawEditionCode,
            String rawCurrency,
            String rawInterval,
            Long unitAmountMinor,
            Integer taxRateBp,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_PLAN_CREATE, REF_PLAN);
        if (replay.isPresent()) {
            return toPlanView(requirePlan(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        String code = BillingMath.normalizePlanCode(rawCode);
        if (!BillingMath.isValidPlanCode(code)) {
            throw invalid("Plan code must match [a-z][a-z0-9-]{1,39}");
        }
        if (rawName == null || rawName.isBlank() || rawName.trim().length() > 120) {
            throw invalid("Invalid plan name");
        }
        String editionCode = normalizeEdition(rawEditionCode);
        if (editionCode != null) {
            if (!EditionCodes.isValid(editionCode)) {
                throw invalid("Edition code must match [a-z][a-z0-9-]{1,29}");
            }
            editions.requireActive(editionCode);
        }
        String currency = BillingMath.normalizeCurrency(rawCurrency);
        if (!BillingMath.isValidCurrency(currency)) {
            throw invalid("Currency must be an ISO 4217 code (3 uppercase letters)");
        }
        BillingInterval interval = BillingInterval.parse(rawInterval);
        if (interval == null) {
            throw invalid("Interval must be MONTHLY or YEARLY");
        }
        if (unitAmountMinor == null
                || unitAmountMinor < 0
                || unitAmountMinor > BillingMath.MAX_UNIT_AMOUNT_MINOR) {
            throw invalid("Invalid unit amount");
        }
        int tax = taxRateBp == null ? 0 : taxRateBp;
        if (tax < 0 || tax > BillingMath.MAX_TAX_RATE_BP) {
            throw invalid("taxRateBp must be between 0 and " + BillingMath.MAX_TAX_RATE_BP);
        }
        if (store.planCodeExists(code)) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan code already exists");
        }
        Instant now = now();
        BillingPlan plan = new BillingPlan(
                UUID.randomUUID(),
                code,
                rawName.trim(),
                editionCode,
                currency,
                interval,
                unitAmountMinor,
                tax,
                "ACTIVE",
                now,
                principal.operatorId(),
                null,
                null);
        store.insertPlan(plan);
        var operation = operations.record(
                OP_PLAN_CREATE,
                "BILLING_PLAN",
                plan.id().toString(),
                principal.operatorId(),
                reason,
                "L1",
                key,
                REF_PLAN + plan.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_PLAN_CREATED",
                "BILLING_PLAN",
                plan.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "code", plan.code(),
                        "currency", plan.currency(),
                        "interval", plan.interval().name()));
        return toPlanView(plan);
    }

    @Transactional
    public PlanView retirePlan(
            OperatorPrincipal principal,
            UUID id,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_PLAN_RETIRE, REF_PLAN);
        if (replay.isPresent()) {
            return toPlanView(requirePlan(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        BillingPlan plan = requirePlan(id);
        if (!plan.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan is already retired");
        }
        Instant now = now();
        if (store.retirePlan(plan.id(), now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan is already retired");
        }
        BillingPlan retired = requirePlan(plan.id());
        var operation = operations.record(
                OP_PLAN_RETIRE,
                "BILLING_PLAN",
                retired.id().toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_PLAN + retired.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_PLAN_RETIRED",
                "BILLING_PLAN",
                retired.id().toString(),
                Map.of("operationId", operation.id().toString(), "code", retired.code()));
        return toPlanView(retired);
    }

    // ---- Abonnements ----

    public SubscriptionsPage subscriptions(
            String rawEdition, UUID customerId, String rawStatus, String rawCursor, int limit) {
        String edition = normalizeEdition(rawEdition);
        String status = normalizeStatus(rawStatus, SUBSCRIPTION_STATUSES, "Unknown subscription status");
        CursorKey cursor = parseCursor(rawCursor);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<SubscriptionRow> rows = store.listSubscriptions(
                edition,
                customerId,
                status,
                cursor == null ? null : cursor.at(),
                cursor == null ? null : cursor.id(),
                bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<SubscriptionRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(
                        page.get(page.size() - 1).subscription().createdAt(),
                        page.get(page.size() - 1).subscription().id())
                : null;
        return new SubscriptionsPage(page.stream().map(BillingService::toSubscriptionView).toList(), next);
    }

    @Transactional
    public SubscriptionView createSubscription(
            OperatorPrincipal principal,
            UUID customerId,
            UUID planId,
            Integer quantity,
            LocalDate startsOn,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SUB_CREATE, REF_SUBSCRIPTION);
        if (replay.isPresent()) {
            return toSubscriptionView(requireSubscription(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (customerId == null || planId == null) {
            throw invalid("customerId and planId are required");
        }
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > 1000) {
            throw invalid("quantity must be between 1 and 1000");
        }
        PlatformCustomer customer = customers.require(customerId);
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        BillingPlan plan = requirePlan(planId);
        if (!plan.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan is not active");
        }
        Instant now = now();
        LocalDate start = startsOn == null ? LocalDate.now(ZoneOffset.UTC) : startsOn;
        BillingSubscription subscription = new BillingSubscription(
                UUID.randomUUID(),
                customer.id(),
                plan.id(),
                plan.editionCode(),
                qty,
                "ACTIVE",
                start,
                null,
                now,
                principal.operatorId(),
                null,
                null);
        store.insertSubscription(subscription);
        SubscriptionView view = toSubscriptionView(requireSubscription(subscription.id()));
        var operation = operations.record(
                OP_SUB_CREATE,
                "BILLING_SUBSCRIPTION",
                subscription.id().toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_SUBSCRIPTION + subscription.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_SUBSCRIPTION_CREATED",
                "BILLING_SUBSCRIPTION",
                subscription.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "customerId", customer.id().toString(),
                        "planCode", plan.code(),
                        "quantity", String.valueOf(qty)));
        return view;
    }

    @Transactional
    public SubscriptionView endSubscription(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SUB_END, REF_SUBSCRIPTION);
        if (replay.isPresent()) {
            return toSubscriptionView(requireSubscription(replay.get()));
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        SubscriptionRow row = requireSubscription(id);
        if (!row.subscription().isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Subscription is already ended");
        }
        Instant now = now();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate endedOn = today.isBefore(row.subscription().startsOn())
                ? row.subscription().startsOn()
                : today;
        if (store.endSubscription(id, endedOn, now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Subscription is already ended");
        }
        SubscriptionView view = toSubscriptionView(requireSubscription(id));
        var operation = operations.record(
                OP_SUB_END,
                "BILLING_SUBSCRIPTION",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_SUBSCRIPTION + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_SUBSCRIPTION_ENDED",
                "BILLING_SUBSCRIPTION",
                id.toString(),
                Map.of("operationId", operation.id().toString(), "endedOn", endedOn.toString()));
        return view;
    }

    // ---- Factures ----

    public InvoicesPage invoices(
            String rawEdition,
            UUID customerId,
            String rawStatus,
            Boolean overdue,
            String rawCursor,
            int limit) {
        String edition = normalizeEdition(rawEdition);
        String status = normalizeInvoiceStatus(rawStatus);
        CursorKey cursor = parseCursor(rawCursor);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        int bounded = Math.max(1, Math.min(limit, 100));
        List<InvoiceRow> rows = store.listInvoices(
                edition,
                customerId,
                status,
                overdue,
                today,
                cursor == null ? null : cursor.at(),
                cursor == null ? null : cursor.id(),
                bounded + 1);
        boolean hasMore = rows.size() > bounded;
        List<InvoiceRow> page = hasMore ? rows.subList(0, bounded) : rows;
        String next = hasMore
                ? formatCursor(
                        page.get(page.size() - 1).invoice().createdAt(),
                        page.get(page.size() - 1).invoice().id())
                : null;
        return new InvoicesPage(
                page.stream().map(row -> toInvoiceView(row, null, today)).toList(), next);
    }

    public InvoiceView invoice(UUID id) {
        InvoiceRow row = requireInvoice(id);
        List<PaymentView> payments =
                store.listPayments(id).stream().map(BillingService::toPaymentView).toList();
        return toInvoiceView(row, payments, LocalDate.now(ZoneOffset.UTC));
    }

    @Transactional
    public InvoiceView createInvoice(
            OperatorPrincipal principal,
            UUID subscriptionId,
            LocalDate periodStart,
            LocalDate periodEnd,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INVOICE_CREATE, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (subscriptionId == null || periodStart == null || periodEnd == null) {
            throw invalid("subscriptionId, periodStart and periodEnd are required");
        }
        if (!periodEnd.isAfter(periodStart)) {
            throw invalid("periodEnd must be after periodStart");
        }
        SubscriptionRow row = requireSubscription(subscriptionId);
        BillingSubscription subscription = row.subscription();
        if (!"ACTIVE".equals(subscription.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Subscription is not active");
        }
        if (periodStart.isBefore(subscription.startsOn())) {
            throw invalid("Billing period starts before the subscription");
        }
        if (store.invoiceExistsForPeriod(subscription.id(), periodStart)) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice already exists for this billing period");
        }
        long subtotal = BillingMath.subtotalMinor(row.unitAmountMinor(), subscription.quantity());
        long tax = BillingMath.taxMinor(subtotal, row.taxRateBp());
        long total = Math.addExact(subtotal, tax);
        Instant now = now();
        int year = now.atZone(ZoneOffset.UTC).getYear();
        String number = store.nextInvoiceNumber(year);
        BillingInvoice invoice = new BillingInvoice(
                UUID.randomUUID(),
                number,
                subscription.id(),
                subscription.customerId(),
                subscription.editionCode(),
                row.planCode(),
                row.planName(),
                row.currency(),
                row.interval(),
                row.unitAmountMinor(),
                subscription.quantity(),
                subtotal,
                row.taxRateBp(),
                tax,
                total,
                periodStart,
                periodEnd,
                InvoiceStatus.DRAFT,
                null,
                null,
                null,
                now,
                principal.operatorId(),
                null,
                null);
        store.insertInvoice(invoice);
        InvoiceView view = invoice(invoice.id());
        var operation = operations.record(
                OP_INVOICE_CREATE,
                "BILLING_INVOICE",
                invoice.id().toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_INVOICE + invoice.id());
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_INVOICE_CREATED",
                "BILLING_INVOICE",
                invoice.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", invoice.number(),
                        "totalMinor", String.valueOf(invoice.totalMinor()),
                        "currency", invoice.currency()));
        return view;
    }

    @Transactional
    public InvoiceView issueInvoice(
            OperatorPrincipal principal,
            UUID id,
            LocalDate dueDate,
            String rawCgvVersion,
            String rawReason,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INVOICE_ISSUE, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        lockInvoice(id);
        InvoiceRow row = requireInvoice(id);
        if (row.invoice().status() != InvoiceStatus.DRAFT) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice cannot be issued from status " + row.invoice().status());
        }
        Instant now = now();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate due = dueDate == null ? today.plusDays(defaultDueDays) : dueDate;
        if (due.isBefore(today)) {
            throw invalid("dueDate must not be in the past");
        }
        String cgvVersion = resolveCgvVersion(rawCgvVersion);
        if (store.markInvoiceIssued(id, now, due, cgvVersion) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice cannot be issued from status " + row.invoice().status());
        }
        InvoiceView view = invoice(id);
        var operation = operations.record(
                OP_INVOICE_ISSUE,
                "BILLING_INVOICE",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_INVOICE + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_INVOICE_ISSUED",
                "BILLING_INVOICE",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", row.invoice().number(),
                        "dueDate", due.toString(),
                        "cgvVersion", cgvVersion));
        return view;
    }

    @Transactional
    public InvoiceView voidInvoice(
            OperatorPrincipal principal, UUID id, String rawReason, String stepUpCode, String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INVOICE_VOID, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        lockInvoice(id);
        InvoiceRow row = requireInvoice(id);
        InvoiceStatus status = row.invoice().status();
        if (status == InvoiceStatus.VOID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice is already void");
        }
        if (status == InvoiceStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Paid invoice cannot be voided");
        }
        if (row.paidMinor() > 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice with recorded payments cannot be voided");
        }
        if (row.creditedMinor() > 0) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice with issued credit notes cannot be voided");
        }
        Instant now = now();
        if (store.markInvoiceVoid(id, now, reason) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice cannot be voided");
        }
        InvoiceView view = invoice(id);
        var operation = operations.record(
                OP_INVOICE_VOID,
                "BILLING_INVOICE",
                id.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_INVOICE + id);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_INVOICE_VOIDED",
                "BILLING_INVOICE",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", row.invoice().number(),
                        "previousStatus", status.name()));
        return view;
    }

    // ---- Encaissements ----

    @Transactional
    public InvoiceView recordPayment(
            OperatorPrincipal principal,
            UUID invoiceId,
            Long amountMinor,
            String rawMethod,
            String rawReference,
            LocalDate receivedOn,
            String rawNote,
            String rawReason,
            String rawCurrency,
            String stepUpCode,
            String idempotencyKey) {
        OperatorGuard.requireWrite(principal);
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_PAYMENT_RECORD, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        stepUp.requireValid(principal.operatorId(), stepUpCode);
        String reason = requireReason(rawReason);
        if (amountMinor == null || amountMinor <= 0) {
            throw invalid("amountMinor must be greater than zero");
        }
        String method = rawMethod == null ? "" : rawMethod.trim().toUpperCase(Locale.ROOT);
        if (!PAYMENT_METHODS.contains(method)) {
            throw invalid("Payment method must be one of " + String.join(", ", PAYMENT_METHODS));
        }
        String reference = trimToNull(rawReference);
        if (reference != null && reference.length() > 120) {
            throw invalid("Payment reference is too long");
        }
        String note = trimToNull(rawNote);
        if (note != null && note.length() > 300) {
            throw invalid("Payment note is too long");
        }
        String paymentCurrency = null;
        if (rawCurrency != null && !rawCurrency.isBlank()) {
            paymentCurrency = BillingMath.normalizeCurrency(rawCurrency);
            if (!BillingMath.isValidCurrency(paymentCurrency)) {
                throw invalid("Payment currency is invalid");
            }
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate received = receivedOn == null ? today : receivedOn;
        if (received.isAfter(today)) {
            throw invalid("receivedOn must not be in the future");
        }
        lockInvoice(invoiceId);
        InvoiceRow row = requireInvoice(invoiceId);
        BillingInvoice invoice = row.invoice();
        if (invoice.status() == InvoiceStatus.DRAFT) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice must be issued before payment");
        }
        if (invoice.status() == InvoiceStatus.VOID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice is void");
        }
        if (invoice.status() == InvoiceStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice is already paid");
        }
        if (paymentCurrency != null) {
            try {
                MultiCurrencyRules.requireSameCurrency(invoice.currency(), paymentCurrency, "Payment");
            } catch (IllegalArgumentException e) {
                throw invalid(e.getMessage());
            }
        }
        long balance = invoice.balanceMinor(row.paidMinor(), row.creditedMinor());
        if (amountMinor > balance) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CC.CONFLICT",
                    "Payment exceeds invoice balance (" + balance + " " + invoice.currency() + ")");
        }
        Instant now = now();
        UUID paymentId = UUID.randomUUID();
        BillingPayment payment = new BillingPayment(
                paymentId,
                invoiceId,
                amountMinor,
                invoice.currency(),
                method,
                reference,
                received,
                note,
                now,
                principal.operatorId());
        store.insertPayment(payment);
        long paid = store.paidMinor(invoiceId);
        boolean fullyPaid = paid >= invoice.totalMinor() - row.creditedMinor();
        if (fullyPaid) {
            if (store.markInvoicePaid(invoiceId, now) != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice could not be marked paid");
            }
        }
        InvoiceView view = invoice(invoiceId);
        var operation = operations.record(
                OP_PAYMENT_RECORD,
                "BILLING_INVOICE",
                invoiceId.toString(),
                principal.operatorId(),
                reason,
                "L2",
                key,
                REF_INVOICE + invoiceId);
        audit.append(
                "OPERATOR",
                principal.operatorId().toString(),
                "BILLING_PAYMENT_RECORDED",
                "BILLING_INVOICE",
                invoiceId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "paymentId", paymentId.toString(),
                        "number", invoice.number(),
                        "amountMinor", String.valueOf(amountMinor),
                        "currency", invoice.currency(),
                        "method", method,
                        "fullyPaid", String.valueOf(fullyPaid)));
        return view;
    }

    // ---- Provisioning automatique (portail / webhooks) ----

    public PlanView plan(UUID id) {
        return toPlanView(requirePlan(id));
    }

    @Transactional
    public SubscriptionView provisionSubscription(
            UUID actorId,
            String actorType,
            UUID customerId,
            UUID planId,
            int qty,
            LocalDate startsOn,
            String rawReason,
            String idempotencyKey) {
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_SUB_CREATE, REF_SUBSCRIPTION);
        if (replay.isPresent()) {
            return toSubscriptionView(requireSubscription(replay.get()));
        }
        String reason = requireReason(rawReason);
        if (customerId == null || planId == null) {
            throw invalid("customerId and planId are required");
        }
        if (qty < 1 || qty > 1000) {
            throw invalid("quantity must be between 1 and 1000");
        }
        PlatformCustomer customer = customers.require(customerId);
        if (!"ACTIVE".equals(customer.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Customer is not active");
        }
        BillingPlan plan = requirePlan(planId);
        if (!plan.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Plan is not active");
        }
        Instant now = now();
        LocalDate start = startsOn == null ? LocalDate.now(ZoneOffset.UTC) : startsOn;
        BillingSubscription subscription = new BillingSubscription(
                UUID.randomUUID(),
                customer.id(),
                plan.id(),
                plan.editionCode(),
                qty,
                "ACTIVE",
                start,
                null,
                now,
                actorId,
                null,
                null);
        store.insertSubscription(subscription);
        SubscriptionView view = toSubscriptionView(requireSubscription(subscription.id()));
        var operation = operations.record(
                OP_SUB_CREATE,
                "BILLING_SUBSCRIPTION",
                subscription.id().toString(),
                actorId,
                reason,
                "L2",
                key,
                REF_SUBSCRIPTION + subscription.id());
        audit.append(
                actorType,
                actorId.toString(),
                "BILLING_SUBSCRIPTION_CREATED",
                "BILLING_SUBSCRIPTION",
                subscription.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "customerId", customer.id().toString(),
                        "planCode", plan.code(),
                        "quantity", String.valueOf(qty),
                        "source", "PORTAL"));
        return view;
    }

    @Transactional
    public InvoiceView provisionInvoice(
            UUID actorId,
            String actorType,
            UUID subscriptionId,
            LocalDate periodStart,
            LocalDate periodEnd,
            String rawReason,
            String idempotencyKey) {
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INVOICE_CREATE, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        String reason = requireReason(rawReason);
        if (subscriptionId == null || periodStart == null || periodEnd == null || !periodEnd.isAfter(periodStart)) {
            throw invalid("subscriptionId, periodStart and periodEnd are required");
        }
        SubscriptionRow row = requireSubscription(subscriptionId);
        BillingSubscription subscription = row.subscription();
        if (!"ACTIVE".equals(subscription.status())) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Subscription is not active");
        }
        if (periodStart.isBefore(subscription.startsOn())) {
            throw invalid("Billing period starts before the subscription");
        }
        if (store.invoiceExistsForPeriod(subscription.id(), periodStart)) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice already exists for this billing period");
        }
        long subtotal = BillingMath.subtotalMinor(row.unitAmountMinor(), subscription.quantity());
        long tax = BillingMath.taxMinor(subtotal, row.taxRateBp());
        long total = Math.addExact(subtotal, tax);
        Instant now = now();
        int year = now.atZone(ZoneOffset.UTC).getYear();
        String number = store.nextInvoiceNumber(year);
        BillingInvoice invoice = new BillingInvoice(
                UUID.randomUUID(),
                number,
                subscription.id(),
                subscription.customerId(),
                subscription.editionCode(),
                row.planCode(),
                row.planName(),
                row.currency(),
                row.interval(),
                row.unitAmountMinor(),
                subscription.quantity(),
                subtotal,
                row.taxRateBp(),
                tax,
                total,
                periodStart,
                periodEnd,
                InvoiceStatus.DRAFT,
                null,
                null,
                null,
                now,
                actorId,
                null,
                null);
        store.insertInvoice(invoice);
        InvoiceView view = invoice(invoice.id());
        var operation = operations.record(
                OP_INVOICE_CREATE,
                "BILLING_INVOICE",
                invoice.id().toString(),
                actorId,
                reason,
                "L2",
                key,
                REF_INVOICE + invoice.id());
        audit.append(
                actorType,
                actorId.toString(),
                "BILLING_INVOICE_CREATED",
                "BILLING_INVOICE",
                invoice.id().toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", invoice.number(),
                        "totalMinor", String.valueOf(invoice.totalMinor()),
                        "currency", invoice.currency(),
                        "source", "PORTAL"));
        return view;
    }

    @Transactional
    public InvoiceView provisionIssueInvoice(
            UUID actorId,
            String actorType,
            UUID id,
            LocalDate dueDate,
            String rawReason,
            String idempotencyKey) {
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_INVOICE_ISSUE, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        String reason = requireReason(rawReason);
        lockInvoice(id);
        InvoiceRow row = requireInvoice(id);
        if (row.invoice().status() != InvoiceStatus.DRAFT) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice cannot be issued from status " + row.invoice().status());
        }
        Instant now = now();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate due = dueDate == null ? today.plusDays(defaultDueDays) : dueDate;
        if (due.isBefore(today)) {
            throw invalid("dueDate must not be in the past");
        }
        if (store.markInvoiceIssued(id, now, due, defaultCgvVersion) != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice cannot be issued from status " + row.invoice().status());
        }
        InvoiceView view = invoice(id);
        var operation = operations.record(
                OP_INVOICE_ISSUE,
                "BILLING_INVOICE",
                id.toString(),
                actorId,
                reason,
                "L2",
                key,
                REF_INVOICE + id);
        audit.append(
                actorType,
                actorId.toString(),
                "BILLING_INVOICE_ISSUED",
                "BILLING_INVOICE",
                id.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "number", row.invoice().number(),
                        "dueDate", due.toString(),
                        "cgvVersion", defaultCgvVersion,
                        "source", "PORTAL"));
        return view;
    }

    @Transactional
    public InvoiceView provisionRecordPayment(
            UUID actorId,
            String actorType,
            UUID invoiceId,
            long amountMinor,
            String method,
            String rawReference,
            LocalDate receivedOn,
            String rawNote,
            String rawReason,
            String idempotencyKey) {
        String key = requireIdempotencyKey(idempotencyKey);
        Optional<UUID> replay = replayId(key, OP_PAYMENT_RECORD, REF_INVOICE);
        if (replay.isPresent()) {
            return invoice(replay.get());
        }
        String reason = requireReason(rawReason);
        if (amountMinor <= 0) {
            throw invalid("amountMinor must be greater than zero");
        }
        if (!"CARD".equals(method) && !"BANK_TRANSFER".equals(method)) {
            throw invalid("Payment method must be CARD or BANK_TRANSFER");
        }
        String reference = trimToNull(rawReference);
        if (reference != null && reference.length() > 120) {
            throw invalid("Payment reference is too long");
        }
        String note = trimToNull(rawNote);
        if (note != null && note.length() > 300) {
            throw invalid("Payment note is too long");
        }
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate received = receivedOn == null ? today : receivedOn;
        if (received.isAfter(today)) {
            throw invalid("receivedOn must not be in the future");
        }
        lockInvoice(invoiceId);
        InvoiceRow row = requireInvoice(invoiceId);
        BillingInvoice invoice = row.invoice();
        if (invoice.status() == InvoiceStatus.DRAFT) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice must be issued before payment");
        }
        if (invoice.status() == InvoiceStatus.VOID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice is void");
        }
        if (invoice.status() == InvoiceStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice is already paid");
        }
        long balance = invoice.balanceMinor(row.paidMinor(), row.creditedMinor());
        if (amountMinor > balance) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "CC.CONFLICT",
                    "Payment exceeds invoice balance (" + balance + " " + invoice.currency() + ")");
        }
        Instant now = now();
        UUID paymentId = UUID.randomUUID();
        BillingPayment payment = new BillingPayment(
                paymentId,
                invoiceId,
                amountMinor,
                invoice.currency(),
                method,
                reference,
                received,
                note,
                now,
                actorId);
        store.insertPayment(payment);
        long paid = store.paidMinor(invoiceId);
        boolean fullyPaid = paid >= invoice.totalMinor() - row.creditedMinor();
        if (fullyPaid) {
            if (store.markInvoicePaid(invoiceId, now) != 1) {
                throw new ApiException(HttpStatus.CONFLICT, "CC.CONFLICT", "Invoice could not be marked paid");
            }
        }
        InvoiceView view = invoice(invoiceId);
        var operation = operations.record(
                OP_PAYMENT_RECORD,
                "BILLING_INVOICE",
                invoiceId.toString(),
                actorId,
                reason,
                "L2",
                key,
                REF_INVOICE + invoiceId);
        audit.append(
                actorType,
                actorId.toString(),
                "BILLING_PAYMENT_RECORDED",
                "BILLING_INVOICE",
                invoiceId.toString(),
                Map.of(
                        "operationId", operation.id().toString(),
                        "paymentId", paymentId.toString(),
                        "number", invoice.number(),
                        "amountMinor", String.valueOf(amountMinor),
                        "currency", invoice.currency(),
                        "method", method,
                        "fullyPaid", String.valueOf(fullyPaid),
                        "source", "PORTAL"));
        return view;
    }

    // ---- Chargement et mapping ----

    private BillingPlan requirePlan(UUID id) {
        return store.findPlanById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Plan not found"));
    }

    private SubscriptionRow requireSubscription(UUID id) {
        return store.findSubscriptionById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Subscription not found"));
    }

    private InvoiceRow requireInvoice(UUID id) {
        return store.findInvoiceRowById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found"));
    }

    private void lockInvoice(UUID id) {
        if (store.lockInvoice(id).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CC.NOT_FOUND", "Invoice not found");
        }
    }

    private static PlanView toPlanView(BillingPlan plan) {
        return new PlanView(
                plan.id(),
                plan.code(),
                plan.name(),
                plan.editionCode(),
                plan.currency(),
                plan.interval().name(),
                plan.unitAmountMinor(),
                plan.taxRateBp(),
                plan.status(),
                plan.createdAt(),
                plan.createdBy(),
                plan.retiredAt(),
                plan.retiredReason());
    }

    private static SubscriptionView toSubscriptionView(SubscriptionRow row) {
        BillingSubscription s = row.subscription();
        return new SubscriptionView(
                s.id(),
                s.customerId(),
                row.customerName(),
                s.planId(),
                row.planCode(),
                row.planName(),
                s.editionCode(),
                s.quantity(),
                s.status(),
                s.startsOn(),
                s.endsOn(),
                s.createdAt(),
                s.createdBy(),
                s.endedAt(),
                s.endedReason(),
                row.currency(),
                row.interval().name(),
                row.unitAmountMinor(),
                row.taxRateBp(),
                BillingMath.monthlyMinor(row.unitAmountMinor(), s.quantity(), row.interval()));
    }

    private static InvoiceView toInvoiceView(InvoiceRow row, List<PaymentView> payments, LocalDate today) {
        BillingInvoice i = row.invoice();
        return new InvoiceView(
                i.id(),
                i.number(),
                i.subscriptionId(),
                i.customerId(),
                row.customerName(),
                i.editionCode(),
                i.planCode(),
                i.planName(),
                i.currency(),
                i.interval().name(),
                i.unitAmountMinor(),
                i.quantity(),
                i.subtotalMinor(),
                i.taxRateBp(),
                i.taxMinor(),
                i.totalMinor(),
                row.paidMinor(),
                row.creditedMinor(),
                i.balanceMinor(row.paidMinor(), row.creditedMinor()),
                i.periodStart(),
                i.periodEnd(),
                i.status().name(),
                i.dueDate(),
                i.issuedAt(),
                i.paidAt(),
                i.createdAt(),
                i.createdBy(),
                i.voidedAt(),
                i.voidedReason(),
                row.cgvVersion(),
                VatRules.vatMention(i.taxRateBp(), i.taxMinor(), i.currency()),
                i.overdueOn(today, row.paidMinor(), row.creditedMinor()),
                payments);
    }

    private static PaymentView toPaymentView(BillingPayment p) {
        return new PaymentView(
                p.id(),
                p.invoiceId(),
                p.amountMinor(),
                p.currency(),
                p.method(),
                p.reference(),
                p.receivedOn(),
                p.note(),
                p.recordedAt(),
                p.recordedBy());
    }

    private static RecentPayment toRecentPayment(RecentPaymentRow row) {
        return new RecentPayment(
                row.id(),
                row.invoiceId(),
                row.invoiceNumber(),
                row.customerName(),
                row.amountMinor(),
                row.currency(),
                row.method(),
                row.receivedOn(),
                row.recordedAt());
    }

    // ---- Validation et idempotence ----

    private static String normalizeEdition(String raw) {
        return raw == null || raw.isBlank() ? null : EditionCodes.normalize(raw);
    }

    private static String normalizeStatus(String raw, List<String> allowed, String message) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String status = raw.trim().toUpperCase(Locale.ROOT);
        if (!allowed.contains(status)) {
            throw invalid(message);
        }
        return status;
    }

    private static String normalizeInvoiceStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        InvoiceStatus status = InvoiceStatus.parse(raw);
        if (status == null) {
            throw invalid("Unknown invoice status");
        }
        return status.name();
    }

    private String resolveCgvVersion(String raw) {
        String candidate = raw == null ? defaultCgvVersion : raw;
        try {
            return VatRules.requireCgvVersion(candidate);
        } catch (IllegalArgumentException e) {
            throw invalid(e.getMessage());
        }
    }

    private static String requireReason(String raw) {
        String reason = raw == null ? "" : raw.trim();
        if (reason.length() < 8 || reason.length() > 500) {
            throw invalid("reason must contain 8 to 500 characters");
        }
        return reason;
    }

    private static String trimToNull(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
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

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    // ---- Curseur composite ----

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

    private record CursorKey(Instant at, UUID id) {}

    private static final class RevenueAccumulator {
        private long mrrMinor;
        private int activeSubscriptions;
        private int monthlySubscriptions;
        private int yearlySubscriptions;
    }

    // ---- Contrats de vue ----

    public record PlansPage(List<PlanView> items, String nextCursor) {}

    public record SubscriptionsPage(List<SubscriptionView> items, String nextCursor) {}

    public record InvoicesPage(List<InvoiceView> items, String nextCursor) {}

    public record PlanView(
            UUID id,
            String code,
            String name,
            String editionCode,
            String currency,
            String interval,
            long unitAmountMinor,
            int taxRateBp,
            String status,
            Instant createdAt,
            UUID createdBy,
            Instant retiredAt,
            String retiredReason) {}

    public record SubscriptionView(
            UUID id,
            UUID customerId,
            String customerName,
            UUID planId,
            String planCode,
            String planName,
            String editionCode,
            int quantity,
            String status,
            LocalDate startsOn,
            LocalDate endsOn,
            Instant createdAt,
            UUID createdBy,
            Instant endedAt,
            String endedReason,
            String currency,
            String interval,
            long unitAmountMinor,
            int taxRateBp,
            long monthlyRecurringMinor) {}

    public record PaymentView(
            UUID id,
            UUID invoiceId,
            long amountMinor,
            String currency,
            String method,
            String reference,
            LocalDate receivedOn,
            String note,
            Instant recordedAt,
            UUID recordedBy) {}

    public record InvoiceView(
            UUID id,
            String number,
            UUID subscriptionId,
            UUID customerId,
            String customerName,
            String editionCode,
            String planCode,
            String planName,
            String currency,
            String interval,
            long unitAmountMinor,
            int quantity,
            long subtotalMinor,
            int taxRateBp,
            long taxMinor,
            long totalMinor,
            long paidMinor,
            long creditedMinor,
            long balanceMinor,
            LocalDate periodStart,
            LocalDate periodEnd,
            String status,
            LocalDate dueDate,
            Instant issuedAt,
            Instant paidAt,
            Instant createdAt,
            UUID createdBy,
            Instant voidedAt,
            String voidedReason,
            String cgvVersion,
            String vatMention,
            boolean overdue,
            List<PaymentView> payments) {}

    public record RevenueRow(
            String currency,
            long mrrMinor,
            long arrMinor,
            int activeSubscriptions,
            int monthlySubscriptions,
            int yearlySubscriptions) {}

    public record PlanSummary(int total, int active, int retired) {}

    public record SubscriptionSummary(int total, int active, int ended) {}

    public record CurrencyBalance(
            String currency,
            long invoicedMinor,
            long paidMinor,
            long outstandingMinor,
            long overdueMinor,
            Double collectionRatePercent) {}

    public record InvoiceSummary(
            int total, Map<String, Integer> byStatus, int overdue, List<CurrencyBalance> balances) {}

    public record CurrencyPayment(String currency, int count, long totalMinor) {}

    public record RecentPayment(
            UUID id,
            UUID invoiceId,
            String invoiceNumber,
            String customerName,
            long amountMinor,
            String currency,
            String method,
            LocalDate receivedOn,
            Instant recordedAt) {}

    public record PaymentSummary(List<CurrencyPayment> last30d, List<RecentPayment> recent) {}

    public record MonthlyActivity(String month, String currency, int invoiceCount, long invoicedMinor, long paidMinor) {}

    public record Overview(
            Instant generatedAt,
            String edition,
            List<RevenueRow> revenue,
            PlanSummary plans,
            SubscriptionSummary subscriptions,
            InvoiceSummary invoices,
            PaymentSummary payments,
            List<MonthlyActivity> monthly) {}
}
