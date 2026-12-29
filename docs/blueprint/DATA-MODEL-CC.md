# MODÈLE DE DONNÉES — Base administrative du Control Center

- **Date** : 2026-12-17 — Phase 1 (Blueprint), proposition Gate 1
- **Base** : PostgreSQL 16 dédiée, schéma `cc` (ou préfixe `cc_`), migrations Flyway expand/contract. UUID v7/v4 pour les identifiants ; `timestamptz` en UTC.
- **Périmètre** : pilote AUTHORITY PRO + tables minimales pour évolutions (rôles, politiques). Aucune donnée métier, aucune donnée d'identité client.

## 1. Principes

- Le CC n'est propriétaire que de ses données d'administration (`platform_customer`, `tenant_reference`, `managed_instance`, `license`, `entitlement_assignment`, `operation`, `approval`, `alert`, `admin_identity`→`operator`, `policy`, `audit_record`, `remote_agent`→`installation`).
- Pas de clé étrangère vers une base AUTHORITY PRO. Les références vers le Runtime/les tenants sont des **identifiants opaques** (`external_ref`) fournis à l'enrôlement ou saisis par l'opérateur.
- Immutabilité des documents émis : une licence révoquée/expirée garde son enregistrement ; les changements d'état sont des événements (`license_event`).
- Toute mutation sensible s'appuie sur une `operation` (CC-ADR-007) et un `audit_record` corrélé.
- Hachage des secrets uniquement (mots de passe, codes de secours, jetons d'enrôlement) ; les secrets MFA sont chiffrés au repos (AES-GCM, clé hors base).

## 2. Tables (pilot)

### 2.1 Identité opérateur (`identity`)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_operator` | `id`, `email` (unique, minuscule), `display_name`, `status` (`ACTIVE|DISABLED`), `password_hash`, `mfa_status` (`PENDING|ACTIVE`), `mfa_secret_ciphertext`, `created_at`, `updated_at`, `last_login_at` | amorçage par CLI uniquement ; aucun opérateur par défaut |
| `cc_operator_recovery_code` | `id`, `operator_id`, `batch_id`, `code_hash`, `used_at`, `created_at` | 3 codes par lot, vérification d'ensemble, rotation à chaque usage |
| `cc_operator_session` | `id` (hash du jeton), `operator_id`, `created_at`, `expires_at`, `revoked_at`, `revocation_reason`, `last_seen_at`, `ip_hash`, `user_agent_hash` | TTL court (~30 min), renouvellement contrôlé, plafond de sessions |
| `cc_operator_login_attempt` | `id`, `email`, `outcome`, `ip_hash`, `created_at` | base de throttle (ex. 10/min, 5/15 min récupération) |
| `cc_role`, `cc_permission`, `cc_role_permission` | `code`, `description` ; `code` (`read/create/update/approve/execute/revoke/export`) | catalogue fixe en migration |
| `cc_operator_role_assignment` | `operator_id`, `role_id`, `scope_type` (`GLOBAL`), `assigned_at`, `assigned_by` | pilote : un seul opérateur `PLATFORM_OWNER` |
| `cc_policy` | `id`, `effect`, `action`, `subject_condition`, `resource_condition`, `priority`, `active`, `created_at` | ABAC, vide au pilote ; structure prête |

### 2.2 Clients / tenants référencés (`customers`)

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_platform_customer` | `id`, `name`, `slug` (unique), `status` (`ACTIVE|SUSPENDED|ARCHIVED`), `created_at`, `updated_at`, `created_by` | « client » du pack |
| `cc_tenant_reference` | `id`, `customer_id`, `external_ref` (nullable, opaque), `name`, `status`, `created_at` | référence d'un tenant AUTHORITY PRO ; unique(`customer_id`,`external_ref`) |

### 2.3 Instances et agents (`instances`)

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_managed_instance` | `id`, `customer_id`, `tenant_id` (nullable), `name`, `environment` (`PROD|STAGING|DEV|OTHER`), `status` (`PENDING|ACTIVE|REVOKED|DISABLED`), `app_version`, `platform`, `created_at`, `activated_at`, `last_seen_at`, `revoked_at`, `revocation_reason` | l'instance existe avant l'agent (état `PENDING`) |
| `cc_installation` | `id`, `instance_id`, `public_key_spki`, `key_algorithm` (`ed25519`), `certificate_fingerprint` (si mTLS), `status` (`ACTIVE|REVOKED`), `enrolled_at`, `revoked_at`, `revocation_reason` | identité d'agent par installation ; secret de signature unique |
| `cc_enrollment_token` | `id`, `customer_id`, `instance_id` (nullable), `label`, `kind`, `token_hash` (SHA-256), `expires_at`, `consumed_at`, `revoked_at`, `created_by`, `created_at` | jeton montré une seule fois ; hash jamais exposé |
| `cc_instance_heartbeat` (optionnel, rétention courte) | `id`, `instance_id`, `received_at`, `app_version`, `health`, `clock_skew_ms` | peut se réduire à la mise à jour de `last_seen_at` en V1 |
| `cc_installation_telemetry` (V5) | `installation_id` (PK, ref `cc_installation`), `instance_id`, `app_version`, `health` (`OK|DEGRADED|FAILING`), `components` (jsonb), `metrics` (jsonb), `collected_at`, `received_at`, `clock_skew_ms` | un instantané par installation (upsert) ; fraîcheur dérivée du dernier contact (`last_seen_at`/`received_at`) ; implémenté V5 (CC-ADR-012) |

### 2.3 bis Commandes allowlistées (`commands`, V5)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_command` | `id`, `operation_id`, `installation_id`, `instance_id`, `command_type`, `schema_version` (=1), `issued_at`, `expires_at`, `nonce` (unique), `idempotency_key` (unique), `parameters` (jsonb), `policy_context` (jsonb), `key_id`, `document` (jsonb), `document_hash`, `status` (`ISSUED|DELIVERED|SUCCEEDED|FAILED|EXPIRED|CANCELLED`), `delivered_at`, `completed_at`, `result` (jsonb), `created_by`, `created_at` | enveloppe signée Ed25519 (12 champs de payload) ; allowlist `HEALTH_CHECK|SYNC_NOW|COLLECT_TELEMETRY` ; index partiel `(expires_at)` sur les statuts ouverts |
| `cc_command_event` | `id` (identity), `command_id`, `event_type` (`ISSUED|DELIVERED|SUCCEEDED|FAILED|EXPIRED|CANCELLED`), `actor_id`, `occurred_at`, `metadata` (jsonb) | journal par commande, exposé sur le détail opérateur (CC-ADR-012) |

États : `managed_instance.status` — `PENDING → ACTIVE → REVOKED|DISABLED` ; `installation.status` — `ACTIVE → REVOKED` ; jeton — `ACTIVE → USED|EXPIRED|REVOKED`.

### 2.3 ter Registre par contrat (`registry`, V6)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_installation_registry` | `installation_id` (PK, ref `cc_installation`), `instance_id` (ref `cc_managed_instance`), `collected_at`, `received_at` | un instantané par installation (upsert à chaque déclaration) ; index `(instance_id)` ; aucune donnée métier ni chemin (CC-ADR-013) |
| `cc_installation_component` | `installation_id` (ref `cc_installation_registry ON DELETE CASCADE`), `component_key`, `version` | PK `(installation_id, component_key)` ; remplacés à chaque déclaration ; index `(component_key, version)` |
| `cc_component_governance` | `component_key` (PK), `lifecycle` (`SUPPORTED|DEPRECATED|RETIRED`), `note`, `updated_at`, `updated_by` | qualification opérateur (L1), pré-qualification possible, non propagée au Runtime ; audit `COMPONENT_LIFECYCLE_CHANGED` |

### 2.4 Licences (`licensing`)

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_license` | `id`, `customer_id`, `plan`, `status` (`ISSUED|REVOKED`), `issued_at`, `expires_at`, `grace_days`, `document_version`, `key_id`, `payload_json`, `signature`, `document_hash`, `revoked_at`, `revocation_reason`, `created_by`, `operation_id`, `idempotency_key` (unique) | **droit contractuel seul** : ni modules ni quotas (CC-ADR-004) |
| `cc_license_event` | `id`, `license_id`, `type` (`ISSUED|ACTIVATED|REVALIDATED|REVOKED|EXPIRED`), `occurred_at`, `metadata`, `correlation_id` | une ligne par transition significative |
| `cc_signing_key` | `key_id`, `algorithm` (`ed25519`), `public_key`, `private_key_pkcs8` (nullable), `private_key_pkcs8_enc` (nullable), `status` (`ACTIVE|RETIRED`), `created_at`, `retired_at`, `overlap_until` (nullable, V18) | clé privée chiffrée en base dans `private_key_pkcs8_enc` (enveloppe `v1:`, AES-256-GCM sous `CC_SIGNING_MASTER_KEY`, hors base) ; `private_key_pkcs8` ne conserve que les clés antérieures à V8, chiffrées puis mises à `NULL` au démarrage ; contrainte `cc_signing_key_private_key_present` (au moins une des deux colonnes) ; clé publique publiée au contrat (CC-ADR-016, V8) ; `overlap_until` = fin de la fenêtre de chevauchement post-rotation (`retired_at + CC_SIGNING_KEY_ROTATION_OVERLAP`, défaut P7D), `NULL` pour les clés retirées avant L19 — les clés retirées restent publiées dans `/keys/history` (CC-ADR-029, V18) |

États dérivés de la licence : `ISSUED` + date → `ACTIVE` / `EXPIRED` ; `GRACE` selon `grace_days` ; `REVOKED` prioritaire.

### 2.5 Entitlements (`entitlements`)

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_entitlement_assignment` | `id`, `customer_id`, `instance_id`, `edition_code`, `status` (`ASSIGNED|REVOKED`), `effective_from`, `expires_at`, `assignment_version`, `key_id`, `document` (jsonb), `document_hash`, `assigned_at`, `assigned_by`, `revoked_at`, `revoked_reason` | capacité accordée, séparée de la licence ; une seule ligne `ASSIGNED` par instance (index unique partiel) ; une nouvelle affectation remplace la précédente (v+1) ; implémenté V4 (CC-ADR-011) |
| `cc_entitlement_module` | `assignment_id`, `module_key` | ex. `inventory`, `sales`… clés normalisées `^[a-z][a-z0-9_.-]{0,39}$` |
| `cc_entitlement_limit` | `assignment_id`, `limit_key`, `limit_value` (bigint ≥ 0) | ex. `max_users`, `max_sites` ; le Runtime applique, le CC ne décide pas des permissions |
| `cc_entitlement_event` | `id` (identity), `assignment_id`, `event_type` (`ASSIGNED|SUPERSEDED|REVOKED`), `actor_id`, `occurred_at`, `metadata` (jsonb) | ajouté V4 ; exposé sur le détail opérateur |

### 2.5 bis RBAC / politiques (V4, activation progressive)

`cc_role` (OPERATOR, ADMIN, AUDITOR), `cc_permission` (`read`, `create`, `update`, `approve`, `execute`, `revoke`, `export`), `cc_role_permission` (OPERATOR 5, ADMIN 7, AUDITOR 2), `cc_policy` (vide au pilote). Le runtime opérateur reste sur `cc_operator.roles` (activation progressive, CC-ADR-011 D-L5-09).

### 2.6 bis Manifestes de release (`releases`, V6)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_release_manifest` | `id` (PK), `operation_id` (ref `cc_operation`), `edition_code` (nullable, ref `cc_edition(code)` ; null = toutes éditions), `version`, `channel` (`STABLE|BETA`), `min_supported_version`, `notes`, `artifacts` (jsonb), `manifest_version` (=1), `key_id` (ref `cc_signing_key`), `document` (jsonb), `document_hash`, `status` (`PUBLISHED|REVOKED`), `published_at`, `published_by`, `revoked_at`, `revoked_reason` | enveloppe signée Ed25519 sur `canonical_json(payload)` ; index unique `(coalesce(edition_code,'*'), version, channel)` ; index `(published_at DESC, id DESC)` ; index partiel `(edition_code, channel, published_at DESC) WHERE status='PUBLISHED'` (CC-ADR-013) |
| `cc_release_event` | `id` (identity), `manifest_id` (ref `cc_release_manifest`), `event_type` (`PUBLISHED|REVOKED`), `actor_id`, `occurred_at`, `metadata` (jsonb) | journal par manifeste, exposé sur le détail opérateur |

### 2.6 ter Supervision (`supervision` — vue dérivée, L8)

Aucune table propre : la supervision (CC-ADR-014) est un **read model dérivé** calculé à la demande sur `cc_installation`, `cc_managed_instance`, `cc_platform_customer`, `cc_installation_telemetry`, `cc_installation_registry`, `cc_command` et `cc_operation`. Les alertes sont calculées (non persistées) ; `cc_alert` reste différé. Aucune migration depuis V6.

### 2.6 quater Facturation (`billing`, V7)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_billing_plan` | `id` (PK), `code` (unique), `name`, `edition_code` (nullable, ref `cc_edition(code)`), `currency` (char(3) `^[A-Z]{3}$`), `interval` (`MONTHLY|YEARLY`), `unit_amount_minor` (≥ 0), `tax_rate_bp` (0..3000), `status` (`ACTIVE|RETIRED`), `created_at`, `created_by`, `retired_at`, `retired_reason` | offre commerciale du Control Center ; `edition_code` nul = offre globale toutes éditions ; index `(created_at DESC, id DESC)` (CC-ADR-015) |
| `cc_billing_subscription` | `id` (PK), `customer_id` (ref `cc_platform_customer`), `plan_id` (ref `cc_billing_plan`), `edition_code` (nullable, ref `cc_edition(code)`), `quantity` (1..1000), `status` (`ACTIVE|ENDED`), `starts_on`, `ends_on`, `created_at`, `created_by`, `ended_at`, `ended_reason` | snapshot de l'édition de l'offre ; index liste, client, offre ; aucun lien vers une base ERP |
| `cc_billing_invoice` | `id` (PK), `number` (unique `INV-AAAA-%06d`), `subscription_id`, `customer_id`, `edition_code` (nullable), `plan_code`, `plan_name`, `currency`, `interval`, `unit_amount_minor`, `quantity`, `subtotal_minor`, `tax_rate_bp`, `tax_minor`, `total_minor`, `period_start`, `period_end`, `status` (`DRAFT|ISSUED|PAID|VOID`), `due_date`, `issued_at`, `paid_at`, `created_at`, `created_by`, `voided_at`, `voided_reason`, `cgv_version` (nullable, version CGV acceptée à l'émission, L27) | snapshot complet ; `CHECK (total_minor = subtotal_minor + tax_minor)` et `period_end > period_start` ; index unique partiel `(subscription_id, period_start) WHERE status <> 'VOID'` ; index liste/statut/client ; « en retard » dérivé, jamais stocké |
| `cc_billing_payment` | `id` (PK), `invoice_id` (ref `cc_billing_invoice`), `amount_minor` (> 0), `currency`, `method` (`BANK_TRANSFER|CASH|CHECK|OTHER`), `reference`, `received_on`, `note`, `recorded_at`, `recorded_by` | encaissement manuel uniquement : aucun connecteur, aucune donnée de carte ; paiements partiels cumulés, dépassement du solde (net des avoirs) refusé ; devise de paiement identique à celle de la facture (aucune conversion, L27) ; index `(invoice_id, recorded_at)` |

États : offre `ACTIVE → RETIRED` ; abonnement `ACTIVE → ENDED` ; facture `DRAFT → ISSUED → PAID`, ou `VOID` depuis `DRAFT`/`ISSUED` sans paiement. Aucune donnée comptable client, aucune écriture hors base admin du CC. La facturation est un domaine séparé du métier ERP (DEC-014, CC-ADR-015).

### 2.6 quinquies Marketplace (`marketplace`, V10)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_marketplace_publisher` | `id` (PK), `code` (unique `^[a-z][a-z0-9-]{1,39}$`), `name`, `kind` (`OFFICIAL|PARTNER`), `contact_email`, `status` (`ACTIVE|SUSPENDED`), `created_at`, `created_by`, `suspended_at`, `suspended_reason` | éditeur du catalogue ; suspension bloque fiches/versions/publication et exclut du catalogue (CC-ADR-018) |
| `cc_marketplace_listing` | `id` (PK), `publisher_id` (ref `cc_marketplace_publisher`), `code` (unique), `name`, `category` (`MODULE|EXTENSION|CONNECTOR|TEMPLATE|COMPONENT`), `summary` (≤ 500), `edition_code` (nullable, ref `cc_edition(code)`), `status` (`DRAFT|PUBLISHED|WITHDRAWN`), `created_at`, `created_by`, `published_at`, `withdrawn_at`, `withdrawn_reason` | fiche produit ; `edition_code` nul = globale ; passage `PUBLISHED` à la première publication de version |
| `cc_marketplace_version` | `id` (PK), `listing_id` (ref `cc_marketplace_listing`), `version` (semver), `min_app_version`, `max_app_version` (nullable), `artifact_name`, `artifact_sha256` (64 hex), `artifact_size_bytes` (nullable), `release_notes`, `security_review_status` (`PENDING|PASSED|FAILED`) + note/date/auteur, `certification_status` (`PENDING|CERTIFIED|REJECTED`) + note/date/auteur, `status` (`DRAFT|PUBLISHED|WITHDRAWN`), `document` (jsonb), `document_hash`, `key_id` (ref `cc_signing_key`), `created_at`, `created_by`, `published_at`, `withdrawn_at`, `withdrawn_reason` | unique `(listing_id, version)` ; `PUBLISHED` ⇒ `document`, `document_hash`, `key_id` non nuls ; aucune URL ni binaire hébergé |
| `cc_marketplace_grant` | `id` (PK), `listing_id`, `customer_id` (ref `cc_platform_customer`), `instance_id` (nullable, ref `cc_managed_instance`), `plan_id` (nullable, ref `cc_billing_plan`), `status` (`ACTIVE|REVOKED`), `granted_at`, `granted_by`, `expires_at`, `revoked_at`, `revoked_reason` | droit d'accès au catalogue agent ; instance nulle = portée client ; un seul droit `ACTIVE` par `(fiche, client, instance)` ; expiration dérivée à la lecture |

États : fiche `DRAFT → PUBLISHED → WITHDRAWN` ; version `DRAFT → PUBLISHED → WITHDRAWN` (revue de sécurité et certification uniques et définitives avant publication) ; droit `ACTIVE → REVOKED`. Le manifeste `marketplace-version` est signé Ed25519 par la clé active (enveloppe v1, clés optionnelles nulles omises). Aucun binaire ni donnée ERP (CC-ADR-018).

### 2.6 sexies Support (`support`, V11)

| Table | Colonnes clés | Contraintes / notes |
|---|---|---|
| `cc_support_ticket` | `id` (PK), `number` (unique `^SUP-[0-9]{4}-[0-9]{6}$`), `customer_id` (ref `cc_platform_customer`), `instance_id` (nullable, ref `cc_managed_instance`), `subject`, `description`, `category` (`INCIDENT|REQUEST|QUESTION|CHANGE`), `priority` (`P1|P2|P3|P4`), `status` (`OPEN|IN_PROGRESS|WAITING_CUSTOMER|RESOLVED|CLOSED`), `assigned_to` (nullable, ref `cc_operator`), `sla_response_due_at`, `sla_resolution_due_at`, `first_response_at`, `resolved_at`, `closed_at`, `resolution_summary`, `satisfaction_score` (1..5), `satisfaction_comment`, `satisfaction_at`, `created_at`, `created_by`, `updated_at` | numérotation annuelle `SUP-AAAA-%06d` sous verrou consultatif ; SLA calculés à la création et recalculés au changement de priorité ; états SLA dérivés à la lecture (`PENDING|OVERDUE|MET|BREACHED`, global `ON_TRACK|MET|OVERDUE|BREACHED|CLOSED`) ; index liste, client, `(status, priority)`, assigné (CC-ADR-019) |
| `cc_support_ticket_event` | `id` (PK), `ticket_id` (ref `cc_support_ticket`), `event_type` (`CREATED|ASSIGNED|COMMENT|FIRST_RESPONSE|STATUS_CHANGED|PRIORITY_CHANGED|SATISFACTION_RECORDED|DIAGNOSTIC_CONSENT_GRANTED|DIAGNOSTIC_CONSENT_REVOKED|INTERVENTION_CREATED|INTERVENTION_COMPLETED|INTERVENTION_CANCELLED`), `actor_type` (`OPERATOR|SYSTEM`), `actor_id`, `body`, `metadata` (jsonb), `occurred_at` | journal chronologique du ticket ; index `(ticket_id, occurred_at ASC, id ASC)` |
| `cc_support_diagnostic_consent` | `id` (PK), `ticket_id` (ref `cc_support_ticket`), `customer_id` (ref `cc_platform_customer`), `instance_id` (ref `cc_managed_instance`), `scope` (`TELEMETRY|REGISTRY|ALL`), `reason`, `valid_from`, `valid_until`, `status` (`ACTIVE|REVOKED`), `granted_at`, `granted_by`, `revoked_at`, `revoked_reason` | `valid_until > valid_from` et `valid_until ≤ valid_from + 7 jours` ; un seul `ACTIVE` par `(ticket, instance)` ; seuls les consentements `ACTIVE` et dans la fenêtre ouvrent la lecture seule télémétrie/registry déjà reçus (CC-ADR-019) |
| `cc_support_intervention` | `id` (PK), `ticket_id` (ref `cc_support_ticket`), `instance_id` (nullable, ref `cc_managed_instance`), `kind` (`REMOTE_SESSION|ON_SITE|GUIDANCE|CONFIGURATION`), `summary`, `report`, `status` (`PLANNED|COMPLETED|CANCELLED`), `started_at`, `ended_at`, `created_at`, `created_by`, `completed_at`, `completed_by`, `cancelled_at`, `cancelled_reason` | `COMPLETED` ⇒ `report` et `ended_at` non nuls ; déclaration tracée uniquement, aucune exécution distante par le CC |
| `cc_support_article` | `id` (PK), `slug` (unique `^[a-z][a-z0-9-]{1,59}$`), `title`, `body`, `audience` (`INTERNAL|CUSTOMER`), `status` (`DRAFT|PUBLISHED|WITHDRAWN`), `created_at`, `created_by`, `published_at`, `withdrawn_at`, `withdrawn_reason` | base de connaissance ; index liste et `(audience, status)` |

États : ticket `OPEN → IN_PROGRESS|WAITING_CUSTOMER|RESOLVED` ; `IN_PROGRESS ↔ WAITING_CUSTOMER` ; `IN_PROGRESS|WAITING_CUSTOMER → RESOLVED` ; `RESOLVED → CLOSED|IN_PROGRESS` ; `CLOSED` terminal (réouverture efface `resolved_at` et `resolution_summary`). Consentement `ACTIVE → REVOKED` (expiration dérivée). Intervention `PLANNED → COMPLETED|CANCELLED`. Article `DRAFT → PUBLISHED → WITHDRAWN`. Aucune donnée ERP ; le support distant consenti est livré séparément en V16/L15 (§2.6 undecies, CC-ADR-025).

### 2.6 septies Multi-opérateurs et séparation des tâches (V12, additif)

Aucune nouvelle table : la migration `V12__operator_approvals_and_roles.sql` élargit `cc_operation` et `cc_operator_session` (CC-ADR-021).

- `cc_operation` : colonnes nullables `decided_by` (ref `cc_operator`), `decided_at`, `decision_reason`, `expires_at`, `payload_hash` (SHA-256 du JSON canonique de la demande), `payload_summary` (jsonb, résumé non secret, jamais de mot de passe ni de secret TOTP) ; contrainte `cc_operation_approval_state_check` élargie à `CANCELLED` et `EXPIRED` ; index partiel `cc_operation_pending_idx (expires_at) WHERE completed_at IS NULL AND approval_state IN ('PENDING_APPROVAL','APPROVED')`.
- `cc_operator_session` : index partiel `cc_operator_session_active_idx (operator_id, created_at) WHERE revoked_at IS NULL` pour le plafond de 5 sessions actives (`cc.security.max-sessions`, éviction de la plus ancienne avec audit `OPERATOR_SESSION_EVICTED`).
- Cycle d'approbation : `PENDING_APPROVAL → APPROVED → SUCCEEDED` (usage unique) ; `PENDING_APPROVAL → REJECTED | CANCELLED` ; `PENDING_APPROVAL | APPROVED → EXPIRED` ; contrôle simple : `NOT_REQUIRED → SUCCEEDED`, avec marqueur `SINGLE_OPERATOR` dans l'audit et `payload_summary.approvalMode` quand l'action est sensible.

### 2.6 octies Mesure continue des SLO (`slo`, V13, L12)

La migration `V13__slo_continuous_measurement.sql` crée `cc_slo_minute` (CC-ADR-022) : agrégats additifs par minute et par endpoint SLI (`health|login|heartbeat|license`) — `requests`, `errors`, histogramme `le_50`…`le_10000` + `le_inf`, `max_ms`, `updated_at` ; clé primaire `(bucket_start, endpoint)`, index `cc_slo_minute_bucket_idx`, contraintes d'endpoint et de valeurs non négatives. Rétention 35 jours, purge au vidage ; `cc_app` possède CRUD (octroi par défauts de privilèges du rôle `cc_migrator`).

### 2.6 nonies Site marchand et espace client (`portal`, V14, L13)

La migration `V14__portal_commerce.sql` crée le commerce public et étend les paiements (CC-ADR-023) :

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_portal_account` | `id`, `email_normalized` (unique), `password_hash` (BCrypt), `customer_id` (ref `cc_platform_customer`), `display_name`, `status` (`ACTIVE|DISABLED`), `last_login_at`, `created_at`, `updated_at` | un compte par client plateforme ; e-mail normalisé en minuscules ; jamais de mot de passe en clair |
| `cc_portal_session` | `id`, `account_id`, `token_hash` (SHA-256 unique), `csrf_hash` (SHA-256), `expires_at`, `revoked_at`, `created_at` | jeton brut uniquement dans le cookie `cc_portal_session` ; CSRF tourné sur `/me` |
| `cc_portal_checkout` | `id`, `account_id`, `customer_id`, `plan_id`, `plan_code`, `plan_name`, `edition_code`, `instance_name`, `currency`, `interval`, `unit_amount_minor`, `tax_rate_bp`, `quantity`, `subtotal_minor`, `tax_minor`, `total_minor`, `period_start`, `period_end`, `status` (`PENDING|COMPLETED|CANCELLED|FAILED`), `provider` (`STRIPE|MANUAL`), `provider_session_id`, `payment_url`, `payment_reference`, `subscription_id`, `invoice_id`, `instance_id`, `license_id`, `created_at`, `updated_at`, `completed_at`, `cancelled_at` | index unique partiel `(provider, provider_session_id)` ; montants figés à la création ; liens posés par le provisionnement |
| `cc_portal_payment_event` | `id`, `provider`, `event_id`, `event_type`, `checkout_id`, `status` (`PROCESSED|IGNORED|REJECTED`), `payload_hash`, `received_at` | unique `(provider, event_id)` ; idempotence des webhooks ; aucun corps complet de carte |

`cc_billing_payment.method` accepte désormais `CARD` (paiement Stripe, référence `STRIPE:<sessionId>`), en plus des méthodes manuelles.

### 2.6 decies Identité OIDC, MFA et authenticité (`oidc`, `authenticity`, V15, L14)

La migration `V15__oidc_identity_and_authenticity.sql` étend les comptes clients et crée l'identité OIDC (CC-ADR-024) :

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_portal_account` (étendu) | `mfa_totp_secret_enc`, `mfa_enabled`, `mfa_enabled_at` | secret TOTP chiffré AES-GCM (`v1:…`), jamais en clair ; MFA désactivée par défaut |
| `cc_oidc_client` | `id`, `client_id` (unique, `cc-<slug>-<8 hex>`), `name`, `client_type` (`PUBLIC|CONFIDENTIAL`), `client_secret_hash` (SHA-256, confidentiel uniquement), `edition_code`, `redirect_uris` (jsonb), `post_logout_redirect_uris` (jsonb), `scopes` (jsonb), `status` (`ACTIVE|DISABLED`), `created_by`, `created_at`, `updated_at`, `disabled_at`, `disabled_reason` | secret affiché une seule fois à la création ; redirects HTTPS ou loopback HTTP uniquement, 1–10 sans wildcard ni fragment |
| `cc_oidc_auth_code` | `id`, `code_hash` (SHA-256 unique), `client_id`, `account_id`, `redirect_uri`, `scope`, `code_challenge`, `code_challenge_method` (`S256`), `nonce`, `auth_time`, `expires_at`, `consumed_at`, `created_at` | code à usage unique, consommation atomique, PKCE S256 obligatoire |
| `cc_oidc_refresh_token` | `id`, `token_hash` (SHA-256 unique), `family_id`, `client_id`, `account_id`, `scope`, `expires_at`, `revoked_at`, `replaced_by`, `created_at` | rotation à chaque usage ; rejeu d'un jeton déjà tourné → révocation de toute la famille et audit `OIDC_REFRESH_REUSE_DETECTED` |

Aucune table propre pour l'authenticité : la vérification relit la licence en base (`licenseId`), l'historique des clés de signature et émet une assertion signée à conserver côté client jusqu'à `offlineCacheUntil`.

### 2.6 undecies Observabilité, alertes et support distant (`alerts`, `metrics`, `support` — V16, L15)

La migration `V16__observability_alerts_and_remote_support.sql` ajoute les livraisons d'alertes et la console de support distant (CC-ADR-025). Le domaine `metrics` n'a aucune table propre (jauges dérivées à la lecture).

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_alert_delivery` | `id`, `channel` (`WEBHOOK`), `alert_code`, `severity` (`INFO|WARN|CRITICAL`), `dedupe_key`, `attempt` (≥ 1), `status` (`SENT|FAILED`), `http_status`, `error`, `duration_ms`, `created_at` | historique des tentatives de livraison ; clé de déduplication `code:subjectId:severity` ; index `(dedupe_key, channel, created_at DESC)` et `(created_at DESC, id DESC)` ; aucun secret ni corps complet enregistré |
| `cc_support_remote_session` | `id`, `ticket_id` (ref `cc_support_ticket`), `customer_id` (ref `cc_platform_customer`), `instance_id` (ref `cc_managed_instance`), `subscription_id` (ref `cc_billing_subscription`), `consent_id` (ref `cc_support_diagnostic_consent`), `status` (`ACTIVE|ENDED|REVOKED|EXPIRED`), `reason`, `opened_at`, `opened_by`, `expires_at`, `ended_at`, `ended_by`, `ended_reason` | session bornée par un consentement `ALL` temporaire et un abonnement `ACTIVE` ; `expires_at = min(now + TTL, now + max TTL, consent.validUntil)` ; expiration dérivée à la lecture, révocation immédiate par le consentement ou manuelle |
| `cc_support_remote_action` | `id`, `session_id` (ref `cc_support_remote_session`), `action_type` (`VIEW_TELEMETRY|VIEW_REGISTRY|VIEW_COMMANDS|VIEW_LICENSE|REQUEST_COMMAND`), `parameters` (jsonb), `command_id` (ref `cc_command`), `outcome` (`ALLOWED|DENIED`), `denial_code`, `actor_id`, `idempotency_key`, `occurred_at` | chaque vue et chaque demande de commande est persistée, y compris les refus ; index unique partiel sur `idempotency_key` (rejeu idempotent) |

`cc_support_ticket_event.event_type` est élargi aux événements `REMOTE_SESSION_OPENED`, `REMOTE_SESSION_ENDED`, `REMOTE_SESSION_REVOKED`, `REMOTE_SESSION_EXPIRED`, `REMOTE_COMMAND_REQUESTED`. Les commandes demandées par la console passent par la liste blanche signée existante (`cc_command`, `HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY`) : aucune exécution arbitraire, aucun shell.

### 2.6 duodecies Démarrage automatique runtime (`agent-gateway`, L16 — aucune migration)

Le lot L16 (CC-ADR-026) n'ajoute **aucune migration ni table** : la chaîne Flyway restait alors V1–V16 (portée à V1–V17 par le lot L18 puis V1–V18 par le lot L19). Le bundle de `GET /control/v1/installations/current/bootstrap` est calculé à la lecture depuis `cc_managed_instance`, `cc_platform_customer`, `cc_license`, `cc_entitlement_assignment` et `cc_signing_key` ; les hashs des documents sont dérivés du JSON canonique des payloads et l'audit (`RUNTIME_BOOTSTRAP_PULLED`, `RUNTIME_BOOTSTRAP_REFUSED`) utilise le journal d'audit existant (`cc_audit_event`). Le lot L17 (CC-ADR-027) n'ajoute **aucune migration ni table** non plus : la rotation de la clé d'installation met à jour `cc_installation.public_key` et trace l'opération/audit dans `cc_operation` (type `INSTALLATION_KEY_ROTATE`, risque L2) et `cc_audit_event` (`INSTALLATION_KEY_ROTATED`) ; `keyFingerprint` est dérivé à la lecture du SPKI stocké.

### 2.6 terdecies Diagnostics de flotte du démarrage runtime (`agent-gateway`, `metrics`, `supervision` — V17, L18)

La migration `V17__fleet_bootstrap_diagnostics.sql` (CC-ADR-028) est **index-only** sur le journal d'audit existant : aucune table, colonne ou donnée nouvelle.

| Objet | Colonnes clés | Notes |
|---|---|---|
| `cc_audit_event_target_idx` | `(target_type, target_id, sequence DESC)` | accélère les filtres opérateur par cible et les jointures latérales par installation |
| `cc_audit_event_action_idx` | `(action, sequence DESC)` | accélère les compteurs et filtres par action (`RUNTIME_BOOTSTRAP_PULLED`, `RUNTIME_BOOTSTRAP_REFUSED`, `INSTALLATION_AUTH_REJECTED`) |

Le diagnostic par installation (`GET /operator/installations/{id}/bootstrap-diagnostics`) est calculé à la lecture depuis `cc_installation`, `cc_managed_instance` et `cc_audit_event` (dernier pull, dernier refus, compteurs 24 h, 20 événements récents) ; l'état (`NEVER_PULLED|HEALTHY|STALE|REFUSED|REVOKED`) est un domaine pur. Les jauges Prometheus `cc.business.runtime_bootstrap.*` et les alertes de supervision `RUNTIME_BOOTSTRAP_REFUSING`/`RUNTIME_BOOTSTRAP_STALE` réutilisent le même calcul ; aucune écriture d'audit pour la lecture.

### 2.6 quaterdecies Exploitation des clés de signature et rapport de flotte (`licensing`, `agent-gateway` — V18, L19)

La migration `V18__signing_key_rotation_policy.sql` (CC-ADR-029) est **additive** : une seule colonne `cc_signing_key.overlap_until TIMESTAMPTZ` (nullable), renseignée à la rotation (`retired_at + CC_SIGNING_KEY_ROTATION_OVERLAP`, défaut `P7D`) ; les clés retirées avant L19 gardent `NULL` (fenêtre inconnue, pas de rétroactivité). Aucune table nouvelle.

Le statut de rotation (`GET /operator/signing-keys/rotation-status`, ADMIN, lecture seule) est calculé à la lecture depuis `cc_signing_key` : âge de la clé active, état `OK|EXPIRING|EXPIRED` (domaine pur `SigningKeyRotationPolicy`, politique `CC_SIGNING_KEY_MAX_AGE`/`CC_SIGNING_KEY_EXPIRY_WARNING`), chevauchement de la dernière clé retirée (`overlap_until > now`). L'export CSV du rapport de flotte (`GET /operator/bootstrap-report`) réutilise le calcul de flotte L18 sans table propre et trace chaque export dans `cc_audit_event` (`FLEET_REPORT_EXPORTED`, cible `FLEET_REPORT/bootstrap`, métadonnées `rowCount`/`edition`).

### 2.6 quindecies Rétention et archivage d'exploitation (`retention`, `audit` — L20, aucune migration)

Le lot L20 (CC-ADR-030) n'ajoute **aucune migration ni table** : la chaîne Flyway reste à V1–V18. La purge et l'export s'appuient sur les tables et colonnes existantes ; les index d'audit V17 (`cc_audit_event_target_idx`, `cc_audit_event_action_idx`) servent les filtres d'export.

- **Purge par lots** des données périssables déjà mortes (énumération fermée `RetentionPolicy.Target`, noms de table non issus d'une entrée utilisateur, valeurs paramétrées, sous-select `ctid … limit batchSize`) : `cc_operator_login_attempt` (`attempted_at < seuil`), `cc_operator_session` et `cc_portal_session` (`coalesce(revoked_at, expires_at) < seuil`), `cc_oidc_auth_code` (`coalesce(consumed_at, expires_at) < seuil`), `cc_oidc_refresh_token` (`coalesce(revoked_at, rotated_at, expires_at) < seuil`), `cc_alert_delivery` (`created_at < seuil`). Seuil = `now - rétention` (`CC_RETENTION_LOGIN_ATTEMPT`/`SESSION`/`OIDC` défaut `P30D`, `CC_RETENTION_ALERT_DELIVERY` défaut `P90D`). Les agrégats `cc_slo_minute` restent purgés par le service SLO (rétention 35 jours) — non dupliqués.
- **Jamais purgés** : `cc_audit_event`/`cc_audit_record`, `cc_operation`, `cc_approval`, licences, entitlements, jetons d'enrôlement, clés de signature, comptes clients, abonnements, factures.
- **Statut** (`GET /operator/retention/status`, ADMIN, lecture seule) : comptage à la lecture des lignes éligibles par cible, dernière purge reprise de `cc_audit_event` (`RETENTION_PURGED`). **Purge manuelle** (`POST /operator/retention/purge`, ADMIN, L2 simple contrôle) : opération `RETENTION_PURGE` dans `cc_operation` (`payload_summary` = compteurs canoniques pour le rejeu idempotent), audit `RETENTION_PURGED` dans `cc_audit_event` (cible `RETENTION/platform`). **Purge planifiée** : audit `SYSTEM` (`actorId=retention-scheduler`) uniquement si `total > 0`.
- **Export CSV du journal d'audit** (`GET /operator/audit/export`, permission `audit.read`) : lecture seule de `cc_audit_event` par séquence croissante, colonnes `sequence,id,occurredAt,actorType,actorId,action,targetType,targetId,metadata,correlationId,prevHash,hash` (`metadata` jsonb à re-canoniser hors ligne), plafond `CC_AUDIT_EXPORT_MAX_ROWS` (défaut 10000) + `X-Report-Truncated`, rendu RFC 4180 anti-injection de formule (`AuditExportCsv`/`Csv`), chaque export tracé `AUDIT_EXPORTED` (cible `AUDIT/export`). Intégrité vérifiable hors ligne par recalcul des empreintes et du chaînage depuis GENESIS.

### 2.6 sexdecies Sauvegarde/restauration automatisées et plan de reprise (`pra`, L23 — aucune migration)

Le lot L23 (CC-ADR-033) n'ajoute **aucune migration, table ni colonne** : la chaîne Flyway reste à **V1–V20**. Le PRA est une synthèse calculée à la lecture depuis des manifestes JSON non secrets déposés sur le système de fichiers (`CC_SLO_STATUS_DIR`) par les scripts d'exploitation ; aucune donnée n'est écrite en base par les scripts de sauvegarde ou de restauration.

- **Manifeste d'archive** `cc-backup-<stamp>.json` : `createdAt`, `file`, `schemaVersion`, `auditHeadSequence` ; archive `<nom>.pgpa` et empreinte `<nom>.pgpa.sha256`.
- **Manifeste d'exécution planifiée** `backup-run-<stamp>-<pid>.json` : `runId`, `startedAt`, `finishedAt`, `status` (`OK|FAILED|LOCKED`), `exitCode`, `errorCode`, `archiveFile`, `sha256`, `sizeBytes`, `schemaVersion`, `auditHeadSequence`, `durationMs`, `checksumVerified`, `retainedArchives`, `prunedArchives`, `database`. Jamais la phrase secrète ni son chemin. Lus par `OpsStatusReader.backupRuns()` (au plus 200 fichiers, tri `startedAt` puis `runId` décroissants, dix dernières renvoyées).
- **Manifeste d'exercice de restauration** `restore-<stamp>.json` : `completedAt`, `durationSeconds`, `database`, `file`.
- **API PRA** `GET /control/v1/operator/pra/status` (session opérateur, lecture seule, aucun audit) : `state` (`NOT_CONFIGURED|DEGRADED|OK|FAILED`), `plan` (RPO 24 h, RTO 14 400 s, âge maximal d'exercice 90 jours), `backup`, `restore`, `lastRun`, `recentRuns`, `checks` (`BACKUP_FRESHNESS`, `SCHEDULED_BACKUP`, `RESTORE_DRILL`).
- **Alertes SLO** dérivées : `SLO_BACKUP_RUN_FAILED` (CRITICAL) et `SLO_BACKUP_RUN_LOCKED` (WARN), en complément de `SLO_BACKUP_MISSING`/`SLO_BACKUP_STALE`/`SLO_RESTORE_*`.

### 2.6 septdecies Client runtime, protection de clé et cache (`runtime-client`, L25 — aucune migration)

Le lot L25 (CC-ADR-035) n'ajoute **aucune migration, table ni colonne** : la chaîne Flyway reste à **V1–V20**. La protection de la clé d'installation est locale au poste ; le Control Center ne stocke ni ne reçoit de matériel privé. La politique `OS_KEYSTORE_OR_TPM` (fournisseurs acceptés, cache atomique `0600`/`0700`, jeton à usage unique `ENV_OR_FILE`) est calculée en mémoire par `RuntimeClientPolicyService` et renvoyée par `GET /control/v1/operator/runtime-client/policy` et dans `EnrollResponse.clientPolicy`. L'état `client-state.json` (installation, instance, client, édition, environnement, clé publique, empreinte SHA-256 SPKI, descripteur de coffre, liaison, chemin de cache) et le cache `runtime-cache.json` (documents publics signés, clés publiques, `lastIssuedAt`) vivent sur le poste, hors base ; aucun jeton d'enrôlement, aucune clé privée et aucun secret de signature n'y figurent. La rotation de clé continue d'utiliser `cc_installation.public_key` et les audits existants (`INSTALLATION_KEY_ROTATED`) ; aucun champ L25 en base.

### 2.6 octodecies mTLS agents et cycle de vie PKI (`agent-pki`, V20, L26)

Le lot L26 (CC-ADR-036) livre la migration additive **V20** ; la chaîne Flyway passe à **V1–V20**.

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_agent_certificate` | `id`, `installation_id` (ref `cc_installation`), `serial_number` (unique), `subject_dn`, `public_key_spki` (base64 DER EC P-256), `certificate_pem`, `fingerprint_sha256`, `status` (`ACTIVE|REVOKED|EXPIRED`), `issued_at`, `expires_at`, `revoked_at`, `revocation_reason`, `created_at` | index `(installation_id, issued_at DESC)` ; index partiel unique `cc_agent_certificate_active_idx` : **un seul `ACTIVE` par installation** ; index `fingerprint_sha256` pour la relecture à chaque requête mTLS |

- La clé privée de la CA et celle du certificat serveur ne sont **jamais** en base, ni dans un export, ni dans une sauvegarde SQL : elles vivent dans le répertoire PKI protégé (`ca.key` `0600`, répertoire `0700`, CC-ADR-036 D-L26-01). Seuls la clé publique SPKI, le PEM émis et l'empreinte SHA-256 transitent.
- Une nouvelle émission pour une installation passe l'ancien certificat `ROTATED` (statut `REVOKED` + motif) dans la même transaction ; la révocation opérateur écrit `REVOKED`/`OPERATOR`, `revoked_at` et le motif 8–500 caractères.
- Aucun CRL ni OCSP : la révocation est immédiate parce que chaque requête mTLS relit le certificat par empreinte et exige `ACTIVE` (statut d'installation et d'instance vérifiés au même point).
- L'expiration est évaluée à la lecture (`expires_at`, `notBefore`/`notAfter` du certificat) ; le statut `EXPIRED` est une valeur de modélisation, aucune tâche ne réécrit la ligne sans la révocation ou la rotation.

### 2.6 novodecies Facturation avancée : TVA/CGV, avoirs, relances, multi-devise, export comptable (`billing`, V21, L27)

Le lot L27 (CC-ADR-037) livre la migration additive **V21** (`V21__billing_advanced.sql`) ; la chaîne Flyway passe à **V1–V21**.

| Table / colonne | Colonnes clés | Notes |
|---|---|---|
| `cc_billing_invoice.cgv_version` | colonne `TEXT` nullable ajoutée | version des CGV acceptée à l'émission (défaut `CC_BILLING_CGV_VERSION` = `2026.1`) ; figée dans l'audit `BILLING_INVOICE_ISSUED` ; mention TVA calculée à la lecture (`TVA <taux> % : <montant> <devise>`) |
| `cc_billing_credit_note` | `id` (PK), `number` (unique `AV-AAAA-%06d`), `invoice_id` (ref `cc_billing_invoice`), `customer_id`, `edition_code` (nullable), `currency`, `subtotal_minor` (> 0), `tax_rate_bp`, `tax_minor`, `total_minor` (> 0), `reason`, `issued_at`, `issued_by` | avoirs numérotés par année et séquence (`AV-AAAA-%06d`), `CHECK (total_minor = subtotal_minor + tax_minor)`, TVA recalculée `HALF_UP` au taux de la facture ; plafond cumulé : `paid + credited ≤ total`, un avoir n'est émis que sur facture `ISSUED`, jamais sur `DRAFT`, `PAID` ou `VOID` ; index `(issued_at DESC, id DESC)` et `(invoice_id)` |
| `cc_billing_reminder` | `id` (PK), `invoice_id` (ref `cc_billing_invoice`), `level` (`1..3`), `trigger_type` (`AUTOMATIC|MANUAL`), `reason`, `created_at`, `created_by` (nullable pour `SYSTEM`) | `UNIQUE (invoice_id, level)` : un seul rappel par niveau et par facture ; éligibilité `ISSUED`, échéance strictement passée, solde net > 0 ; niveaux manuels séquentiels, niveaux automatiques selon `CC_BILLING_DUNNING_DAYS` (défaut `7,14,30`) ; index `(invoice_id, created_at)` |

- **Règles de domaine pures** (`billing/domain`): `VatRules` (mention TVA, validation version CGV 1–20 caractères, pas vide), `CreditNoteRules` (reste à avoir, plafond, statut éligible), `DunningRules` (éligibilité, prochain niveau, niveaux dus selon jours de retard), `MultiCurrencyRules` (devise de paiement identique à la facture, plage d'export ≤ 366 jours), `AccountingExportCsv` (en-tête fixe, RFC 4180, CRLF, neutralisation des préfixes de formule).
- **Export comptable** : `GET /control/v1/operator/billing/accounting-export?from=&to=&currency=` en lecture seule (`read`), lignes factures émises/payées (`entryDate` = date d'émission UTC), avoirs (montants négatifs) et paiements (`totalMinor` positif, référence `METHOD[:reference]`), tri déterministe (devise, date, type, numéro), plafond `CC_BILLING_ACCOUNTING_EXPORT_MAX_ROWS` (défaut `10000`) avec `X-Report-Truncated`, empreinte `X-Export-SHA256`, `Content-Disposition: attachment`, `Cache-Control: no-store`, audit `OPERATOR ACCOUNTING_EXPORT_GENERATED` (cible `BILLING`/`accounting-export`, période, devise, lignes, troncature, empreinte). Aucune donnée comptable client, aucune écriture hors base admin du CC.

### 2.7 Opérations, approbations, audit (`operations`, `audit`)

| Table | Colonnes clés | Notes |
|---|---|---|
| `cc_operation` | `id`, `operation_type`, `target_type`, `target_id`, `requested_by`, `requested_at`, `reason`, `risk_level` (`L0|L1|L2|L3`), `approval_state`, `execution_state`, `idempotency_key` (unique), `expires_at`, `result_reference`, `correlation_id`, `created_at`, `updated_at`, `decided_by` (ref `cc_operator`, V12), `decided_at`, `decision_reason`, `payload_hash`, `payload_summary` (jsonb) | états : `DRAFT → PENDING_APPROVAL → APPROVED → DISPATCHED → ACKNOWLEDGED → RUNNING → SUCCEEDED|FAILED|EXPIRED|CANCELLED` ; contrainte `approval_state` élargie en V12 à `CANCELLED` et `EXPIRED` ; index partiel `cc_operation_pending_idx` (CC-ADR-021) |
| `cc_approval` | `id`, `operation_id`, `approver_id`, `decision` (`APPROVED|REJECTED`), `decided_at`, `comment` | pilote mono-opérateur : approbation = step-up TOTP + raison, tracée ici ; double contrôle dès 2e opérateur |
| `cc_audit_record` | `id`, `sequence` (bigint), `occurred_at`, `actor_type` (`OPERATOR|AGENT|SYSTEM`), `actor_id`, `action`, `target_type`, `target_id`, `outcome` (`SUCCESS|DENIED|FAILURE`), `reason`, `correlation_id`, `source` (`UI|API|AGENT|CLI`), `policy_context` (jsonb), `metadata` (jsonb), `prev_hash`, `hash` | append-only ; `hash = SHA-256(canonical_json(prev_hash, …))` ; ancrage périodique à figer en L3.3 |
| `cc_alert` (différé) | `id`, `type`, `severity`, `status`, `instance_id`, `created_at` | phase 6+ |

## 3. Règles d'intégrité et d'accès

- Aucune suppression physique des licences, entitlements, opérations, audit ; `ARCHIVED`/`REVOKED` uniquement. Seules exceptions documentées : purge de rétention des données périssables déjà mortes (L20, CC-ADR-030 — `cc_operator_login_attempt`, `cc_operator_session`/`cc_portal_session` closes, `cc_oidc_auth_code`/`cc_oidc_refresh_token` morts, `cc_alert_delivery` anciennes, par lots bornés et auditée) et purge des agrégats `cc_slo_minute` au-delà de 35 jours par le service SLO (CC-ADR-022) ; `cc_instance_heartbeat` reste à rétention courte.
- Un seul `entitlement_assignment` `ASSIGNED` actif par `instance_id` à un instant donné (contrainte d'exclusion ou index partiel + transaction).
- Un seul jeton `consumed_at IS NULL` utilisable : consommation atomique par `UPDATE … WHERE consumed_at IS NULL`.
- `document_hash` = SHA-256 du document signé canonique ; les documents sont relisibles à l'identique pour audit.
- Contrôles d'accès applicatifs : chaque requête opérateur passe par le module `access` (permission requise par route) ; les endpoints agents sont scopés par `installation_id` issu de la session mTLS/signature, jamais d'un paramètre client.
- Rétention : audit ≥ 1 an (à confirmer), secrets jamais stockés en clair.

## 4. Évolution (hors pilote)

`remote_agent` (identité d'agent étendue), `deployment`, `notification` — tables ajoutées par lots, jamais par refonte (expand/contract). (`command` est livré en V5 via `cc_command`/`cc_command_event`, CC-ADR-012 ; `registry` et `releases` sont livrés en V6 via `cc_installation_registry`, `cc_installation_component`, `cc_component_governance`, `cc_release_manifest`, `cc_release_event`, CC-ADR-013 ; la supervision L8 est une vue dérivée sans table, CC-ADR-014 ; la facturation L9.1 est livrée en V7 via `cc_billing_plan`, `cc_billing_subscription`, `cc_billing_invoice`, `cc_billing_payment`, CC-ADR-015 ; le durcissement L10 est livré en V8 par élargissement de `cc_signing_key` (`private_key_pkcs8_enc`, contrainte de présence), CC-ADR-016 ; l'identité L10.1 est livrée en V9 par élargissement de `cc_operator` et `cc_signing_key`, CC-ADR-017 ; le Marketplace L9.2 est livré en V10 via `cc_marketplace_publisher`, `cc_marketplace_listing`, `cc_marketplace_version`, `cc_marketplace_grant`, CC-ADR-018 ; le Support L9.3 est livré en V11 via `cc_support_ticket`, `cc_support_ticket_event`, `cc_support_diagnostic_consent`, `cc_support_intervention`, `cc_support_article`, CC-ADR-019 ; le multi-opérateurs L11 est livré en V12 par élargissement de `cc_operation` et index partiel de `cc_operator_session`, CC-ADR-021 ; la mesure continue des SLO L12 est livrée en V13 via `cc_slo_minute`, CC-ADR-022 ; le site marchand L13 est livré en V14 via `cc_portal_account`, `cc_portal_session`, `cc_portal_checkout`, `cc_portal_payment_event` et l'extension de `cc_billing_payment.method`, CC-ADR-023 ; l'identité OIDC, la MFA portail et l'authenticité L14 sont livrées en V15 par élargissement de `cc_portal_account` (`mfa_totp_secret_enc`, `mfa_enabled`, `mfa_enabled_at`) et création de `cc_oidc_client`, `cc_oidc_auth_code`, `cc_oidc_refresh_token`, CC-ADR-024 ; l'observabilité, les alertes et le support distant L15 sont livrés en V16 via `cc_alert_delivery`, `cc_support_remote_session`, `cc_support_remote_action` et l'élargissement des événements de `cc_support_ticket_event`, CC-ADR-025 ; le démarrage automatique runtime L16 est livré sans migration V17 (bundle calculé à la lecture, CC-ADR-026) ; les diagnostics de flotte L18 sont livrés en V17 par deux index de lecture sur `cc_audit_event` (`cc_audit_event_target_idx`, `cc_audit_event_action_idx`), sans table ni donnée nouvelle, CC-ADR-028 ; l'exploitation des clés de signature et le rapport de flotte L19 sont livrés en V18 par l'ajout de `cc_signing_key.overlap_until` (nullable), sans table nouvelle, CC-ADR-029 ; la rétention et l'archivage d'exploitation L20 sont livrés sans migration (V1–V18) par la purge planifiée par lots des données périssables déjà mortes et l'export CSV audité du journal d'audit, sans table ni colonne nouvelle, CC-ADR-030 ; l'ancrage signé du journal d'audit L21 est livré en V19 via `cc_audit_anchor` (ancre immuable chaînée depuis GENESIS, signée Ed25519 par la clé active, index `created_at DESC`), CC-ADR-031 ; le coffre de secrets L22 est livré sans migration (V1–V19) par des références opaques `file:`/`env:` et la rotation en ligne auditée des clés (idempotence portée par `cc_operation`, aucun secret stocké en clair), CC-ADR-032 ; la supervision externe L24 est livrée sans migration (V1–V19) par une sonde hors processus et des manifestes JSON non secrets `external-probe-*.json` lus à la demande, sans table ni colonne nouvelle, CC-ADR-034 ; le mTLS agents et le cycle de vie PKI L26 est livré en V20 via `cc_agent_certificate` (certificat par installation, index partiel unique d'un seul `ACTIVE`, empreinte SHA-256 relue à chaque requête, révocation immédiate, aucune clé privée en base), CC-ADR-036 ; la facturation avancée L27 est livrée en V21 via `cc_billing_credit_note`, `cc_billing_reminder` et la colonne `cc_billing_invoice.cgv_version`, CC-ADR-037.)
