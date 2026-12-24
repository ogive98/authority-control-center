package com.authority.cc.portal.infrastructure.persistence;

import com.authority.cc.portal.domain.PortalAccount;
import com.authority.cc.portal.domain.PortalCheckout;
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
public class PortalStore {

    private static final String ACCOUNT_COLUMNS =
            "id, customer_id, email, password_hash, display_name, status, created_at, last_login_at, "
                    + "mfa_totp_secret_enc, mfa_enabled, mfa_enabled_at";

    private static final String CHECKOUT_COLUMNS = """
            id, account_id, customer_id, plan_id, plan_code, plan_name, edition_code, instance_name,
            currency, interval, unit_amount_minor, tax_rate_bp, quantity, subtotal_minor, tax_minor,
            total_minor, period_start, period_end, status, provider, provider_session_id, payment_url,
            payment_reference, subscription_id, invoice_id, instance_id, license_id, created_at,
            updated_at, completed_at, cancelled_at
            """;

    private final JdbcClient jdbc;

    public PortalStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- Comptes ----

    public void insertAccount(PortalAccount account) {
        jdbc.sql("""
                insert into cc_portal_account
                  (id, customer_id, email, password_hash, display_name, status, created_at, last_login_at,
                   mfa_totp_secret_enc, mfa_enabled, mfa_enabled_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        account.id(),
                        account.customerId(),
                        account.email(),
                        account.passwordHash(),
                        account.displayName(),
                        account.status(),
                        ts(account.createdAt()),
                        ts(account.lastLoginAt()),
                        account.mfaTotpSecretEnc(),
                        account.mfaEnabled(),
                        ts(account.mfaEnabledAt()))
                .update();
    }

    public Optional<PortalAccount> findAccountByEmail(String email) {
        return jdbc.sql("select " + ACCOUNT_COLUMNS + " from cc_portal_account where email = ?")
                .param(email)
                .query((rs, rowNum) -> mapAccount(rs))
                .optional();
    }

    public Optional<PortalAccount> findAccountById(UUID id) {
        return jdbc.sql("select " + ACCOUNT_COLUMNS + " from cc_portal_account where id = ?")
                .param(id)
                .query((rs, rowNum) -> mapAccount(rs))
                .optional();
    }

    public void updateLastLogin(UUID accountId, Instant at) {
        jdbc.sql("update cc_portal_account set last_login_at = ? where id = ?")
                .params(ts(at), accountId)
                .update();
    }

    public int updateMfaSecret(UUID accountId, String encryptedSecret) {
        return jdbc.sql("""
                update cc_portal_account set mfa_totp_secret_enc = ?
                where id = ? and mfa_enabled = false
                """)
                .params(encryptedSecret, accountId)
                .update();
    }

    public int enableMfa(UUID accountId, Instant at) {
        return jdbc.sql("""
                update cc_portal_account set mfa_enabled = true, mfa_enabled_at = ?
                where id = ? and mfa_enabled = false and mfa_totp_secret_enc is not null
                """)
                .params(ts(at), accountId)
                .update();
    }

    public int disableMfa(UUID accountId) {
        return jdbc.sql("""
                update cc_portal_account
                set mfa_enabled = false, mfa_enabled_at = null, mfa_totp_secret_enc = null
                where id = ? and mfa_enabled = true
                """)
                .param(accountId)
                .update();
    }

    private static PortalAccount mapAccount(ResultSet rs) throws SQLException {
        return new PortalAccount(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getString("display_name"),
                rs.getString("status"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("last_login_at")),
                rs.getString("mfa_totp_secret_enc"),
                rs.getBoolean("mfa_enabled"),
                instant(rs.getTimestamp("mfa_enabled_at")));
    }

    // ---- Sessions ----

    public void insertSession(
            UUID id,
            UUID accountId,
            String tokenHash,
            String csrfHash,
            Instant createdAt,
            Instant expiresAt,
            String ipAddress,
            String userAgent) {
        jdbc.sql("""
                insert into cc_portal_session
                  (id, account_id, token_hash, csrf_hash, created_at, expires_at, ip_address, user_agent)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        id,
                        accountId,
                        tokenHash,
                        csrfHash,
                        ts(createdAt),
                        ts(expiresAt),
                        ipAddress,
                        userAgent)
                .update();
    }

    public int updateSessionCsrfHash(UUID sessionId, String csrfHash) {
        return jdbc.sql("update cc_portal_session set csrf_hash = ? where id = ? and revoked_at is null")
                .params(csrfHash, sessionId)
                .update();
    }

    public Optional<PortalSessionRow> findSessionByTokenHash(String tokenHash) {
        return jdbc.sql("""
                select id, account_id, csrf_hash, expires_at, revoked_at
                from cc_portal_session where token_hash = ?
                """)
                .param(tokenHash)
                .query((rs, rowNum) -> new PortalSessionRow(
                        rs.getObject("id", UUID.class),
                        rs.getObject("account_id", UUID.class),
                        rs.getString("csrf_hash"),
                        instant(rs.getTimestamp("expires_at")),
                        instant(rs.getTimestamp("revoked_at"))))
                .optional();
    }

