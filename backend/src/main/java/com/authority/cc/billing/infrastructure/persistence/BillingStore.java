package com.authority.cc.billing.infrastructure.persistence;

import com.authority.cc.billing.domain.BillingCreditNote;
import com.authority.cc.billing.domain.BillingInterval;
import com.authority.cc.billing.domain.BillingInvoice;
import com.authority.cc.billing.domain.BillingReminder;
import com.authority.cc.billing.domain.BillingPayment;
import com.authority.cc.billing.domain.BillingPlan;
import com.authority.cc.billing.domain.BillingSubscription;
import com.authority.cc.billing.domain.InvoiceStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BillingStore {

    private static final String PLAN_COLUMNS =
            "id, code, name, edition_code, currency, interval, unit_amount_minor, tax_rate_bp,"
                    + " status, created_at, created_by, retired_at, retired_reason";

    private static final String SUB_COLUMNS =
            "s.id, s.customer_id, s.plan_id, s.edition_code, s.quantity, s.status, s.starts_on, s.ends_on,"
                    + " s.created_at, s.created_by, s.ended_at, s.ended_reason";
    private static final String SUB_JOINS =
            " join cc_platform_customer c on c.id = s.customer_id"
                    + " join cc_billing_plan p on p.id = s.plan_id";

    private static final String INVOICE_COLUMNS =
            "i.id, i.number, i.subscription_id, i.customer_id, i.edition_code, i.plan_code, i.plan_name,"
                    + " i.currency, i.interval, i.unit_amount_minor, i.quantity, i.subtotal_minor,"
                    + " i.tax_rate_bp, i.tax_minor, i.total_minor, i.period_start, i.period_end, i.status,"
                    + " i.due_date, i.issued_at, i.paid_at, i.created_at, i.created_by, i.voided_at,"
                    + " i.voided_reason, i.cgv_version, c.name as customer_name,"
                    + " coalesce(p.paid, 0)::bigint as paid_minor,"
                    + " coalesce(cn.credited, 0)::bigint as credited_minor";
    private static final String INVOICE_JOINS =
            " join cc_platform_customer c on c.id = i.customer_id"
                    + " left join (select invoice_id, sum(amount_minor) as paid"
                    + " from cc_billing_payment group by invoice_id) p on p.invoice_id = i.id"
                    + " left join (select invoice_id, sum(total_minor) as credited"
                    + " from cc_billing_credit_note group by invoice_id) cn on cn.invoice_id = i.id";

    private static final String PLAN_EDITION_FILTER = " and (edition_code = ? or edition_code is null)";
    private static final String SUB_EDITION_FILTER = " and (s.edition_code = ? or s.edition_code is null)";
    private static final String INV_EDITION_FILTER = " and (i.edition_code = ? or i.edition_code is null)";

    private final JdbcClient jdbc;

    public BillingStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- Plans ----

    public void insertPlan(BillingPlan plan) {
        jdbc.sql("""
                insert into cc_billing_plan
                  (id, code, name, edition_code, currency, interval, unit_amount_minor, tax_rate_bp,
                   status, created_at, created_by, retired_at, retired_reason)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        plan.id(),
                        plan.code(),
                        plan.name(),
                        plan.editionCode(),
                        plan.currency(),
                        plan.interval().name(),
                        plan.unitAmountMinor(),
                        plan.taxRateBp(),
                        plan.status(),
                        Timestamp.from(plan.createdAt()),
                        plan.createdBy(),
                        plan.retiredAt() == null ? null : Timestamp.from(plan.retiredAt()),
                        plan.retiredReason())
                .update();
    }

    public Optional<BillingPlan> findPlanById(UUID id) {
        return jdbc.sql("select " + PLAN_COLUMNS + " from cc_billing_plan where id = ?")
                .param(id)
                .query((rs, rowNum) -> mapPlan(rs))
                .optional();
    }

    public boolean planCodeExists(String code) {
        return jdbc.sql("select count(*)::int from cc_billing_plan where code = ?")
                .param(code)
                .query(Integer.class)
                .single() > 0;
    }

    public int retirePlan(UUID id, Instant at, String reason) {
        return jdbc.sql("""
                update cc_billing_plan set status = 'RETIRED', retired_at = ?, retired_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(Timestamp.from(at), reason, id)
                .update();
    }

    public List<BillingPlan> listPlans(
            String editionCode, String status, Instant cursorAt, UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("select " + PLAN_COLUMNS + " from cc_billing_plan where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(PLAN_EDITION_FILTER);
            params.add(editionCode);
        }
        if (status != null) {
            sql.append(" and status = ?");
            params.add(status);
        }
        if (cursorAt != null && cursorId != null) {
            sql.append(" and (created_at < ? or (created_at = ? and id < ?))");
            params.add(Timestamp.from(cursorAt));
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by created_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapPlan(rs))
                .list();
    }

    private static BillingPlan mapPlan(ResultSet rs) throws SQLException {
        return new BillingPlan(
                rs.getObject("id", UUID.class),
                rs.getString("code"),
                rs.getString("name"),
                rs.getString("edition_code"),
                rs.getString("currency").trim(),
                BillingInterval.valueOf(rs.getString("interval")),
                rs.getLong("unit_amount_minor"),
                rs.getInt("tax_rate_bp"),
                rs.getString("status"),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("created_by", UUID.class),
                instant(rs.getTimestamp("retired_at")),
                rs.getString("retired_reason"));
    }

    // ---- Subscriptions ----

    public void insertSubscription(BillingSubscription subscription) {
        jdbc.sql("""
                insert into cc_billing_subscription
                  (id, customer_id, plan_id, edition_code, quantity, status, starts_on, ends_on,
                   created_at, created_by, ended_at, ended_reason)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        subscription.id(),
                        subscription.customerId(),
                        subscription.planId(),
                        subscription.editionCode(),
                        subscription.quantity(),
                        subscription.status(),
                        subscription.startsOn(),
                        subscription.endsOn(),
                        Timestamp.from(subscription.createdAt()),
                        subscription.createdBy(),
                        subscription.endedAt() == null ? null : Timestamp.from(subscription.endedAt()),
                        subscription.endedReason())
                .update();
    }

    public Optional<SubscriptionRow> findSubscriptionById(UUID id) {
        return jdbc.sql("select " + SUB_COLUMNS
                        + ", c.name as customer_name, p.code as plan_code, p.name as plan_name,"
                        + " p.currency, p.interval, p.unit_amount_minor, p.tax_rate_bp"
                        + " from cc_billing_subscription s"
                        + SUB_JOINS
                        + " where s.id = ?")
                .param(id)
                .query((rs, rowNum) -> mapSubscriptionRow(rs))
                .optional();
    }

    public int endSubscription(UUID id, LocalDate endedOn, Instant endedAt, String reason) {
        return jdbc.sql("""
                update cc_billing_subscription
                set status = 'ENDED', ends_on = ?, ended_at = ?, ended_reason = ?
                where id = ? and status = 'ACTIVE'
                """)
                .params(endedOn, Timestamp.from(endedAt), reason, id)
                .update();
    }

    public List<SubscriptionRow> listSubscriptions(
            String editionCode,
            UUID customerId,
            String status,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + SUB_COLUMNS
                + ", c.name as customer_name, p.code as plan_code, p.name as plan_name,"
                + " p.currency, p.interval, p.unit_amount_minor, p.tax_rate_bp"
                + " from cc_billing_subscription s"
                + SUB_JOINS
                + " where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(SUB_EDITION_FILTER);
            params.add(editionCode);
        }
        if (customerId != null) {
            sql.append(" and s.customer_id = ?");
            params.add(customerId);
        }
        if (status != null) {
            sql.append(" and s.status = ?");
            params.add(status);
        }
        if (cursorAt != null && cursorId != null) {
            sql.append(" and (s.created_at < ? or (s.created_at = ? and s.id < ?))");
            params.add(Timestamp.from(cursorAt));
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by s.created_at desc, s.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapSubscriptionRow(rs))
                .list();
    }

    private static SubscriptionRow mapSubscriptionRow(ResultSet rs) throws SQLException {
        BillingSubscription subscription = new BillingSubscription(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("plan_id", UUID.class),
                rs.getString("edition_code"),
                rs.getInt("quantity"),
                rs.getString("status"),
                rs.getObject("starts_on", LocalDate.class),
                rs.getObject("ends_on", LocalDate.class),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("created_by", UUID.class),
                instant(rs.getTimestamp("ended_at")),
                rs.getString("ended_reason"));
        return new SubscriptionRow(
                subscription,
                rs.getString("customer_name"),
                rs.getString("plan_code"),
                rs.getString("plan_name"),
                rs.getString("currency").trim(),
                BillingInterval.valueOf(rs.getString("interval")),
                rs.getLong("unit_amount_minor"),
                rs.getInt("tax_rate_bp"));
    }

    // ---- Aggregats de synthèse ----

    public List<RevenueInput> activeRevenueInputs(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select p.currency, p.interval, p.unit_amount_minor, s.quantity
                from cc_billing_subscription s
                join cc_billing_plan p on p.id = s.plan_id
                where s.status = 'ACTIVE'
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(SUB_EDITION_FILTER);
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new RevenueInput(
                        rs.getString("currency").trim(),
                        BillingInterval.valueOf(rs.getString("interval")),
                        rs.getLong("unit_amount_minor"),
                        rs.getInt("quantity")))
                .list();
    }

    public PlanCounts planCounts(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select count(*)::int as total,
                       count(*) filter (where status = 'ACTIVE')::int as active,
                       count(*) filter (where status = 'RETIRED')::int as retired
                from cc_billing_plan where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(PLAN_EDITION_FILTER);
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new PlanCounts(
                        rs.getInt("total"), rs.getInt("active"), rs.getInt("retired")))
                .single();
    }

    public SubscriptionCounts subscriptionCounts(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select count(*)::int as total,
                       count(*) filter (where s.status = 'ACTIVE')::int as active,
                       count(*) filter (where s.status = 'ENDED')::int as ended
                from cc_billing_subscription s where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(SUB_EDITION_FILTER);
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new SubscriptionCounts(
                        rs.getInt("total"), rs.getInt("active"), rs.getInt("ended")))
                .single();
    }

    public InvoiceCounts invoiceCounts(String editionCode, LocalDate today) {
        StringBuilder sql = new StringBuilder("""
                select count(*)::int as total,
                       count(*) filter (where i.status = 'DRAFT')::int as draft,
                       count(*) filter (where i.status = 'ISSUED')::int as issued,
                       count(*) filter (where i.status = 'PAID')::int as paid,
                       count(*) filter (where i.status = 'VOID')::int as void_count,
                       count(*) filter (where i.status = 'ISSUED' and i.due_date < ?
                                          and i.total_minor > coalesce(p.paid, 0) + coalesce(cn.credited, 0))::int as overdue
                from cc_billing_invoice i
                """);
        List<Object> params = new ArrayList<>();
        sql.append(INVOICE_JOINS);
        sql.append(" where 1 = 1");
        params.add(today);
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new InvoiceCounts(
                        rs.getInt("total"),
                        rs.getInt("draft"),
                        rs.getInt("issued"),
                        rs.getInt("paid"),
                        rs.getInt("void_count"),
                        rs.getInt("overdue")))
                .single();
    }

    public List<CurrencyAmount> invoicedByCurrency(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select i.currency,
                       sum(i.total_minor - coalesce(cn.credited, 0))::bigint as amount
                from cc_billing_invoice i
                left join (select invoice_id, sum(total_minor) as credited
                           from cc_billing_credit_note group by invoice_id) cn on cn.invoice_id = i.id
                where i.status in ('ISSUED', 'PAID')
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by i.currency");
        return currencyAmounts(sql.toString(), params);
    }

    public List<CurrencyAmount> paidByCurrency(String editionCode) {
        StringBuilder sql = new StringBuilder("""
                select i.currency, coalesce(sum(p.amount_minor), 0)::bigint as amount
                from cc_billing_invoice i
                join cc_billing_payment p on p.invoice_id = i.id
                where i.status in ('ISSUED', 'PAID')
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by i.currency");
        return currencyAmounts(sql.toString(), params);
    }

    public List<OutstandingRow> outstandingByCurrency(String editionCode, LocalDate today) {
        StringBuilder sql = new StringBuilder("""
                select i.currency,
                       sum(i.total_minor - coalesce(p.paid, 0) - coalesce(cn.credited, 0))::bigint as outstanding,
                       coalesce(sum(case when i.due_date < ?
                                         then i.total_minor - coalesce(p.paid, 0) - coalesce(cn.credited, 0)
                                         else 0 end), 0)::bigint as overdue
                from cc_billing_invoice i
                left join (select invoice_id, sum(amount_minor) as paid
                           from cc_billing_payment group by invoice_id) p on p.invoice_id = i.id
                left join (select invoice_id, sum(total_minor) as credited
                           from cc_billing_credit_note group by invoice_id) cn on cn.invoice_id = i.id
                where i.status = 'ISSUED'
                """);
        List<Object> params = new ArrayList<>();
        params.add(today);
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by i.currency");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new OutstandingRow(
                        rs.getString("currency").trim(),
                        rs.getLong("outstanding"),
                        rs.getLong("overdue")))
                .list();
    }

    private List<CurrencyAmount> currencyAmounts(String sql, List<Object> params) {
        return jdbc.sql(sql)
                .params(params)
                .query((rs, rowNum) -> new CurrencyAmount(
                        rs.getString("currency").trim(), rs.getLong("amount")))
                .list();
    }

    public List<PaymentTotalsRow> paymentTotalsSince(String editionCode, Instant since) {
        StringBuilder sql = new StringBuilder("""
                select p.currency, count(*)::int as payment_count, sum(p.amount_minor)::bigint as total
                from cc_billing_payment p
                join cc_billing_invoice i on i.id = p.invoice_id
                where p.recorded_at >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(since));
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by p.currency");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new PaymentTotalsRow(
                        rs.getString("currency").trim(), rs.getInt("payment_count"), rs.getLong("total")))
                .list();
    }

    public List<RecentPaymentRow> recentPayments(String editionCode, int limit) {
        StringBuilder sql = new StringBuilder("""
                select p.id, p.invoice_id, i.number as invoice_number, c.name as customer_name,
                       p.amount_minor, p.currency, p.method, p.received_on, p.recorded_at
                from cc_billing_payment p
                join cc_billing_invoice i on i.id = p.invoice_id
                join cc_platform_customer c on c.id = i.customer_id
                where 1 = 1
                """);
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" order by p.recorded_at desc, p.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new RecentPaymentRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("invoice_id", UUID.class),
                        rs.getString("invoice_number"),
                        rs.getString("customer_name"),
                        rs.getLong("amount_minor"),
                        rs.getString("currency").trim(),
                        rs.getString("method"),
                        rs.getObject("received_on", LocalDate.class),
                        instant(rs.getTimestamp("recorded_at"))))
                .list();
    }

    public List<MonthlyInvoicedRow> monthlyInvoiced(String editionCode, LocalDate sinceDate) {
        StringBuilder sql = new StringBuilder("""
                select to_char(i.issued_at at time zone 'UTC', 'YYYY-MM') as month, i.currency,
                       count(*)::int as invoice_count,
                       sum(i.total_minor - coalesce(cn.credited, 0))::bigint as invoiced
                from cc_billing_invoice i
                left join (select invoice_id, sum(total_minor) as credited
                           from cc_billing_credit_note group by invoice_id) cn on cn.invoice_id = i.id
                where i.status in ('ISSUED', 'PAID') and i.issued_at >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(Timestamp.from(sinceDate.atStartOfDay(java.time.ZoneOffset.UTC).toInstant()));
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by 1, 2 order by 1, 2");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new MonthlyInvoicedRow(
                        rs.getString("month"),
                        rs.getString("currency").trim(),
                        rs.getInt("invoice_count"),
                        rs.getLong("invoiced")))
                .list();
    }

    public List<MonthlyPaidRow> monthlyPaid(String editionCode, LocalDate sinceDate) {
        StringBuilder sql = new StringBuilder("""
                select to_char(p.received_on, 'YYYY-MM') as month, p.currency,
                       sum(p.amount_minor)::bigint as paid
                from cc_billing_payment p
                join cc_billing_invoice i on i.id = p.invoice_id
                where p.received_on >= ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(sinceDate);
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        sql.append(" group by 1, 2 order by 1, 2");
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> new MonthlyPaidRow(
                        rs.getString("month"), rs.getString("currency").trim(), rs.getLong("paid")))
                .list();
    }

    // ---- Invoices ----

    public String nextInvoiceNumber(int year) {
        jdbc.sql("select pg_advisory_xact_lock(hashtext('cc_billing_invoice_number'))")
                .query()
                .listOfRows();
        String prefix = "INV-" + year + "-";
        int max = jdbc.sql("""
                select coalesce(max(right(number, 6)::int), 0) from cc_billing_invoice where number like ?
                """)
                .param(prefix + "%")
                .query((rs, rowNum) -> rs.getInt(1))
                .single();
        return prefix + String.format("%06d", max + 1);
    }

    public boolean invoiceExistsForPeriod(UUID subscriptionId, LocalDate periodStart) {
        return jdbc.sql("""
                select count(*)::int from cc_billing_invoice
                where subscription_id = ? and period_start = ? and status <> 'VOID'
                """)
                .params(subscriptionId, periodStart)
                .query(Integer.class)
                .single() > 0;
    }

    public void insertInvoice(BillingInvoice invoice) {
        jdbc.sql("""
                insert into cc_billing_invoice
                  (id, number, subscription_id, customer_id, edition_code, plan_code, plan_name, currency,
                   interval, unit_amount_minor, quantity, subtotal_minor, tax_rate_bp, tax_minor, total_minor,
                   period_start, period_end, status, due_date, issued_at, paid_at, created_at, created_by,
                   voided_at, voided_reason)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        invoice.id(),
                        invoice.number(),
                        invoice.subscriptionId(),
                        invoice.customerId(),
                        invoice.editionCode(),
                        invoice.planCode(),
                        invoice.planName(),
                        invoice.currency(),
                        invoice.interval().name(),
                        invoice.unitAmountMinor(),
                        invoice.quantity(),
                        invoice.subtotalMinor(),
                        invoice.taxRateBp(),
                        invoice.taxMinor(),
                        invoice.totalMinor(),
                        invoice.periodStart(),
                        invoice.periodEnd(),
                        invoice.status().name(),
                        invoice.dueDate(),
                        invoice.issuedAt() == null ? null : Timestamp.from(invoice.issuedAt()),
                        invoice.paidAt() == null ? null : Timestamp.from(invoice.paidAt()),
                        Timestamp.from(invoice.createdAt()),
                        invoice.createdBy(),
                        invoice.voidedAt() == null ? null : Timestamp.from(invoice.voidedAt()),
                        invoice.voidedReason())
                .update();
    }

    public Optional<InvoiceRow> findInvoiceRowById(UUID id) {
        return jdbc.sql("select " + INVOICE_COLUMNS + " from cc_billing_invoice i" + INVOICE_JOINS
                        + " where i.id = ?")
                .param(id)
                .query((rs, rowNum) -> mapInvoiceRow(rs))
                .optional();
    }

    public List<InvoiceRow> listInvoices(
            String editionCode,
            UUID customerId,
            String status,
            Boolean overdue,
            LocalDate today,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + INVOICE_COLUMNS
                + " from cc_billing_invoice i"
                + INVOICE_JOINS
                + " where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(INV_EDITION_FILTER);
            params.add(editionCode);
        }
        if (customerId != null) {
            sql.append(" and i.customer_id = ?");
            params.add(customerId);
        }
        if (status != null) {
            sql.append(" and i.status = ?");
            params.add(status);
        }
        if (Boolean.TRUE.equals(overdue)) {
            sql.append("""
                     and i.status = 'ISSUED' and i.due_date < ?
                     and i.total_minor > coalesce(p.paid, 0) + coalesce(cn.credited, 0)
                    """);
            params.add(today);
        } else if (Boolean.FALSE.equals(overdue)) {
            sql.append("""
                     and not (i.status = 'ISSUED' and i.due_date is not null and i.due_date < ?
                              and i.total_minor > coalesce(p.paid, 0) + coalesce(cn.credited, 0))
                    """);
            params.add(today);
        }
        if (cursorAt != null && cursorId != null) {
            sql.append(" and (i.created_at < ? or (i.created_at = ? and i.id < ?))");
            params.add(Timestamp.from(cursorAt));
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by i.created_at desc, i.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapInvoiceRow(rs))
                .list();
    }

    public Optional<UUID> lockInvoice(UUID id) {
        return jdbc.sql("select id from cc_billing_invoice where id = ? for update")
                .param(id)
                .query((rs, rowNum) -> rs.getObject("id", UUID.class))
                .optional();
    }

    public int markInvoiceIssued(UUID id, Instant issuedAt, LocalDate dueDate, String cgvVersion) {
        return jdbc.sql("""
                update cc_billing_invoice set status = 'ISSUED', issued_at = ?, due_date = ?, cgv_version = ?
                where id = ? and status = 'DRAFT'
                """)
                .params(Timestamp.from(issuedAt), dueDate, cgvVersion, id)
                .update();
    }

    public int markInvoiceVoid(UUID id, Instant voidedAt, String reason) {
        return jdbc.sql("""
                update cc_billing_invoice set status = 'VOID', voided_at = ?, voided_reason = ?
                where id = ? and status in ('DRAFT', 'ISSUED')
                """)
                .params(Timestamp.from(voidedAt), reason, id)
                .update();
    }

    public int markInvoicePaid(UUID id, Instant paidAt) {
        return jdbc.sql("""
                update cc_billing_invoice set status = 'PAID', paid_at = ?
                where id = ? and status = 'ISSUED'
                """)
                .params(Timestamp.from(paidAt), id)
                .update();
    }

    private static InvoiceRow mapInvoiceRow(ResultSet rs) throws SQLException {
        BillingInvoice invoice = new BillingInvoice(
                rs.getObject("id", UUID.class),
                rs.getString("number"),
                rs.getObject("subscription_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getString("edition_code"),
                rs.getString("plan_code"),
                rs.getString("plan_name"),
                rs.getString("currency").trim(),
                BillingInterval.valueOf(rs.getString("interval")),
                rs.getLong("unit_amount_minor"),
                rs.getInt("quantity"),
                rs.getLong("subtotal_minor"),
                rs.getInt("tax_rate_bp"),
                rs.getLong("tax_minor"),
                rs.getLong("total_minor"),
                rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                InvoiceStatus.valueOf(rs.getString("status")),
                rs.getObject("due_date", LocalDate.class),
                instant(rs.getTimestamp("issued_at")),
                instant(rs.getTimestamp("paid_at")),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("created_by", UUID.class),
                instant(rs.getTimestamp("voided_at")),
                rs.getString("voided_reason"));
        return new InvoiceRow(
                invoice,
                rs.getString("customer_name"),
                rs.getLong("paid_minor"),
                rs.getLong("credited_minor"),
                rs.getString("cgv_version"));
    }

    // ---- Payments ----

    public void insertPayment(BillingPayment payment) {
        jdbc.sql("""
                insert into cc_billing_payment
                  (id, invoice_id, amount_minor, currency, method, reference, received_on, note,
                   recorded_at, recorded_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        payment.id(),
                        payment.invoiceId(),
                        payment.amountMinor(),
                        payment.currency(),
                        payment.method(),
                        payment.reference(),
                        payment.receivedOn(),
                        payment.note(),
                        Timestamp.from(payment.recordedAt()),
                        payment.recordedBy())
                .update();
    }

    public long paidMinor(UUID invoiceId) {
        return jdbc.sql("""
                select coalesce(sum(amount_minor), 0)::bigint from cc_billing_payment where invoice_id = ?
                """)
                .param(invoiceId)
                .query((rs, rowNum) -> rs.getLong(1))
                .single();
    }

    public List<BillingPayment> listPayments(UUID invoiceId) {
        return jdbc.sql("""
                select id, invoice_id, amount_minor, currency, method, reference, received_on, note,
                       recorded_at, recorded_by
                from cc_billing_payment where invoice_id = ? order by recorded_at asc, id asc
                """)
                .param(invoiceId)
                .query((rs, rowNum) -> new BillingPayment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("invoice_id", UUID.class),
                        rs.getLong("amount_minor"),
                        rs.getString("currency").trim(),
                        rs.getString("method"),
                        rs.getString("reference"),
                        rs.getObject("received_on", LocalDate.class),
                        rs.getString("note"),
                        instant(rs.getTimestamp("recorded_at")),
                        rs.getObject("recorded_by", UUID.class)))
                .list();
    }

    // ---- Avoirs (L27) ----

    private static final String CREDIT_NOTE_COLUMNS =
            "cn.id, cn.number, cn.invoice_id, cn.customer_id, cn.edition_code, cn.currency,"
                    + " cn.subtotal_minor, cn.tax_rate_bp, cn.tax_minor, cn.total_minor, cn.reason,"
                    + " cn.issued_at, cn.issued_by, i.number as invoice_number, c.name as customer_name";
    private static final String CREDIT_NOTE_JOINS =
            " join cc_billing_invoice i on i.id = cn.invoice_id"
                    + " join cc_platform_customer c on c.id = cn.customer_id";

    public String nextCreditNoteNumber(int year) {
        jdbc.sql("select pg_advisory_xact_lock(hashtext('cc_billing_credit_note_number'))")
                .query()
                .listOfRows();
        String prefix = "AV-" + year + "-";
        int max = jdbc.sql("""
                select coalesce(max(right(number, 6)::int), 0) from cc_billing_credit_note where number like ?
                """)
                .param(prefix + "%")
                .query((rs, rowNum) -> rs.getInt(1))
                .single();
        return prefix + String.format("%06d", max + 1);
    }

    public void insertCreditNote(BillingCreditNote note) {
        jdbc.sql("""
                insert into cc_billing_credit_note
                  (id, number, invoice_id, customer_id, edition_code, currency, subtotal_minor,
                   tax_rate_bp, tax_minor, total_minor, reason, issued_at, issued_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        note.id(),
                        note.number(),
                        note.invoiceId(),
                        note.customerId(),
                        note.editionCode(),
                        note.currency(),
                        note.subtotalMinor(),
                        note.taxRateBp(),
                        note.taxMinor(),
                        note.totalMinor(),
                        note.reason(),
                        Timestamp.from(note.issuedAt()),
                        note.issuedBy())
                .update();
    }

    public Optional<CreditNoteRow> findCreditNoteById(UUID id) {
        return jdbc.sql("select " + CREDIT_NOTE_COLUMNS + " from cc_billing_credit_note cn"
                        + CREDIT_NOTE_JOINS
                        + " where cn.id = ?")
                .param(id)
                .query((rs, rowNum) -> mapCreditNoteRow(rs))
                .optional();
    }

    public List<CreditNoteRow> listCreditNotes(
            String editionCode,
            UUID invoiceId,
            UUID customerId,
            Instant cursorAt,
            UUID cursorId,
            int limit) {
        StringBuilder sql = new StringBuilder("select " + CREDIT_NOTE_COLUMNS
                + " from cc_billing_credit_note cn"
                + CREDIT_NOTE_JOINS
                + " where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (editionCode != null) {
            sql.append(" and (cn.edition_code = ? or cn.edition_code is null)");
            params.add(editionCode);
        }
        if (invoiceId != null) {
            sql.append(" and cn.invoice_id = ?");
            params.add(invoiceId);
        }
        if (customerId != null) {
            sql.append(" and cn.customer_id = ?");
            params.add(customerId);
        }
        if (cursorAt != null && cursorId != null) {
            sql.append(" and (cn.issued_at < ? or (cn.issued_at = ? and cn.id < ?))");
            params.add(Timestamp.from(cursorAt));
            params.add(Timestamp.from(cursorAt));
            params.add(cursorId);
        }
        sql.append(" order by cn.issued_at desc, cn.id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapCreditNoteRow(rs))
                .list();
    }

    public long creditedMinor(UUID invoiceId) {
        return jdbc.sql("""
                select coalesce(sum(total_minor), 0)::bigint from cc_billing_credit_note where invoice_id = ?
                """)
                .param(invoiceId)
                .query((rs, rowNum) -> rs.getLong(1))
                .single();
    }

    private static CreditNoteRow mapCreditNoteRow(ResultSet rs) throws SQLException {
        BillingCreditNote note = new BillingCreditNote(
                rs.getObject("id", UUID.class),
                rs.getString("number"),
                rs.getObject("invoice_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getString("edition_code"),
                rs.getString("currency").trim(),
                rs.getLong("subtotal_minor"),
                rs.getInt("tax_rate_bp"),
                rs.getLong("tax_minor"),
                rs.getLong("total_minor"),
                rs.getString("reason"),
                instant(rs.getTimestamp("issued_at")),
                rs.getObject("issued_by", UUID.class));
        return new CreditNoteRow(note, rs.getString("invoice_number"), rs.getString("customer_name"));
    }

    // ---- Relances (L27) ----

    public int insertReminder(BillingReminder reminder) {
        return jdbc.sql("""
                insert into cc_billing_reminder
                  (id, invoice_id, level, trigger_type, reason, created_at, created_by)
                values (?, ?, ?, ?, ?, ?, ?)
                on conflict (invoice_id, level) do nothing
                """)
                .params(
                        reminder.id(),
                        reminder.invoiceId(),
                        reminder.level(),
                        reminder.triggerType(),
                        reminder.reason(),
                        Timestamp.from(reminder.createdAt()),
                        reminder.createdBy())
                .update();
    }

    public Optional<ReminderRow> findReminderById(UUID id) {
        return jdbc.sql("""
                select r.id, r.invoice_id, r.level, r.trigger_type, r.reason, r.created_at, r.created_by,
                       i.number as invoice_number
                from cc_billing_reminder r
                join cc_billing_invoice i on i.id = r.invoice_id
                where r.id = ?
                """)
                .param(id)
                .query((rs, rowNum) -> mapReminderRow(rs))
                .optional();
    }

    public List<ReminderRow> listReminders(UUID invoiceId) {
        return jdbc.sql("""
                select r.id, r.invoice_id, r.level, r.trigger_type, r.reason, r.created_at, r.created_by,
                       i.number as invoice_number
                from cc_billing_reminder r
                join cc_billing_invoice i on i.id = r.invoice_id
                where r.invoice_id = ?
                order by r.created_at asc, r.level asc
                """)
                .param(invoiceId)
                .query((rs, rowNum) -> mapReminderRow(rs))
                .list();
    }

    public int maxReminderLevel(UUID invoiceId) {
        return jdbc.sql("""
                select coalesce(max(level), 0)::int from cc_billing_reminder where invoice_id = ?
                """)
                .param(invoiceId)
                .query((rs, rowNum) -> rs.getInt(1))
                .single();
    }

    public List<InvoiceRow> listDunningCandidates(LocalDate today, int limit) {
        return jdbc.sql("select " + INVOICE_COLUMNS + " from cc_billing_invoice i" + INVOICE_JOINS
                        + " where i.status = 'ISSUED' and i.due_date is not null and i.due_date < ?"
                        + " and i.total_minor > coalesce(p.paid, 0) + coalesce(cn.credited, 0)"
                        + " order by i.due_date asc, i.id asc limit ?")
                .params(today, limit)
                .query((rs, rowNum) -> mapInvoiceRow(rs))
                .list();
    }

    private static ReminderRow mapReminderRow(ResultSet rs) throws SQLException {
        BillingReminder reminder = new BillingReminder(
                rs.getObject("id", UUID.class),
                rs.getObject("invoice_id", UUID.class),
                rs.getInt("level"),
                rs.getString("trigger_type"),
                rs.getString("reason"),
                instant(rs.getTimestamp("created_at")),
                rs.getObject("created_by", UUID.class));
        return new ReminderRow(reminder, rs.getString("invoice_number"));
    }

    // ---- Export comptable (L27) ----

    public List<AccountingEntryRow> listInvoiceEntriesForExport(
            LocalDate from, LocalDate to, String currency, int limit) {
        StringBuilder sql = new StringBuilder("""
                select (i.issued_at at time zone 'UTC')::date as entry_date, 'INVOICE' as type,
                       i.number as number, i.number as invoice_number, c.name as customer_name,
                       i.currency, i.subtotal_minor, i.tax_rate_bp, i.tax_minor, i.total_minor,
                       coalesce(i.cgv_version, '') as reference
                from cc_billing_invoice i
                join cc_platform_customer c on c.id = i.customer_id
                where i.status in ('ISSUED', 'PAID')
                  and (i.issued_at at time zone 'UTC')::date between ? and ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(from);
        params.add(to);
        if (currency != null) {
            sql.append(" and i.currency = ?");
            params.add(currency);
        }
        sql.append(" order by i.currency, entry_date, i.number limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapAccountingRow(rs))
                .list();
    }

    public List<AccountingEntryRow> listCreditNoteEntriesForExport(
            LocalDate from, LocalDate to, String currency, int limit) {
        StringBuilder sql = new StringBuilder("""
                select (cn.issued_at at time zone 'UTC')::date as entry_date, 'CREDIT_NOTE' as type,
                       cn.number as number, i.number as invoice_number, c.name as customer_name,
                       cn.currency, -cn.subtotal_minor as subtotal_minor, cn.tax_rate_bp,
                       -cn.tax_minor as tax_minor, -cn.total_minor as total_minor, cn.reason as reference
                from cc_billing_credit_note cn
                join cc_billing_invoice i on i.id = cn.invoice_id
                join cc_platform_customer c on c.id = cn.customer_id
                where (cn.issued_at at time zone 'UTC')::date between ? and ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(from);
        params.add(to);
        if (currency != null) {
            sql.append(" and cn.currency = ?");
            params.add(currency);
        }
        sql.append(" order by cn.currency, entry_date, cn.number limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapAccountingRow(rs))
                .list();
    }

    public List<AccountingEntryRow> listPaymentEntriesForExport(
            LocalDate from, LocalDate to, String currency, int limit) {
        StringBuilder sql = new StringBuilder("""
                select p.received_on as entry_date, 'PAYMENT' as type, p.id::text as number,
                       i.number as invoice_number, c.name as customer_name, p.currency,
                       0::bigint as subtotal_minor, 0 as tax_rate_bp, 0::bigint as tax_minor,
                       p.amount_minor as total_minor,
                       p.method || coalesce(':' || nullif(p.reference, ''), '') as reference
                from cc_billing_payment p
                join cc_billing_invoice i on i.id = p.invoice_id
                join cc_platform_customer c on c.id = i.customer_id
                where p.received_on between ? and ?
                """);
        List<Object> params = new ArrayList<>();
        params.add(from);
        params.add(to);
        if (currency != null) {
            sql.append(" and p.currency = ?");
            params.add(currency);
        }
        sql.append(" order by p.currency, entry_date, p.id limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString())
                .params(params)
                .query((rs, rowNum) -> mapAccountingRow(rs))
                .list();
    }

    private static AccountingEntryRow mapAccountingRow(ResultSet rs) throws SQLException {
        return new AccountingEntryRow(
                rs.getObject("entry_date", LocalDate.class),
                rs.getString("type"),
                rs.getString("number"),
                rs.getString("invoice_number"),
                rs.getString("customer_name"),
                rs.getString("currency").trim(),
                rs.getLong("subtotal_minor"),
                rs.getInt("tax_rate_bp"),
                rs.getLong("tax_minor"),
                rs.getLong("total_minor"),
                rs.getString("reference"));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }

    public record SubscriptionRow(
            BillingSubscription subscription,
            String customerName,
            String planCode,
            String planName,
            String currency,
            BillingInterval interval,
            long unitAmountMinor,
            int taxRateBp) {}

    public record InvoiceRow(
            BillingInvoice invoice, String customerName, long paidMinor, long creditedMinor, String cgvVersion) {
        public long balanceMinor() {
            return invoice.balanceMinor(paidMinor, creditedMinor);
        }
    }

    public record RevenueInput(String currency, BillingInterval interval, long unitAmountMinor, int quantity) {}

    public record PlanCounts(int total, int active, int retired) {}

    public record SubscriptionCounts(int total, int active, int ended) {}

    public record InvoiceCounts(int total, int draft, int issued, int paid, int voidCount, int overdue) {}

    public record CurrencyAmount(String currency, long amountMinor) {}

    public record OutstandingRow(String currency, long outstandingMinor, long overdueMinor) {}

    public record PaymentTotalsRow(String currency, int count, long totalMinor) {}

    public record RecentPaymentRow(
            UUID id,
            UUID invoiceId,
            String invoiceNumber,
            String customerName,
            long amountMinor,
            String currency,
            String method,
            LocalDate receivedOn,
            Instant recordedAt) {}

    public record MonthlyInvoicedRow(String month, String currency, int invoiceCount, long invoicedMinor) {}

    public record MonthlyPaidRow(String month, String currency, long paidMinor) {}

    public record CreditNoteRow(BillingCreditNote creditNote, String invoiceNumber, String customerName) {}

    public record ReminderRow(BillingReminder reminder, String invoiceNumber) {}

    public record AccountingEntryRow(
            LocalDate entryDate,
            String type,
            String number,
            String invoiceNumber,
            String customerName,
            String currency,
            long subtotalMinor,
            int taxRateBp,
            long taxMinor,
            long totalMinor,
            String reference) {}
}