    public int revokeSession(UUID sessionId, Instant at) {
        return jdbc.sql("update cc_portal_session set revoked_at = ? where id = ? and revoked_at is null")
                .params(ts(at), sessionId)
                .update();
    }

    public List<PortalAccountSession> listActiveSessions(UUID accountId, Instant now, int limit) {
        return jdbc.sql("""
                select id, created_at, expires_at, ip_address, user_agent
                from cc_portal_session
                where account_id = ? and revoked_at is null and expires_at > ?
                order by created_at desc, id desc limit ?
                """)
                .params(accountId, ts(now), limit)
                .query((rs, rowNum) -> new PortalAccountSession(
                        rs.getObject("id", UUID.class),
                        instant(rs.getTimestamp("created_at")),
                        instant(rs.getTimestamp("expires_at")),
                        rs.getString("ip_address"),
                        rs.getString("user_agent")))
                .list();
    }

    public int revokeSessionForAccount(UUID accountId, UUID sessionId, Instant at) {
        return jdbc.sql("""
                update cc_portal_session set revoked_at = ?
                where id = ? and account_id = ? and revoked_at is null
                """)
                .params(ts(at), sessionId, accountId)
                .update();
    }

    public int revokeOtherSessions(UUID accountId, UUID keepSessionId, Instant at) {
        return jdbc.sql("""
                update cc_portal_session set revoked_at = ?
                where account_id = ? and id <> ? and revoked_at is null and expires_at > ?
                """)
                .params(ts(at), accountId, keepSessionId, ts(at))
                .update();
    }

    public record PortalAccountSession(
            UUID id, Instant createdAt, Instant expiresAt, String ipAddress, String userAgent) {}

    // ---- Checkouts ----

    public void insertCheckout(PortalCheckout checkout) {
        jdbc.sql("""
                insert into cc_portal_checkout
                  (id, account_id, customer_id, plan_id, plan_code, plan_name, edition_code, instance_name,
                   currency, interval, unit_amount_minor, tax_rate_bp, quantity, subtotal_minor, tax_minor,
                   total_minor, period_start, period_end, status, provider, provider_session_id, payment_url,
                   payment_reference, subscription_id, invoice_id, instance_id, license_id, created_at,
                   updated_at, completed_at, cancelled_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(
                        checkout.id(),
                        checkout.accountId(),
                        checkout.customerId(),
                        checkout.planId(),
                        checkout.planCode(),
                        checkout.planName(),
                        checkout.editionCode(),
                        checkout.instanceName(),
                        checkout.currency(),
                        checkout.interval(),
                        checkout.unitAmountMinor(),
                        checkout.taxRateBp(),
                        checkout.quantity(),
                        checkout.subtotalMinor(),
                        checkout.taxMinor(),
                        checkout.totalMinor(),
                        checkout.periodStart(),
                        checkout.periodEnd(),
                        checkout.status(),
                        checkout.provider(),
                        checkout.providerSessionId(),
                        checkout.paymentUrl(),
                        checkout.paymentReference(),
                        checkout.subscriptionId(),
                        checkout.invoiceId(),
                        checkout.instanceId(),
                        checkout.licenseId(),
                        ts(checkout.createdAt()),
                        ts(checkout.updatedAt()),
                        ts(checkout.completedAt()),
                        ts(checkout.cancelledAt()))
                .update();
    }

    public Optional<PortalCheckout> findCheckoutById(UUID id) {
        return jdbc.sql("select " + CHECKOUT_COLUMNS + " from cc_portal_checkout where id = ?")
                .param(id)
                .query((rs, rowNum) -> mapCheckout(rs))
                .optional();
    }

    public Optional<PortalCheckout> lockCheckoutById(UUID id) {
        return jdbc.sql("select " + CHECKOUT_COLUMNS + " from cc_portal_checkout where id = ? for update")
                .param(id)
                .query((rs, rowNum) -> mapCheckout(rs))
                .optional();
    }

    public Optional<PortalCheckout> lockCheckoutByProviderSession(String provider, String providerSessionId) {
        return jdbc.sql("""
                select %s from cc_portal_checkout
                where provider = ? and provider_session_id = ? for update
                """.formatted(CHECKOUT_COLUMNS))
                .params(provider, providerSessionId)
                .query((rs, rowNum) -> mapCheckout(rs))
                .optional();
    }

    public int updateProviderSession(UUID id, String providerSessionId, String paymentUrl, Instant updatedAt) {
        return jdbc.sql("""
                update cc_portal_checkout
                set provider_session_id = ?, payment_url = ?, updated_at = ?
                where id = ? and status = 'PENDING'
                """)
                .params(providerSessionId, paymentUrl, ts(updatedAt), id)
                .update();
    }

    public int markCheckoutCompleted(
            UUID id,
            UUID subscriptionId,
            UUID invoiceId,
            UUID instanceId,
            UUID licenseId,
            String paymentReference,
            Instant completedAt) {
        return jdbc.sql("""
                update cc_portal_checkout
                set status = 'COMPLETED', subscription_id = ?, invoice_id = ?, instance_id = ?, license_id = ?,
                    payment_reference = ?, completed_at = ?, updated_at = ?
                where id = ? and status = 'PENDING'
                """)
                .params(
                        subscriptionId,
                        invoiceId,
                        instanceId,
                        licenseId,
                        paymentReference,
                        ts(completedAt),
                        ts(completedAt),
                        id)
                .update();
    }

    public int markCheckoutCancelled(UUID id, Instant cancelledAt) {
        return jdbc.sql("""
                update cc_portal_checkout
                set status = 'CANCELLED', cancelled_at = ?, updated_at = ?
                where id = ? and status = 'PENDING'
                """)
                .params(ts(cancelledAt), ts(cancelledAt), id)
                .update();
    }

    public int markCheckoutFailed(UUID id, Instant updatedAt) {
        return jdbc.sql("""
                update cc_portal_checkout set status = 'FAILED', updated_at = ?
                where id = ? and status = 'PENDING'
                """)
                .params(ts(updatedAt), id)
                .update();
    }

    public List<PortalCheckout> listCheckoutsByAccount(UUID accountId, int limit) {
        return jdbc.sql("select " + CHECKOUT_COLUMNS + """
                 from cc_portal_checkout where account_id = ?
                order by created_at desc, id desc limit ?
                """)
                .params(accountId, limit)
                .query((rs, rowNum) -> mapCheckout(rs))
                .list();
    }

    public List<PortalCheckout> listCheckouts(String status, int limit) {
        StringBuilder sql = new StringBuilder("select " + CHECKOUT_COLUMNS + " from cc_portal_checkout where 1 = 1");
        List<Object> params = new ArrayList<>();
        if (status != null) {
            sql.append(" and status = ?");
            params.add(status);
        }
        sql.append(" order by created_at desc, id desc limit ?");
        params.add(limit);
        return jdbc.sql(sql.toString()).params(params).query((rs, rowNum) -> mapCheckout(rs)).list();
    }

    private static PortalCheckout mapCheckout(ResultSet rs) throws SQLException {
        return new PortalCheckout(
                rs.getObject("id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("plan_id", UUID.class),
                rs.getString("plan_code"),
                rs.getString("plan_name"),
                rs.getString("edition_code"),
                rs.getString("instance_name"),
                rs.getString("currency").trim(),
                rs.getString("interval"),
                rs.getLong("unit_amount_minor"),
                rs.getInt("tax_rate_bp"),
                rs.getInt("quantity"),
                rs.getLong("subtotal_minor"),
                rs.getLong("tax_minor"),
                rs.getLong("total_minor"),
                rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class),
                rs.getString("status"),
                rs.getString("provider"),
                rs.getString("provider_session_id"),
                rs.getString("payment_url"),
                rs.getString("payment_reference"),
                rs.getObject("subscription_id", UUID.class),
                rs.getObject("invoice_id", UUID.class),
                rs.getObject("instance_id", UUID.class),
                rs.getObject("license_id", UUID.class),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("updated_at")),
                instant(rs.getTimestamp("completed_at")),
                instant(rs.getTimestamp("cancelled_at")));
    }

    // ---- Événements de paiement (idempotence webhook) ----

    /** Insère l'événement ; vide si (provider, event_id) déjà traité. */
    public Optional<UUID> insertPaymentEvent(
            String provider, String eventId, String eventType, UUID checkoutId, Instant receivedAt) {
        UUID id = UUID.randomUUID();
        int inserted = jdbc.sql("""
                insert into cc_portal_payment_event
                  (id, provider, event_id, event_type, checkout_id, status, received_at, processed_at)
                values (?, ?, ?, ?, ?, 'PROCESSED', ?, ?)
                on conflict (provider, event_id) do nothing
                """)
                .params(id, provider, eventId, eventType, checkoutId, ts(receivedAt), ts(receivedAt))
                .update();
        return inserted == 1 ? Optional.of(id) : Optional.empty();
    }

    public void updatePaymentEvent(UUID id, UUID checkoutId, String status, String detail, Instant processedAt) {
        jdbc.sql("""
                update cc_portal_payment_event
                set checkout_id = coalesce(?, checkout_id), status = ?, detail = ?, processed_at = ?
                where id = ?
                """)
                .params(checkoutId, status, detail, ts(processedAt), id)
                .update();
    }

    public boolean paymentEventExists(String provider, String eventId) {
        return jdbc.sql("""
                select count(*)::int from cc_portal_payment_event where provider = ? and event_id = ?
                """)
                .params(provider, eventId)
                .query(Integer.class)
                .single() > 0;
    }

    private static Timestamp ts(Instant value) {
        return value == null ? null : Timestamp.from(value);
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    public record PortalSessionRow(
            UUID id, UUID accountId, String csrfHash, Instant expiresAt, Instant revokedAt) {}
}
