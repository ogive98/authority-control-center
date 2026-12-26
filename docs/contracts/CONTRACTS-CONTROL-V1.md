# CONTRATS `/control/v1` — proposition Gate 1

- **Date** : 2026-12-26 (v0.18.0-draft — Diagnostics de flotte du démarrage runtime L18, CC-ADR-028 : migration V17 index-only sur `cc_audit_event`, endpoint opérateur en lecture seule `GET /operator/installations/{id}/bootstrap-diagnostics` (état `NEVER_PULLED|HEALTHY|STALE|REFUSED|REVOKED`, dernier pull/refus, cache hors ligne, compteurs 24 h, événements récents, aucun secret), filtres serveur `targetType`/`targetId`/`action` du journal d'audit (`400 CC.VALIDATION_FAILED` sur valeurs invalides), jauges Prometheus `cc.business.runtime_bootstrap.*` et alertes de supervision `RUNTIME_BOOTSTRAP_REFUSING`/`RUNTIME_BOOTSTRAP_STALE` ; v0.17.0-draft — Intégration cliente du démarrage runtime L17, CC-ADR-027 : réponse d'enrôlement liée `edition`/`environment`, `keyFingerprint` SHA-256 SPKI dans la vue opérateur des installations, rotation de la clé d'installation `POST /operator/installations/{id}/rotate-key` (opération `INSTALLATION_KEY_ROTATE` L2, audit `INSTALLATION_KEY_ROTATED`, idempotence), client runtime de référence et preuves Gate 6, aucun schéma nouveau ; v0.16.0-draft — Démarrage automatique runtime L16, CC-ADR-026 : `GET /control/v1/installations/current/bootstrap` authentifié par signature d'installation, bundle Ed25519 liant installation/instance/client/licence/entitlement et fenêtres `refreshAfter`/`offlineCacheUntil`, audit `RUNTIME_BOOTSTRAP_PULLED`/`RUNTIME_BOOTSTRAP_REFUSED`, aucun schéma nouveau ; v0.15.0-draft — Observabilité et support distant L15, CC-ADR-025 : scrape Prometheus dédié à jeton Bearer, jauges métier/SLO, canaux d'alerte `LOG`/`WEBHOOK` signés HMAC avec relances/déduplication et alerte de test, console de support distant sous abonnement actif et consentement `ALL` temporaire (`cc_alert_delivery`, `cc_support_remote_session`, `cc_support_remote_action`) ; v0.14.0-draft — Identité et authenticité L14, CC-ADR-024 : fournisseur OIDC/OAuth2 (Authorization Code + PKCE S256, JWKS EdDSA, userinfo, révocation, refresh rotatifs avec révocation de famille), registre opérateur des clients OIDC, MFA TOTP et sessions portail, vérification publique d'authenticité avec assertion et cache hors ligne signé ; v0.13.0-draft — Site marchand public et espace client L13, CC-ADR-023 ; v0.12.0-draft — Mesure continue des SLO L12, CC-ADR-022 : échantillonnage des 4 SLI, agrégats conservateurs par minute (V13 `cc_slo_minute`), `GET /operator/slo/overview` (fenêtres 1h/24h/7d/28d), statuts sauvegarde/restauration et alertes, ETag conditionnel sur deux lectures stables ; v0.11.0-draft — Multi-opérateurs et séparation des tâches L11, CC-ADR-021 : matrice de permissions, `audit.read`, double contrôle des actions sensibles, approbations, changement de rôles, sessions plafonnées et révocation ciblée ; v0.10.0-draft — Support L9.3 : tickets et SLA dérivés, affectation/statuts/satisfaction, diagnostic sous consentement temporaire, interventions, documentation, historique client, tableau de bord ; v0.9.0-draft — Marketplace L9.2 : éditeurs, fiches, versions revues et certifiées, manifeste de version signé Ed25519, catalogue opérateur, droits par client/instance, catalogue agent filtré par édition et compatibilité ; v0.8.0-draft — identité R-21 : administration des opérateurs, mot de passe obligatoire, rotation de la paire Ed25519 et de `CC_MFA_ENCRYPTION_KEY`, historique public des clés ; v0.7.0-draft : facturation autonome séparée du métier ERP : offres, abonnements, factures, encaissements manuels, tableau de bord ; v0.6.0-draft : supervision en lecture seule : connexions, commandes, opérations, alertes calculées ; v0.5.0-draft : registry par contrat, manifestes de release signés)
- **Spec machine** : `control-v1.openapi.yaml` (OpenAPI 3.1, versionnée dans le dépôt, test de dérive en CI au lot L3.3/L4.1).
- **Base** : `/control/v1`. Compatibilité **N/N-1** (ajouts additifs uniquement, dépréciation annoncée). Aucun legacy (CC-ADR-009).

## 1. Conventions

- **Erreurs** : RFC 9457 `application/problem+json`, `type` = `urn:authority-cc:problem:<kind>`, `code` stable (`CC.SESSION_REQUIRED`, `CC.STEP_UP_REQUIRED`, `CC.ENROLLMENT_TOKEN_INVALID`, `CC.INSTALLATION_REVOKED`, `CC.INSTALLATION_UNKNOWN`, `CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, `CC.SIGNATURE_INVALID`, `CC.SIGNATURE_TIMESTAMP_SKEW`, `CC.IDEMPOTENCY_REQUIRED`, `CC.COMMAND_EXPIRED`, `CC.NOT_FOUND`, `CC.CONFLICT`, `CC.VALIDATION_FAILED`, `CC.RATE_LIMITED`, `CC.PASSWORD_CHANGE_REQUIRED`, `CC.OPERATOR_DISABLED`, `CC.FORBIDDEN`, `CC.APPROVAL_UNAVAILABLE`, `CC.APPROVAL_EXPIRED`, `CC.APPROVAL_REJECTED`, `CC.APPROVAL_CANCELLED`, `CC.APPROVAL_PAYLOAD_MISMATCH`, `CC.APPROVAL_FORBIDDEN`…), `traceId`, `instance`, `status`, `title`, `detail` (sans secret).
- **Corrélation** : en-tête `X-Request-Id` accepté ou généré ; renvoyé dans la réponse et inscrit dans l'audit (`correlation_id`).
- **Idempotence** : `Idempotency-Key` obligatoire sur les POST opérateur sensibles ; rejeu d'une clé connue → même résultat sans double effet.
- **Pagination** : curseur `?cursor=…&limit=…` (défaut 25, max 100), réponse `{ items, nextCursor }`. Jamais de liste non bornée.
- **Horodatage** : ISO 8601 UTC. Fenêtre de décalage tolérée ±5 min pour les requêtes agent ; l'horloge serveur fait foi.
- **Auth opérateur** : session cookie `cc_session` (HttpOnly, SameSite=Strict, Secure en prod) + en-tête CSRF ; step-up TOTP (`X-Step-Up-Code` ou champ `stepUpCode` selon route) pour `create`/`revoke`.
- **En-têtes de sécurité** (lot L10, CC-ADR-016 ; sans changement de contrat d'API) : toute réponse de l'API porte `Content-Security-Policy` (`default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'; object-src 'none'`), `Referrer-Policy: no-referrer`, `Permissions-Policy: camera=(), microphone=(), geolocation=()`, `X-Content-Type-Options: nosniff` ; le frontal nginx ajoute `X-Frame-Options: DENY` et `Strict-Transport-Security`.
- **Limitation par IP** (lot L10) : les `POST` de `/control/v1/operator/auth/` sont limités par adresse IP (défaut 10 requêtes par 60 s, configuration serveur) ; au-delà : `429` `CC.RATE_LIMITED` avec en-tête `Retry-After`. L'adresse du client est celle transmise par le proxy (`X-Forwarded-For`) lorsque le service est déployé derrière celui-ci.
- **ETag conditionnel** (lot L12, CC-ADR-022) : `GET /control/v1/operator/editions` et `GET /control/v1/operator/me` renvoient un `ETag` et `304 Not Modified` sur `If-None-Match` ; les réponses dynamiques (SLO, supervision, listes) n'émettent pas d'ETag.
- **Auth agent** : mTLS (certificat d'installation émis à l'enrôlement) + signature de requête Ed25519 : message = `METHOD\npathWithQuery\ntimestampMs\nsha256hex(rawBody)`, en-têtes `X-Installation-Id`, `X-Request-Timestamp`, `X-Request-Signature` ; clé publique enregistrée à l'enrôlement. (Au tout premier pas L4.1, l'enrôlement est authentifié par le seul jeton à usage unique + clé publique fournie ; mTLS complet en L6.1.)

## 2. Endpoints du pilote

### Public / clé publique

| Méthode | Chemin | Auth | Objet |
|---|---|---|---|
| GET | `/control/v1/keys/license` | aucune | `{ algorithm: "ed25519", keyId, publicKey (SPKI base64) }` pour vérifier les documents |
| GET | `/control/v1/keys/release` | aucune | Alias de `/keys/license` pour vérifier les manifestes de release (même clé, même réponse) |
| GET | `/control/v1/keys/history` | aucune | Historique public des clés Ed25519 : `[{ keyId, algorithm, publicKey, status (ACTIVE\|RETIRED), createdAt, retiredAt }]` (une seule clé `ACTIVE`, les précédentes restent publiées pour vérifier les documents émis avant rotation) |

### Agent (instance → CC, sortant)

| Méthode | Chemin | Auth | Objet |
|---|---|---|---|
| POST | `/control/v1/installations/enroll` | jeton d'enrôlement à usage unique + clé publique | Crée l'installation liée à l'instance/jeton ; retourne `installationId`, `instanceId`, `client { id, name }`, `edition`, `environment` (L17), certificat si mTLS activé ; aucune clé privée |
| POST | `/control/v1/installations/heartbeat` | signature requête (+ mTLS L6.1) | Met à jour `last_seen_at`, version, santé, décalage ; retourne l'état courant (statut licence) |
| GET | `/control/v1/installations/current/license` | signature requête | Licence signée courante `{ state, document | null }` (`state` ∈ `ACTIVE|GRACE|EXPIRED|REVOKED|NONE`) |
| GET | `/control/v1/installations/current/entitlements` | signature requête | Affectation d'entitlement signée courante `{ assignment | null }` — document servi uniquement quand l'état dérivé est `ACTIVE` (`ASSIGNED`, `effectiveFrom ≤ now < expiresAt`), sinon `null` |
| GET | `/control/v1/installations/current/bootstrap` | signature requête | Bundle signé de démarrage automatique (L16) : identité installation/instance/client, `license {state, document}`, `entitlement {state, assignmentId, document}`, clé publique `signing` et `bundle` Ed25519 v1 (`payload` lié + `licenseDocumentHash`/`entitlementDocumentHash` optionnels, `issuedAt`, `refreshAfter`, `offlineCacheUntil`) ; `Cache-Control: no-store` ; instance/client inactif → `403 CC.INSTANCE_INACTIVE`/`CC.CUSTOMER_INACTIVE` |
| POST | `/control/v1/installations/telemetry` | signature requête | Télémétrie passive fermée `{ appVersion, health, collectedAt, components?, metrics?, clockSkewMs? }` → `{ status, receivedAt, health }` ; champs inconnus, composants/métriques invalides ou `collectedAt` hors fenêtre ±5 min → 400 |
| GET | `/control/v1/installations/current/commands` | signature requête | Tire les commandes de l'installation : `{ commands: [{ commandId, commandType, issuedAt, expiresAt, document }] }` (≤ 20, `ISSUED → DELIVERED`, redélivrance jusqu'à expiration) |
| POST | `/control/v1/installations/current/commands/{commandId}/result` | signature requête | Rend le résultat fermé `{ status: SUCCEEDED|FAILED, summary?, data? }` → `{ commandId, status, completedAt, replayed, result }` ; identique rejoué = 200, différent = 409, expirée = 409 `CC.COMMAND_EXPIRED`, non livrée = 409 |
| POST | `/control/v1/installations/registry` | signature requête | Déclaration **fermée** du registre de composants : `{ collectedAt, components: [{ key, version }] }` (1..100, clés uniques, version semver) → `{ status: "RECORDED", receivedAt, components }` ; remplace l'instantané de l'installation ; champs inconnus/dupliqués/hors fenêtre ±5 min → 400 |
| GET | `/control/v1/installations/current/release` | signature requête | Manifeste de release signé applicable à l'édition de l'instance, paramètre `channel` ∈ `STABLE|BETA` (défaut `STABLE`) → `{ channel, edition, release: { manifestId, version, channel, edition, releasedAt, documentHash, document } | null }` ; jamais de manifeste révoqué |
| GET | `/control/v1/installations/current/marketplace` | signature requête | Catalogue Marketplace de l'instance (paramètres optionnels `category`, `appVersion` semver) → `{ edition, generatedAt, items[{ listingId, code, name, category, summary, editionCode, publisherCode, publisherKind, versionId, version, minAppVersion, maxAppVersion, artifactName, artifactSha256, artifactSizeBytes, releaseNotes, publishedAt, keyId, documentHash, document }] }` ; fiches `PUBLISHED` d'éditeurs `ACTIVE`, applicables à l'édition, couvertes par un droit `ACTIVE` non expiré, version publiée la plus récente compatible ; sans droit → `items: []` ; audit `MARKETPLACE_PULLED` |

### Opérateur (interne, `/control/v1/operator/**`)

| Méthode | Chemin | Auth | Objet |
|---|---|---|---|
| POST | `/control/v1/operator/auth/login` | — | Mot de passe → `{ mfaRequired, mfaToken }` |
| POST | `/control/v1/operator/auth/mfa/verify` | défi MFA | Code TOTP → session cookie + CSRF |
| POST | `/control/v1/operator/auth/recovery` | — | Clé de secours → session + nouveau lot de 3 clés (affiché une fois) |
| POST | `/control/v1/operator/auth/logout` | session | Révoque la session |
| POST | `/control/v1/operator/auth/password` | session (drapeau de changement obligatoire toléré) | Change le mot de passe de l'opérateur courant (`currentPassword`, `newPassword` 12..200, CSRF) → `204` ; autre session révoquée, session courante conservée ; `401 CC.INVALID_CREDENTIALS` si le mot de passe actuel est faux ; lève le drapeau `mustChangePassword` |
| GET | `/control/v1/operator/me` | session | Opérateur courant + permissions (drapeau `mustChangePassword` inclus) ; **seules** routes accessibles avec le drapeau actif : `/me`, `/auth/password`, `/auth/logout` — sinon `403 CC.PASSWORD_CHANGE_REQUIRED` |
| GET | `/control/v1/operator/operators` | session ADMIN | Liste des opérateurs : `{ id, email, displayName, roles, status (ACTIVE\|DISABLED), mustChangePassword, createdAt, passwordChangedAt, disabledAt, disabledReason, activeSessions }` |
| POST | `/control/v1/operator/operators` | session ADMIN + step-up + `Idempotency-Key` | Crée un opérateur (L2, `OPERATOR_CREATE`) : e-mail minuscule validé, `displayName` 1..120, rôles ⊆ {`OPERATOR`,`ADMIN`,`AUDITOR`}, mot de passe temporaire 12..200, `mustChangePassword=true`, secret TOTP + lot de 3 clés de secours **affichés une seule fois** ; rejeu → vue sans secrets ; e-mail déjà pris → `409` |
| POST | `/control/v1/operator/operators/{id}/disable` | session ADMIN + step-up + `Idempotency-Key` | Désactive un opérateur (L2, `OPERATOR_DISABLE`), motif obligatoire ; révoque toutes ses sessions ; `409` si soi-même, déjà désactivé ou dernier administrateur actif |
| POST | `/control/v1/operator/operators/{id}/enable` | session ADMIN + step-up + `Idempotency-Key` | Réactive un opérateur `DISABLED` (L2, `OPERATOR_ENABLE`) ; `409` s'il est déjà actif |
| POST | `/control/v1/operator/operators/{id}/reset-password` | session ADMIN + step-up + `Idempotency-Key` | Réinitialise le mot de passe (`newPassword` 12..200, motif) : L2, `OPERATOR_PASSWORD_RESET` ; `mustChangePassword=true`, toutes les sessions révoquées |
| POST | `/control/v1/operator/operators/{id}/reset-totp` | session ADMIN + step-up + `Idempotency-Key` | Réinitialise le TOTP (motif) : L2, `OPERATOR_TOTP_RESET` ; nouveau secret + nouveau lot de 3 clés de secours affichés une seule fois, clés de secours non utilisées consommées, sessions révoquées ; rejeu sans secrets |
| POST | `/control/v1/operator/operators/{id}/revoke-sessions` | session ADMIN + step-up + `Idempotency-Key` | Révoque toutes les sessions de l'opérateur (L2, `OPERATOR_REVOKE_SESSIONS`) → `{ operatorId, revokedSessions }` ; rejeu → même décompte ; `202` en double contrôle |
| POST | `/control/v1/operator/operators/{id}/roles` | session ADMIN + step-up + `Idempotency-Key` | Change les rôles d'un opérateur (L1 ou L3 si admin touché, `OPERATOR_ROLES_CHANGE`, motif) → vue opérateur ; `409` si rôles identiques, si l'on modifie ses propres rôles ou si le dernier administrateur actif perd `ADMIN` ; `202` en double contrôle |
| GET | `/control/v1/operator/operators/{id}/sessions` | session ADMIN | Sessions actives de l'opérateur, de la plus ancienne à la plus récente : `[{ sessionId, createdAt, expiresAt, ipAddress, userAgent, current }]` |
| POST | `/control/v1/operator/operators/{id}/sessions/{sessionId}/revoke` | session ADMIN + step-up + `Idempotency-Key` | Révoque une session ciblée (L2, `OPERATOR_SESSION_REVOKE`, contrôle simple, motif) → `{ operatorId, sessionId }` ; `404` si session inactive ; audit `OPERATOR_SESSION_REVOKED` |
| GET | `/control/v1/operator/approvals` | session ADMIN | Demandes d'approbation paginées (`state` ∈ `PENDING_APPROVAL\|APPROVED`, défaut `PENDING_APPROVAL`, curseur `requestedAt\|id`, `limit` 1..100 défaut 25) : `{ items[{ operationId, operationType, targetType, targetId, requestedBy, requestedAt, reason, riskLevel, approvalState, executionState, expiresAt, decidedBy, decidedAt, decisionReason, payloadSummary }], nextCursor }` |
| GET | `/control/v1/operator/approvals/{operationId}` | session ADMIN | Détail d'une demande d'approbation (expiration paresseuse) |
| POST | `/control/v1/operator/approvals/{operationId}/approve` | session ADMIN (distinct du demandeur et de la cible) + step-up + `Idempotency-Key` | Approuve une demande `PENDING_APPROVAL` (motif 8..500) → vue d'approbation ; `403 CC.APPROVAL_FORBIDDEN` si demandeur ou cible ; `409 CC.APPROVAL_EXPIRED` si échue ; rejeu par le même approbateur → même vue |
| POST | `/control/v1/operator/approvals/{operationId}/reject` | session ADMIN (distinct du demandeur et de la cible) + step-up + `Idempotency-Key` | Rejette une demande `PENDING_APPROVAL` → `REJECTED`, `CANCELLED` ; audit `APPROVAL_REJECTED` |
| POST | `/control/v1/operator/approvals/{operationId}/cancel` | session (demandeur uniquement) + `Idempotency-Key` | Annule sa propre demande en attente → `CANCELLED` ; `403 CC.APPROVAL_FORBIDDEN` pour un autre opérateur |
| GET | `/control/v1/operator/signing-keys` | session ADMIN | Historique des clés de signature : `[{ keyId, algorithm, publicKey, status (ACTIVE\|RETIRED), createdAt, retiredAt }]` |
| POST | `/control/v1/operator/signing-keys/rotate` | session ADMIN + step-up + `Idempotency-Key` | Retire la clé `ACTIVE` et génère une nouvelle paire Ed25519 (L3, `SIGNING_KEY_ROTATE`, cible `SIGNING_KEY`, motif) → `{ newKeyId, algorithm, publicKey, status, createdAt, previousKeyId }` ; rejeu → même vue sans nouvelle rotation |
| POST | `/control/v1/operator/customers` | session + step-up | Crée un client |
| GET | `/control/v1/operator/customers` | session | Liste paginée |
| GET | `/control/v1/operator/customers/{id}` | session | Détail client + tenants |
| POST | `/control/v1/operator/customers/{id}/tenants` | session + step-up | Ajoute un tenant de référence (opération L1) |
| POST | `/control/v1/operator/customers/{id}/status` | session + step-up | Change le statut du client `ACTIVE ↔ DISABLED` (opération L2 ; 409 si statut identique) |
| POST | `/control/v1/operator/instances` | session + step-up | Crée une instance (`PENDING`) |
| GET | `/control/v1/operator/instances` | session | Liste paginée |
| GET | `/control/v1/operator/instances/{id}` | session | Détail instance + installations (dont `keyFingerprint` = SHA-256 hex SPKI de la clé d'installation, L17) + jetons (statut `EXPIRED` dérivé) |
| POST | `/control/v1/operator/instances/{id}/status` | session + step-up | Change le statut de l'instance `ACTIVE ↔ DISABLED` (opération L2 ; `REVOKED` terminal, `ACTIVE` refusé depuis `PENDING`) |
| POST | `/control/v1/operator/instances/{id}/enrollment-tokens` | session + step-up | Jeton à usage unique (réponse : `token` en clair **une fois**, jamais de hash) |
| POST | `/control/v1/operator/instances/{id}/enrollment-tokens/{tokenId}/revoke` | session + step-up | Révoque un jeton actif non expiré |
| POST | `/control/v1/operator/licenses` | session + step-up + `Idempotency-Key` | Émet une licence signée (droit seul) |
| GET | `/control/v1/operator/licenses` / `/{id}` | session | Liste paginée / détail + événements + document signé |
| POST | `/control/v1/operator/licenses/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque la licence |
| GET | `/control/v1/operator/entitlements` | session | Liste paginée des affectations (filtres `edition`, `instanceId`) |
| POST | `/control/v1/operator/entitlements` | session + step-up + `Idempotency-Key` | Affecte un entitlement signé (remplace l'affectation vivante précédente, version suivante) |
| GET | `/control/v1/operator/entitlements/{id}` | session | Détail + modules, limites, événements, document signé |
| POST | `/control/v1/operator/entitlements/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque l'affectation |
| POST | `/control/v1/operator/installations/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque l'installation |
| POST | `/control/v1/operator/installations/{id}/rotate-key` | session + step-up + `Idempotency-Key` | Rotation de la clé d'installation (L17) : corps `{ publicKey (Ed25519 SPKI ≤ 512), reason (8..500) }`, installation `ACTIVE` seulement ; opération `INSTALLATION_KEY_ROTATE` (L2), audit `INSTALLATION_KEY_ROTATED` (`keyFingerprint`, `previousKeyFingerprint`), rejeu idempotent ; `400 CC.VALIDATION_FAILED` clé invalide, `409 CC.CONFLICT` installation inactive ou clé identique |
| GET | `/control/v1/operator/instances/{id}/telemetry` | session (`read`) | Télémétrie par installation de l'instance : `{ instanceId, staleAfterSeconds, offlineAfterSeconds, generatedAt, installations[{ installationId, freshness, lastContactAt, ageSeconds, telemetry? }] }` (`FRESH ≤ staleAfter`, `STALE ≤ offlineAfter`, sinon `OFFLINE`, `NONE` sans contact) |
| GET | `/control/v1/operator/commands` | session (`read`) | Liste paginée des commandes (filtres `edition`, `instanceId`, `installationId`, `status`) |
| POST | `/control/v1/operator/commands` | session + step-up + `Idempotency-Key` | Émet une commande allowlistée signée (`HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY`) ; L2, opération `COMMAND_ISSUE` ; expiration défaut +10 min, plafond +1 h |
| GET | `/control/v1/operator/commands/{id}` | session (`read`) | Détail + événements + document signé |
| POST | `/control/v1/operator/commands/{id}/cancel` | session + step-up + `Idempotency-Key` | Annule une commande `ISSUED` (L2, opération `COMMAND_CANCEL`) |
| GET | `/control/v1/operator/registry/components` | session (`read`) | Vue agrégée paginée par clé (curseur de clé, `limit` 1..100 défaut 50 ; filtres `edition`, `instanceId`) ; installations `ACTIVE` seulement ; `{ generatedAt, items[{ key, lifecycle?, note?, installationCount, lastReceivedAt, versions[{ version, installations }] }], nextCursor }` |
| POST | `/control/v1/operator/registry/components/{key}/lifecycle` | session + step-up | Qualifie un composant (`SUPPORTED|DEPRECATED|RETIRED`, note ≤ 500, motif ≥ 8) : L1, opération `COMPONENT_LIFECYCLE_SET`, non propagée au Runtime |
| GET | `/control/v1/operator/instances/{instanceId}/registry` | session (`read`) | Registre déclaré par installation de l'instance (déclaration, composants avec cycle de vie qualifié) |
| GET | `/control/v1/operator/releases` | session (`read`) | Liste paginée des manifestes (`publishedAt` décroissant ; filtres `edition`, `version`, `channel`, `status`) |
| POST | `/control/v1/operator/releases` | session + step-up + `Idempotency-Key` | Publie un manifeste de release signé Ed25519 : L2, opération `RELEASE_PUBLISH` ; 409 si `(édition ou all, version, canal)` déjà publié |
| GET | `/control/v1/operator/releases/{id}` | session (`read`) | Détail + événements + document signé |
| POST | `/control/v1/operator/releases/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque un manifeste `PUBLISHED` (L2, opération `RELEASE_REVOKE` ; 409 si déjà révoqué) |
| GET | `/control/v1/operator/slo/overview` | session (`read`) | Synthèse de mesure continue des SLO (`window` ∈ `1h|24h|7d|28d`, défaut `24h`) : cibles, disponibilité et budget d'erreur, latences p50/p95/p99/max par endpoint, séries par pas, statuts sauvegarde/restauration, alertes ; dynamique sans ETag |
| GET | `/control/v1/operator/installations/{id}/bootstrap-diagnostics` | session (`read`) | Diagnostic de flotte du démarrage runtime (L18, lecture seule, aucune écriture d'audit) : `{ generatedAt, installation{ id, instanceId, instanceName, edition, environment, status, keyFingerprint, hostname, appVersion, platform, enrolledAt, lastSeenAt, lastHealth?, revokedAt?, revokedReason? }, state, staleAfterSeconds, lastPull?, lastRefusal?, offlineCacheUntil?, offlineCacheActive, counts{ pulledTotal, refusedTotal, authRejectedTotal, pulled24h, refused24h }, recentEvents[20]{ sequence, occurredAt, action, metadata, correlationId } }` ; `state` ∈ `NEVER_PULLED|HEALTHY|STALE|REFUSED|REVOKED` ; `404 CC.NOT_FOUND` installation inconnue ; aucun secret |
| GET | `/control/v1/operator/audit` | session (`audit.read`) | Liste paginée de l'audit corrélé ; filtres serveur optionnels `targetType` (`^[A-Z][A-Z0-9_]{1,39}$`), `targetId` (`^[A-Za-z0-9_.:-]{1,128}$`, exige `targetType`), `action` (`^[A-Z][A-Z0-9_]{1,79}$`), appliqués avant la pagination ; valeurs invalides → `400 CC.VALIDATION_FAILED` |
| GET | `/control/v1/operator/operations/{id}` | session (`audit.read`) | Suivi d'une opération (états, résultat) |
| GET | `/control/v1/operator/supervision/overview` | session (`read`) | Synthèse de supervision en lecture seule (filtre `edition`) : `{ generatedAt, edition?, thresholds{ staleAfterSeconds, offlineAfterSeconds, commandExpiringSeconds }, connections{ total, active, revoked, byState, byHealth }, commands{ total, open, byStatus, completed, failureRatePercent?, last24h, averageDeliverySeconds?, averageCompletionSeconds?, daily[7] }, operations{ total, last24h, byRiskLevel, byType }, alerts[] }` — aucune écriture, aucune table propre |
| GET | `/control/v1/operator/supervision/connections` | session (`read`) | Connexions paginées (curseur composite opaque, `limit` 1..100 défaut 50 ; filtres `edition`, `state` ∈ `ONLINE|STALE|OFFLINE|NEVER|REVOKED`) : état dérivé du dernier contact (`max(last_seen_at, télémétrie, registre)`) et des seuils `stale-after`/`offline-after` ; `REVOKED` prioritaire ; état inconnu → 400 |
| GET | `/control/v1/operator/supervision/operations` | session (`read`) | Historique paginé des opérations tracées (`requestedAt` décroissant ; filtres `edition`, `type`, `riskLevel` ∈ `L0..L3`) ; rattachement d'édition via la cible (`EDITION`, `INSTANCE`, `INSTALLATION`, `COMMAND`, `LICENSE`, `ENTITLEMENT`, `RELEASE`, `BILLING_PLAN`, `BILLING_SUBSCRIPTION`, `BILLING_INVOICE`) ; opérations sans édition exclues si filtre d'édition actif |
| GET | `/control/v1/operator/billing/overview` | session (`read`) | Synthèse de facturation (`edition`) : MRR/ARR par devise, offres/abonnements, factures par statut + en retard + soldes par devise (taux d'encaissement), encaissements 30 jours + derniers paiements, activité mensuelle 6 mois (facturé/encaissé par devise) |
| GET | `/control/v1/operator/billing/plans` | session (`read`) | Offres paginées (curseur `createdAt\|id`, filtres `edition`, `status` ∈ `ACTIVE\|RETIRED`) ; filtre d'édition : offres de l'édition **ou globales** (`edition_code` nul) |
| POST | `/control/v1/operator/billing/plans` | session + step-up + `Idempotency-Key` | Crée une offre (L1, `BILLING_PLAN_CREATED`) : code unique, nom, édition active optionnelle, devise, périodicité `MONTHLY\|YEARLY`, montant unitaire HT en unités mineures, taux de TVA 0..3000 bp, motif |
| POST | `/control/v1/operator/billing/plans/{id}/retire` | session + step-up + `Idempotency-Key` | Retire une offre `ACTIVE` (L2, `BILLING_PLAN_RETIRED` ; 409 si déjà retirée) |
| GET | `/control/v1/operator/billing/subscriptions` | session (`read`) | Abonnements paginés (curseur `createdAt\|id`, filtres `edition`, `customerId`, `status` ∈ `ACTIVE\|ENDED`) ; vue enrichie client/offre + `monthlyRecurringMinor` |
| POST | `/control/v1/operator/billing/subscriptions` | session + step-up + `Idempotency-Key` | Crée un abonnement (L2, `BILLING_SUBSCRIPTION_CREATED`) : client `ACTIVE`, offre `ACTIVE`, quantité 1..1000, début optionnel, motif ; snapshot édition de l'offre |
| POST | `/control/v1/operator/billing/subscriptions/{id}/end` | session + step-up + `Idempotency-Key` | Résilie un abonnement `ACTIVE` (L2, `BILLING_SUBSCRIPTION_ENDED` ; `endsOn = max(today, startsOn)`) |
| GET | `/control/v1/operator/billing/invoices` | session (`read`) | Factures paginées (curseur `createdAt\|id`, filtres `edition`, `customerId`, `status` ∈ `DRAFT\|ISSUED\|PAID\|VOID`, `overdue` booléen dérivé) ; `paidMinor`, `balanceMinor`, `overdue` calculés |
| GET | `/control/v1/operator/billing/invoices/{id}` | session (`read`) | Détail facture + historique des paiements |
| POST | `/control/v1/operator/billing/invoices` | session + step-up + `Idempotency-Key` | Génère un brouillon de facture (L2, `BILLING_INVOICE_CREATED`) : abonnement, période (`periodEnd > periodStart`, `periodStart ≥ startsOn`), montants calculés, numéro `INV-AAAA-%06d` ; 409 si facture non annulée déjà existante sur la période |
| POST | `/control/v1/operator/billing/invoices/{id}/issue` | session + step-up + `Idempotency-Key` | Émet une facture `DRAFT` (L2, `BILLING_INVOICE_ISSUED`) : échéance explicite non passée ou défaut +30 jours ; 409 si statut ≠ `DRAFT` |
| POST | `/control/v1/operator/billing/invoices/{id}/void` | session + step-up + `Idempotency-Key` | Annule une facture `DRAFT` ou `ISSUED` sans paiement (L2, `BILLING_INVOICE_VOIDED`) ; 409 si payée, déjà annulée ou paiement enregistré ; libère la période |
| POST | `/control/v1/operator/billing/invoices/{id}/payments` | session + step-up + `Idempotency-Key` | Enregistre un encaissement manuel (L2, `BILLING_PAYMENT_RECORDED`) : montant > 0, méthode `BANK_TRANSFER\|CASH\|CHECK\|OTHER`, référence/date/note optionnelles ; partiels cumulés, 409 si dépassement du solde ou facture non émise/annulée/payée ; solde nul → `PAID` |
| GET | `/control/v1/operator/marketplace/publishers` | session (`read`) | Éditeurs paginés (curseur `createdAt\|id`) : `{ items[{ id, code, name, kind (OFFICIAL\|PARTNER), contactEmail, status (ACTIVE\|SUSPENDED), createdAt, createdBy, suspendedAt, suspendedReason }], nextCursor }` |
| POST | `/control/v1/operator/marketplace/publishers` | session + step-up + `Idempotency-Key` | Crée un éditeur (L1, `MARKETPLACE_PUBLISHER_CREATED`) : code unique, nom, type `OFFICIAL\|PARTNER`, e-mail de contact optionnel, motif ; 409 si code déjà pris |
| POST | `/control/v1/operator/marketplace/publishers/{id}/suspend` | session + step-up + `Idempotency-Key` | Suspend un éditeur `ACTIVE` (L2, `MARKETPLACE_PUBLISHER_SUSPENDED`) ; 409 si déjà suspendu |
| POST | `/control/v1/operator/marketplace/publishers/{id}/activate` | session + step-up + `Idempotency-Key` | Réactive un éditeur `SUSPENDED` (L2, `MARKETPLACE_PUBLISHER_ACTIVATED`) ; 409 s'il est déjà actif |
| GET | `/control/v1/operator/marketplace/listings` | session (`read`) | Fiches paginées (curseur `createdAt\|id`, filtres `category`, `status` ∈ `DRAFT\|PUBLISHED\|WITHDRAWN`, `publisherId`, `edition`) ; vue enrichie éditeur |
| POST | `/control/v1/operator/marketplace/listings` | session + step-up + `Idempotency-Key` | Crée une fiche (L1, `MARKETPLACE_LISTING_CREATED`) : éditeur actif, code unique, nom, catégorie `MODULE\|EXTENSION\|CONNECTOR\|TEMPLATE\|COMPONENT`, résumé ≤ 500, édition optionnelle, motif ; 409 si éditeur suspendu ou code pris |
| POST | `/control/v1/operator/marketplace/listings/{id}/withdraw` | session + step-up + `Idempotency-Key` | Retire définitivement une fiche (L2, `MARKETPLACE_LISTING_WITHDRAWN`) ; 409 si déjà retirée |
| GET | `/control/v1/operator/marketplace/listings/{id}/versions` | session (`read`) | Versions d'une fiche (`publishedAt` décroissant, non paginées) : revue de sécurité, certification, statut, document signé, `documentHash`, `keyId` |
| POST | `/control/v1/operator/marketplace/listings/{id}/versions` | session + step-up + `Idempotency-Key` | Ajoute une version `DRAFT` (L1, `MARKETPLACE_VERSION_CREATED`) : semver, `minAppVersion`, `maxAppVersion` ≥ min optionnel, artéfact (nom, SHA-256 64 hex, taille 0…10¹² optionnelle), notes ≤ 2000, motif ; 409 si fiche retirée, éditeur suspendu ou version existante |
| POST | `/control/v1/operator/marketplace/versions/{id}/security-review` | session + step-up + `Idempotency-Key` | Enregistre la revue de sécurité d'une version `DRAFT` (L1, `MARKETPLACE_SECURITY_REVIEWED`) : `result` ∈ `PASSED\|FAILED`, note 8..500, motif ; décision unique et définitive (409 si déjà enregistrée) |
| POST | `/control/v1/operator/marketplace/versions/{id}/certification` | session + step-up + `Idempotency-Key` | Enregistre la certification d'une version `DRAFT` (L2, `MARKETPLACE_VERSION_CERTIFIED`) : `decision` ∈ `CERTIFIED\|REJECTED`, note 8..500, motif ; `CERTIFIED` exige une revue `PASSED` (409 sinon) ; décision unique |
| POST | `/control/v1/operator/marketplace/versions/{id}/publish` | session + step-up + `Idempotency-Key` | Publie une version `DRAFT` revue `PASSED` et `CERTIFIED` (L2, `MARKETPLACE_VERSION_PUBLISHED`) : signe le manifeste Ed25519 (clé active), passe la fiche `PUBLISHED` si `DRAFT` ; 409 sinon |
| POST | `/control/v1/operator/marketplace/versions/{id}/withdraw` | session + step-up + `Idempotency-Key` | Retire définitivement une version `PUBLISHED` (L2, `MARKETPLACE_VERSION_WITHDRAWN`) ; 409 si non publiée |
| GET | `/control/v1/operator/marketplace/catalog` | session (`read`) | Catalogue opérateur paginé (filtres `edition` — fiches spécifiques ou globales —, `category`, `publisherId`) : fiches `PUBLISHED` d'éditeurs `ACTIVE` avec dernière version publiée |
| GET | `/control/v1/operator/marketplace/grants` | session (`read`) | Droits paginés (curseur `grantedAt\|id`, filtres `customerId`, `listingId`, `status` ∈ `ACTIVE\|REVOKED`) |
| POST | `/control/v1/operator/marketplace/grants` | session + step-up + `Idempotency-Key` | Accorde un droit (L2, `MARKETPLACE_GRANT_CREATED`) : fiche `PUBLISHED`, client, instance optionnelle du client, offre `planId` optionnelle, `expiresAt` ISO futur optionnel, motif ; 409 si droit `ACTIVE` déjà existant sur `(fiche, client, instance)` |
| POST | `/control/v1/operator/marketplace/grants/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque un droit `ACTIVE` (L2, `MARKETPLACE_GRANT_REVOKED`) ; 409 si déjà révoqué |
| GET | `/control/v1/operator/support/overview` | session (`read`) | Tableau de bord Support : tickets (total, ouverts, non assignés, incidents ouverts, résolus 30 jours, `byStatus`/`byPriority`/`byCategory`), SLA (violations, moyennes), satisfaction, consentements actifs/total, interventions, articles, activité mensuelle 6 mois |
| GET | `/control/v1/operator/support/incidents` | session (`read`) | Tickets incidents (priorité `P1\|P2` non résolus et non clôturés) paginés (curseur `createdAt\|id`) |
| GET | `/control/v1/operator/support/tickets` | session (`read`) | Tickets paginés (curseur `createdAt\|id`, filtres `status`, `priority`, `customerId`, `instanceId`, `assignedTo`) avec états SLA dérivés |
| POST | `/control/v1/operator/support/tickets` | session + step-up + `Idempotency-Key` | Crée un ticket (L1, `SUPPORT_TICKET_CREATED`) : client, instance optionnelle du client, sujet 3..160, description 10..4000, catégorie `INCIDENT\|REQUEST\|QUESTION\|CHANGE`, priorité `P1\|P2\|P3\|P4`, motif ; numéro `SUP-AAAA-%06d`, échéances SLA initiales |
| GET | `/control/v1/operator/support/tickets/{id}` | session (`read`) | Détail du ticket : événements (500 max), consentements et interventions (100 max chacun), états SLA dérivés |
| POST | `/control/v1/operator/support/tickets/{id}/assign` | session + step-up + `Idempotency-Key` | Assigne un ticket à un opérateur `ACTIVE` (L2, `SUPPORT_TICKET_ASSIGNED`) ; 409 si déjà assigné à cet opérateur ou ticket clôturé |
| POST | `/control/v1/operator/support/tickets/{id}/priority` | session + step-up + `Idempotency-Key` | Change la priorité et recalcule les échéances SLA depuis la création (L2, `SUPPORT_TICKET_PRIORITY_CHANGED`) ; 409 si priorité identique ou ticket clôturé |
| POST | `/control/v1/operator/support/tickets/{id}/comments` | session + step-up + `Idempotency-Key` | Ajoute un commentaire (L1, `SUPPORT_TICKET_COMMENTED`) : corps 1..4000, `customerVisible` ; la première réponse pose `firstResponseAt` |
| POST | `/control/v1/operator/support/tickets/{id}/status` | session + step-up + `Idempotency-Key` | Change le statut selon les transitions autorisées (L2, `SUPPORT_TICKET_STATUS_CHANGED`) ; `RESOLVED` exige `resolutionSummary` 8..1000 ; 409 si transition invalide ou ticket clôturé |
| POST | `/control/v1/operator/support/tickets/{id}/satisfaction` | session + step-up + `Idempotency-Key` | Enregistre une satisfaction unique (L1, `SUPPORT_TICKET_SATISFACTION_RECORDED`) : score 1..5, commentaire ≤ 1000 ; ticket `RESOLVED\|CLOSED` uniquement, 409 sinon ou déjà enregistrée |
| GET | `/control/v1/operator/support/tickets/{id}/diagnostics` | session (`read`) | Diagnostic en lecture seule des données **déjà reçues** (télémétrie, registry) pour chaque consentement actif à l'instant présent ; audité `SUPPORT_DIAGNOSTIC_VIEWED` |
| POST | `/control/v1/operator/support/tickets/{id}/diagnostic-consents` | session + step-up + `Idempotency-Key` | Accorde un consentement temporaire (L2, `SUPPORT_DIAGNOSTIC_CONSENT_GRANTED`) : instance du client du ticket, `scope` `TELEMETRY\|REGISTRY\|ALL`, `validUntil` futur ≤ 7 jours, motif ; 409 si consentement `ACTIVE` déjà existant sur `(ticket, instance)` |
| POST | `/control/v1/operator/support/diagnostic-consents/{id}/revoke` | session + step-up + `Idempotency-Key` | Révoque un consentement `ACTIVE` (L2, `SUPPORT_DIAGNOSTIC_CONSENT_REVOKED`) ; 409 si déjà révoqué |
| POST | `/control/v1/operator/support/tickets/{id}/interventions` | session + step-up + `Idempotency-Key` | Déclare une intervention `PLANNED` (L1, `SUPPORT_INTERVENTION_CREATED`) : type `REMOTE_SESSION\|ON_SITE\|GUIDANCE\|CONFIGURATION`, instance optionnelle du client, résumé 8..500, `startedAt` optionnel non futur, motif ; 409 si ticket clôturé |
| POST | `/control/v1/operator/support/interventions/{id}/complete` | session + step-up + `Idempotency-Key` | Clôture une intervention `PLANNED` (L2, `SUPPORT_INTERVENTION_COMPLETED`) : compte rendu 8..2000, `endedAt` optionnel ≥ `startedAt` et non futur ; 409 si non `PLANNED` |
| POST | `/control/v1/operator/support/interventions/{id}/cancel` | session + step-up + `Idempotency-Key` | Annule une intervention `PLANNED` (L2, `SUPPORT_INTERVENTION_CANCELLED`) ; 409 si non `PLANNED` |
| GET | `/control/v1/operator/support/customers/{customerId}/history` | session (`read`) | Historique client : totaux (tickets, ouverts, incidents ouverts, consentements actifs), satisfaction, 20 derniers tickets, 20 dernières interventions, articles `CUSTOMER` publiés ; 404 si client inconnu |
| GET | `/control/v1/operator/support/articles` | session (`read`) | Articles paginés (curseur `createdAt\|id`, filtres `audience` `INTERNAL\|CUSTOMER`, `status` `DRAFT\|PUBLISHED\|WITHDRAWN`) |
| POST | `/control/v1/operator/support/articles` | session + step-up + `Idempotency-Key` | Crée un article `DRAFT` (L1, `SUPPORT_ARTICLE_CREATED`) : slug normalisé minuscule `^[a-z][a-z0-9-]{1,59}$` unique, titre 3..160, corps 8..10000, audience `INTERNAL\|CUSTOMER`, motif ; 409 si slug pris |
| POST | `/control/v1/operator/support/articles/{id}/publish` | session + step-up + `Idempotency-Key` | Publie un article `DRAFT` (L2, `SUPPORT_ARTICLE_PUBLISHED`) ; 409 si non brouillon |
| POST | `/control/v1/operator/support/articles/{id}/withdraw` | session + step-up + `Idempotency-Key` | Retire un article `PUBLISHED` (L2, `SUPPORT_ARTICLE_WITHDRAWN`) ; 409 si non publié |

*(Les entrées/sorties détaillées sont dans `control-v1.openapi.yaml` ; les routes L5/L6/L7/L8 complètent par ajout.)*

## 3. Documents signés

### 3.1 Licence (droit contractuel — CC-ADR-004)

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "licenseId": "uuid",
    "customerId": "uuid",
    "customerName": "…",
    "plan": "…",
    "issuedAt": "2026-…Z",
    "expiresAt": "2027-…Z",
    "graceDays": 7,
    "licenseVersion": 1
  },
  "signature": "<base64url>"
}
```

- Signature Ed25519 sur `canonical_json(payload)` (clés triées, UTF-8, sans espaces) — algorithme exact à confirmer en Gate 1.
- **Aucun** module, quota ou limite dans la licence : ils relèvent de l'entitlement.

### 3.2 Entitlement (capacité — CC-ADR-004)

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "assignmentId": "uuid",
    "customerId": "uuid",
    "instanceId": "uuid",
    "modules": ["inventory", "sales"],
    "limits": { "maxsites": 3, "maxusers": 50 },
    "effectiveFrom": "2026-…Z",
    "expiresAt": "2027-…Z",
    "assignmentVersion": 1
  },
  "signature": "<base64url>"
}
```

Le Runtime reste décideur final (Access) ; l'entitlement ne contient jamais de permission.

- **Clés** : mêmes clés Ed25519 que la licence (`keyId` `lic-…`, clé publique publiée par `GET /control/v1/keys/license`).
- **Normalisation** : modules et clés de limites en minuscules `^[a-z][a-z0-9_.-]{0,39}$`, ≤ 50 entrées, triés ; valeurs de limites entières 0…1 000 000 000 ; au moins un module ou une limite. `effectiveFrom` par défaut = immédiat (doit être dans le futur s'il est fourni) ; `expiresAt` strictement après `effectiveFrom` et après now.
- **Version unique vivante** : un seul enregistrement `ASSIGNED` par instance (index unique partiel) ; une nouvelle affectation révoque la précédente dans la même transaction (événement `SUPERSEDED`, motif « Remplacée par l'affectation vN ») et incrémente `assignmentVersion`.
- **États dérivés** : `ACTIVE` (`ASSIGNED`, `effectiveFrom ≤ now < expiresAt`), `SCHEDULED`, `EXPIRED`, `REVOKED`, `NONE`. Seul `ACTIVE` sert le document signé à l'agent.
- **Événements** : `ASSIGNED`, `SUPERSEDED`, `REVOKED` dans `cc_entitlement_event` (exposés sur le détail opérateur).

### 3.3 Commande allowlistée (intention d'exploitation — CC-ADR-012)

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "commandId": "uuid",
    "operationId": "uuid",
    "agentId": "uuid",
    "targetInstanceId": "uuid",
    "commandType": "SYNC_NOW",
    "schemaVersion": 1,
    "issuedAt": "2026-…Z",
    "expiresAt": "2026-…Z",
    "nonce": "<aléatoire unique>",
    "idempotencyKey": "<clé d'émission>",
    "parameters": { "scope": "LICENSE" },
    "policyContext": { "riskLevel": "L2", "issuedBy": "uuid", "reason": "…" }
  },
  "signature": "<base64url>"
}
```

- **Allowlist fermée** : `HEALTH_CHECK` (aucun paramètre), `SYNC_NOW` (`scope` ∈ `ALL|LICENSE|ENTITLEMENTS`), `COLLECT_TELEMETRY` (`includeMetrics` booléen). Tout autre type ou paramètre est refusé — aucun shell, script ou chemin.
- **Signature** : mêmes clés Ed25519 que licence/entitlements (`keyId` `lic-…`, clé publique `GET /control/v1/keys/license`), sur `canonical_json(payload)` ; `document_hash` = SHA-256 du payload canonique.
- **Anti-rejeu / expiration** : `nonce` et `idempotencyKey` uniques ; seules les commandes `ISSUED|DELIVERED` non expirées sont livrées, et seulement à leur installation ; une commande échue passe `EXPIRED` (événement `EXPIRED`, audit `COMMAND_EXPIRED`) et n'est plus livrée ni acceptée.
- **États** : `ISSUED → DELIVERED → SUCCEEDED|FAILED`, ou `EXPIRED`, `CANCELLED` (uniquement depuis `ISSUED`). Événements `ISSUED`, `DELIVERED`, `SUCCEEDED`, `FAILED`, `EXPIRED`, `CANCELLED` dans `cc_command_event` (exposés sur le détail opérateur).

### 3.4 Manifeste de release (gouvernance des versions — CC-ADR-013)

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "manifestId": "uuid",
    "edition": "pro",
    "version": "1.0.15-beta.1",
    "channel": "BETA",
    "minSupportedVersion": "1.0.0",
    "notes": "…",
    "releasedAt": "2026-…Z",
    "artifacts": [
      {
        "name": "authority-setup-1.0.15-beta.1.exe",
        "sha256": "<64 hex minuscules>",
        "platform": "WINDOWS",
        "sizeBytes": 123456789,
        "url": "https://…"
      }
    ],
    "manifestVersion": 1
  },
  "signature": "<base64url>"
}
```

- **Portée** : un seul manifeste par `(édition ou all, version, canal)` (index unique) ; `edition` = `"all"` pour un manifeste toutes éditions (stocké `NULL`). Édition spécifiée : doit exister et être active (sinon 400/404).
- **Champs** : `version` semver `x.y.z[-préversion]` ≤ 40 ; `channel` ∈ `STABLE|BETA` (défaut `STABLE`) ; `minSupportedVersion` optionnel, triple ≤ `version` ; `notes` ≤ 1000 ; 1..20 artéfacts, noms uniques (insensible à la casse) `^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$`, `sha256` normalisé minuscule (64 hex), `platform` ∈ `WINDOWS|LINUX|MACOS|ANY` (défaut `ANY`), `sizeBytes` 0…10¹² optionnel, `url` optionnelle `https://` ≤ 500.
- **Signature** : mêmes clés Ed25519 (`keyId` `lic-…`, clé publique `GET /control/v1/keys/release` ou `/keys/license`) sur `canonical_json(payload)` ; `document_hash` = SHA-256 du payload canonique.
- **Cycle de vie** : `PUBLISHED` (événement `PUBLISHED`, audit `RELEASE_PUBLISHED`) → `REVOKED` (événement `REVOKED`, audit `RELEASE_REVOKED`) ; un révoqué n'est jamais servi à l'agent.
- **Pull agent** : le manifeste `PUBLISHED` le plus récent (`publishedAt`) parmi ceux applicables à l'édition de l'instance (spécifique ou `all`) pour le canal demandé ; audit `RELEASE_PULLED`.
- **Aucune exécution de déploiement ou de mise à jour distante** : le CC gouverne et signe, l'agent tire et applique selon sa propre politique (hors périmètre CC-ADR-006).

### 3.5 Supervision dérivée (observabilité en lecture seule — CC-ADR-014)

- **Aucune nouvelle structure de données** : la supervision est calculée à la demande sur les tables existantes (installations, télémétrie, registre, commandes, opérations). Aucun événement, aucun audit, aucune écriture.
- **États de connexion** : `ONLINE` si dernier contact ≤ `stale-after` (défaut 120 s), `STALE` ≤ `offline-after` (défaut 300 s), sinon `OFFLINE` ; `NEVER` sans aucun contact ; `REVOKED` si l'installation est révoquée. Dernier contact = `max(last_seen_at, telemetry.received_at, registry.received_at)`.
- **Indicateurs commandes** : taux d'échec `FAILED / (SUCCEEDED + FAILED)` en % (1 décimale, absent si aucune commande terminée) ; latences moyennes livraison (`delivered_at - issued_at`) et exécution (`completed_at - delivered_at`) en secondes ; activité 7 jours UTC (émises, réussies, échouées, expirées, annulées).
- **Alertes calculées** (non persistées, tri sévérité puis date décroissante) : `INSTALLATION_HEALTH_FAILING` (CRITICAL), `INSTALLATION_HEALTH_DEGRADED` (WARN), `INSTALLATION_OFFLINE` (CRITICAL), `COMMAND_FAILED_24H` (WARN), `COMMAND_EXPIRING` (WARN, fenêtre `cc.supervision.command-expiring-window` défaut 5 min), `COMMAND_EXPIRED_24H` (INFO) — installations `REVOKED` exclues des alertes de santé/connexion ; 20 entrées max par catégorie de commande.
- **Curseur composite** : `instant|uuid` opaque (position exacte `(horodatage de tri, identifiant)`), validé sinon 400 `CC.VALIDATION_FAILED`.

### 3.6 Facturation (domaine commercial autonome — CC-ADR-015)

- **Domaine séparé du métier ERP** (DEC-014) : tables propres `cc_billing_*` (V7) dans la base admin du CC ; aucune donnée comptable cliente, aucun connecteur de paiement, aucune donnée de carte. Encaissements saisis manuellement.
- **Montants** : entiers en unités mineures (centimes), devise `^[A-Z]{3}$`, arrondis `HALF_UP` ([`BillingMath`](../../backend/src/main/java/com/authority/cc/billing/domain/BillingMath.java)). TVA : taux unique par offre en points de base 0..3000. `subtotal = unitAmountMinor × quantity`, `tax = round(subtotal × taxRateBp / 10000)`, `total = subtotal + tax`.
- **Récurrence** : `monthlyRecurringMinor = unitAmountMinor × quantity` (mensuel) ou `round(unitAmountMinor × quantity / 12)` (annuel) ; `arrMinor = mrrMinor × 12` par devise. Les abonnements `ENDED` sont exclus du MRR/ARR. Aucune addition entre devises.
- **Cycle de vie** : offre `ACTIVE → RETIRED` ; abonnement `ACTIVE → ENDED` (`endsOn = max(today, startsOn)`) ; facture `DRAFT → ISSUED → PAID`, ou `VOID` depuis `DRAFT`/`ISSUED` sans paiement. Numérotation annuelle `INV-AAAA-%06d` sous verrou consultatif. Une seule facture non annulée par `(subscription_id, period_start)` (index unique partiel). `overdue` est dérivé (`ISSUED`, échéance < aujourd'hui UTC, solde > 0).
- **Paiements** : `BANK_TRANSFER|CASH|CHECK|OTHER`, montant > 0 ≤ solde (409 sinon), date de réception ≤ aujourd'hui (défaut aujourd'hui), devise de la facture. Paiements partiels cumulés ; solde nul → `PAID` + `paidAt`. Annulation refusée si un paiement existe.
- **Idempotence / audit** : `Idempotency-Key` obligatoire sur les 8 mutations (rejeu avant step-up ; même clé pour un autre type d'opération → 409) ; opérations `BILLING_PLAN_CREATE` (L1), `BILLING_PLAN_RETIRE` (L2), `BILLING_SUBSCRIPTION_CREATE`/`_END` (L2), `BILLING_INVOICE_CREATE`/`_ISSUE`/`_VOID` (L2), `BILLING_PAYMENT_RECORD` (L2), audit corrélé `BILLING_*` ; rattachement d'édition en supervision via la cible.
- **Paramètre mal typé** (UUID/date/booléen) : 400 `CC.VALIDATION_FAILED` « Invalid request parameter ».

### 3.7 Identité : révocation, réinitialisation et rotation (CC-ADR-017)

- **Migration V9 additive** : `cc_operator.disabled_at`, `disabled_reason`, `password_changed_at`, `must_change_password` (défaut `FALSE`) ; `cc_signing_key.retired_at`, `retired_reason`. Les clés retirées sont conservées pour l'historique public.
- **Mot de passe obligatoire** : un opérateur créé ou réinitialisé porte `mustChangePassword=true` ; toute route opérateur autre que `/me`, `/auth/password`, `/auth/logout` répond `403 CC.PASSWORD_CHANGE_REQUIRED`. `POST /operator/auth/password` exige CSRF ; mot de passe actuel faux → `401 CC.INVALID_CREDENTIALS` (audit `OPERATOR_PASSWORD_CHANGE_FAILED`), nouveau mot de passe hors 12..200 ou identique → `400`, succès → `204` + révocation des **autres** sessions (session courante conservée). Le principal est rechargé à chaque requête : le changement prend effet immédiatement.
- **Administration des opérateurs (rôle ADMIN, `403 CC.FORBIDDEN` sinon)** : toutes les mutations portent CSRF, `Idempotency-Key` (`400 CC.IDEMPOTENCY_REQUIRED`), step-up (`403 CC.STEP_UP_REQUIRED`), motif 8..500 ; rejeu avant step-up → `200` même résultat, clé réutilisée pour une autre opération → `409 CC.CONFLICT`. Opérations `L2` : `OPERATOR_CREATE`, `OPERATOR_DISABLE`, `OPERATOR_ENABLE`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_REVOKE_SESSIONS` ; audits `OPERATOR_CREATED`, `OPERATOR_DISABLED`, `OPERATOR_ENABLED`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_SESSIONS_REVOKED` (aucun secret en clair). Référence d'idempotence `operator:<uuid>` (ou `operator-sessions:<uuid>:<count>` pour la révocation des sessions).
- **Règles de sécurité** : se désactiver soi-même → `409` ; désactiver le dernier administrateur actif → `409` ; désactiver un opérateur déjà désactivé → `409` ; réactiver un opérateur actif → `409` ; connexion sur compte désactivé → `403 CC.OPERATOR_DISABLED` (échec audité). Désactivation, réinitialisation mot de passe / TOTP et révocation des sessions révoquent **toutes** les sessions de l'opérateur cible. La réinitialisation TOTP consomme toutes les clés de secours non utilisées et en émet un nouveau lot de 3.
- **Secrets affichés une seule fois** : création et réinitialisation TOTP renvoient `totpSecret`, `totpUri` et `recoveryCodes` ; le rejeu d'idempotence renvoie la vue avec `null`/liste vide (aucun secret restitué).
- **Rotation Ed25519** : `POST /operator/signing-keys/rotate` (ADMIN, step-up, motif, `Idempotency-Key`) retire la clé `ACTIVE` (`RETIRED`, `retired_at`, `retired_reason`) et génère une nouvelle paire chiffrée en base ; `keyId` = `lic-` + 16 premiers hex du SHA-256 de la clé publique. Opération `L3`, `SIGNING_KEY_ROTATE`, cible `SIGNING_KEY`, référence `signing-key:<nouveauKeyId>`, audit `SIGNING_KEY_ROTATED` (`operationId`, `newKeyId`, `previousKeyId`). Les nouveaux documents sont signés par la clé active ; les anciens restent vérifiables avec la clé historique de leur `keyId` (`GET /keys/history`).
- **Rotation `CC_MFA_ENCRYPTION_KEY`** : `CC_MFA_ENCRYPTION_KEY_PREVIOUS` facultative acceptée en déchiffrement ; au démarrage, les secrets TOTP encore chiffrés sous l'ancienne clé sont rechiffrés avec la clé courante (journal si compte > 0). En production, la clé précédente doit rester distincte de `CC_MFA_CHALLENGE_SECRET` et de `CC_SIGNING_MASTER_KEY`.
- **Limite** : les `POST /operator/auth/password` comptent dans la limitation par IP des `POST /operator/auth/`.

### 3.8 Marketplace (CC-ADR-018)

```json
{
  "v": 1,
  "alg": "ed25519",
  "keyId": "<id de clé>",
  "payload": {
    "kind": "marketplace-version",
    "listingCode": "crm-connector",
    "listingName": "CRM Connector",
    "category": "CONNECTOR",
    "publisherCode": "authority",
    "publisherKind": "OFFICIAL",
    "version": "1.0.0",
    "minAppVersion": "1.0.0",
    "maxAppVersion": "1.4.0",
    "artifactName": "crm-connector-1.0.0.zip",
    "artifactSha256": "<64 hex minuscules>",
    "artifactSizeBytes": 2048,
    "releaseNotes": "…",
    "editionCode": "pro",
    "publishedAt": "2026-…Z"
  },
  "signature": "<base64url sans padding>"
}
```

- **Migration V10 additive** : `cc_marketplace_publisher`, `cc_marketplace_listing`, `cc_marketplace_version`, `cc_marketplace_grant` dans la base admin du CC ; aucun binaire d'artéfact hébergé, aucune donnée ERP.
- **Éditeurs** : `kind` ∈ `OFFICIAL|PARTNER`, statut `ACTIVE|SUSPENDED` ; un éditeur suspendu bloque création de fiche, ajout de version et publication, et exclut ses fiches du catalogue et du catalogue agent.
- **Fiches** : catégorie ∈ `MODULE|EXTENSION|CONNECTOR|TEMPLATE|COMPONENT`, résumé 1..500, édition optionnelle ; `DRAFT → PUBLISHED` à la première publication de version, `WITHDRAWN` définitif.
- **Versions** : `version` semver `x.y.z[-préversion]` (≤ 40), `minAppVersion` semver, `maxAppVersion` optionnel ≥ `minAppVersion`, `artifactName` `^[A-Za-z0-9][A-Za-z0-9._+-]{0,119}$`, `artifactSha256` 64 hex minuscules, `artifactSizeBytes` 0…10¹² optionnel, `releaseNotes` ≤ 2000 ; unicité `(fiche, version)`. Revues : `securityReviewStatus` `PENDING → PASSED|FAILED` (unique, non rejouable), `certificationStatus` `PENDING → CERTIFIED|REJECTED` (unique ; `CERTIFIED` exige `PASSED`). Publication : `DRAFT` + `PASSED` + `CERTIFIED` + fiche non retirée + éditeur actif → `PUBLISHED` signé ; retrait `PUBLISHED → WITHDRAWN` définitif.
- **Signature** : mêmes clés Ed25519 (`keyId` `lic-…`, clé publique `GET /control/v1/keys/license`, `/keys/release` ou `/keys/history`) sur `canonical_json(payload)` ; `documentHash` = SHA-256 du payload canonique. Les clés optionnelles nulles (`maxAppVersion`, `artifactSizeBytes`, `releaseNotes`, `editionCode`) sont **omises** du payload : le document JSONB persisté et resservi est identique à la forme canonique signée.
- **Catalogues** : opérateur (`GET /operator/marketplace/catalog`) et agent (`GET /installations/current/marketplace`) servent, par fiche `PUBLISHED` d'éditeur `ACTIVE` applicable à l'édition (`edition_code` spécifique ou global), la version publiée la plus récente ; l'agent exige en plus un droit `ACTIVE` non expiré couvrant `(fiche, client, instance)` (droit à instance nulle = portée client), et, si `appVersion` est fourni, la version publiée la plus récente **compatible** (`minAppVersion ≤ appVersion ≤ maxAppVersion`, préversion gérée). Chaque pull agent est audité (`MARKETPLACE_PULLED`).
- **Droits** : client obligatoire, instance optionnelle devant appartenir au client, `planId` optionnel devant exister, `expiresAt` ISO strictement futur optionnel ; un seul droit `ACTIVE` par `(fiche, client, instance)` (instance nulle distincte) → `409` sinon ; révocation `ACTIVE → REVOKED` (409 si déjà révoqué) ; l'expiration est dérivée à la lecture.
- **Idempotence / audit** : les 12 mutations exigent CSRF, `Idempotency-Key`, step-up, motif ; opérations `MARKETPLACE_PUBLISHER_CREATE|SUSPEND|ACTIVATE`, `MARKETPLACE_LISTING_CREATE|WITHDRAW`, `MARKETPLACE_VERSION_CREATE`, `MARKETPLACE_SECURITY_REVIEW`, `MARKETPLACE_CERTIFY`, `MARKETPLACE_VERSION_PUBLISH|WITHDRAW`, `MARKETPLACE_GRANT_CREATE|REVOKE` (L1/L2) ; audits corrélés `MARKETPLACE_*` ; références `marketplace-publisher:<uuid>`, `marketplace-listing:<uuid>`, `marketplace-version:<uuid>`, `marketplace-grant:<uuid>`.

### 3.9 Support & Customer Success (CC-ADR-019)

- **Migration V11 additive** : `cc_support_ticket`, `cc_support_ticket_event`, `cc_support_diagnostic_consent`, `cc_support_intervention`, `cc_support_article` dans la base admin du CC ; aucune donnée métier ERP, aucune base client, aucune session distante.
- **Tickets** : `category` ∈ `INCIDENT|REQUEST|QUESTION|CHANGE`, `priority` ∈ `P1|P2|P3|P4`, `status` ∈ `OPEN|IN_PROGRESS|WAITING_CUSTOMER|RESOLVED|CLOSED`, numéro `SUP-AAAA-%06d` par année UTC. SLA à la création et recalculés au changement de priorité : réponse P1 1 h / P2 4 h / P3 8 h / P4 24 h ; résolution P1 8 h / P2 24 h / P3 72 h / P4 120 h.
- **SLA dérivés** : `slaResponseState` ∈ `PENDING|OVERDUE|MET|BREACHED` (MET si `firstResponseAt ≤ slaResponseDueAt`) ; `slaResolutionState` ∈ `PENDING|OVERDUE|MET|BREACHED` (MET si `resolvedAt ≤ slaResolutionDueAt`) ; `slaState` global `BREACHED > OVERDUE > CLOSED > MET > ON_TRACK` (MET exige `RESOLVED` avec réponse et résolution MET).
- **Cycle de vie** : `OPEN → IN_PROGRESS|WAITING_CUSTOMER|RESOLVED` ; `IN_PROGRESS ↔ WAITING_CUSTOMER` ; `IN_PROGRESS|WAITING_CUSTOMER → RESOLVED` ; `RESOLVED → CLOSED|IN_PROGRESS` ; `CLOSED` terminal. `RESOLVED` exige `resolutionSummary` 8..1000 et pose `resolvedAt` ; `CLOSED` pose `closedAt` ; réouverture (`RESOLVED → IN_PROGRESS`) efface `resolvedAt` et `resolutionSummary`. La première réponse est posée par le premier commentaire ou par la première transition vers un statut autre que `IN_PROGRESS`. La satisfaction (score 1..5, commentaire ≤ 1000) est unique et réservée aux tickets `RESOLVED|CLOSED`. Un ticket `CLOSED` refuse en `409` assignation, priorité, commentaire, statut, consentement et intervention.
- **Événements** : `CREATED|ASSIGNED|COMMENT|FIRST_RESPONSE|STATUS_CHANGED|PRIORITY_CHANGED|SATISFACTION_RECORDED|DIAGNOSTIC_CONSENT_GRANTED|DIAGNOSTIC_CONSENT_REVOKED|INTERVENTION_CREATED|INTERVENTION_COMPLETED|INTERVENTION_CANCELLED` ; acteur `OPERATOR|SYSTEM`, métadonnées JSONB.
- **Diagnostic sous consentement** : consentement par `(ticket, instance)`, instance du client du ticket, `scope` ∈ `TELEMETRY|REGISTRY|ALL`, `validUntil` ISO futur ≤ 7 jours, un seul consentement `ACTIVE` par couple (même expiré non révoqué) → `409` ; révocation `ACTIVE → REVOKED`. Seuls les consentements `ACTIVE` et dans leur fenêtre ouvrent `GET /diagnostics`, qui renvoie en lecture seule la télémétrie et/ou les instantanés de registry **déjà reçus** pour l'instance selon le périmètre ; chaque lecture est auditée `SUPPORT_DIAGNOSTIC_VIEWED`. L'expiration est dérivée à la lecture.
- **Interventions** : `kind` ∈ `REMOTE_SESSION|ON_SITE|GUIDANCE|CONFIGURATION` ; `PLANNED → COMPLETED` (compte rendu 8..2000, `endedAt ≥ startedAt`, non futur) ou `CANCELLED` ; déclaration tracée uniquement, aucune connexion ni action du CC sur l'instance.
- **Documentation** : `audience` ∈ `INTERNAL|CUSTOMER` ; `slug` normalisé en minuscules `^[a-z][a-z0-9-]{1,59}$` unique ; `DRAFT → PUBLISHED → WITHDRAWN`.
- **Tableau de bord et historique** : `GET /overview` (tickets, SLA, satisfaction, consentements actifs/total, interventions, articles, 6 mois UTC créés/résolus/clôturés) ; `GET /customers/{customerId}/history` (totaux, satisfaction, 20 derniers tickets et interventions, articles `CUSTOMER` publiés) ; `GET /incidents` (priorité `P1|P2`, statut ∉ `RESOLVED|CLOSED`).
- **Idempotence / audit** : les 14 mutations exigent CSRF, `Idempotency-Key`, step-up, motif ; opérations `SUPPORT_TICKET_CREATE|ASSIGN|PRIORITY|COMMENT|STATUS|SATISFACTION`, `SUPPORT_CONSENT_GRANT|REVOKE`, `SUPPORT_INTERVENTION_CREATE|COMPLETE|CANCEL`, `SUPPORT_ARTICLE_CREATE|PUBLISH|WITHDRAW` (L1/L2) ; audits corrélés `SUPPORT_*` ; références `support-ticket:<uuid>`, `support-consent:<uuid>`, `support-intervention:<uuid>`, `support-article:<uuid>`.

### 3.10 Multi-opérateurs et séparation des tâches (L11 — CC-ADR-021)

- **Migration V12 additive** : `cc_operation` gagne `decided_by`, `decided_at`, `decision_reason`, `expires_at`, `payload_hash`, `payload_summary` (tous nullables) ; contrainte `approval_state` étendue à `CANCELLED` et `EXPIRED` ; index partiels `cc_operation_pending_idx` et `cc_operator_session_active_idx`. Aucune nouvelle table.
- **Matrice de permissions** (union des rôles) : `OPERATOR` → `read`, `write` ; `AUDITOR` → `read`, `audit.read` ; `ADMIN` → `read`, `write`, `admin`, `audit.read`. `GET /operator/audit` et `GET /operator/operations/{id}` exigent `audit.read` (`403 CC.FORBIDDEN` sinon). Les rôles sont relus à chaque requête.
- **Double contrôle automatique** : actif dès que le nombre d'administrateurs `ACTIVE` est ≥ 2 (fail-closed). Un administrateur unique reste en repli tracé `approvalMode = SINGLE_OPERATOR` (opération et résumé de charge). Liste fermée d'actions sensibles : `SIGNING_KEY_ROTATE` ; `OPERATOR_CREATE` et `OPERATOR_ROLES_CHANGE` lorsque la cible a le rôle `ADMIN` ou que les rôles demandés le contiennent ; `OPERATOR_DISABLE|ENABLE|PASSWORD_RESET|TOTP_RESET|REVOKE_SESSIONS` lorsque la cible a le rôle `ADMIN`.
- **Cycle d'approbation** : une action sensible reçue sous double contrôle crée une opération `PENDING_APPROVAL` (`execution_state = PENDING_APPROVAL`, `expires_at = now + cc.approval.ttl`, défaut 15 min), audite `APPROVAL_REQUESTED` et répond **`202 Accepted`** `{ operationId, operationType, approvalState, expiresAt }` sans aucun effet métier. S'il n'existe aucun administrateur éligible (hors demandeur et hors cible active) → `409 CC.APPROVAL_UNAVAILABLE`. Approbation par un administrateur distinct du demandeur et de la cible (`403 CC.APPROVAL_FORBIDDEN`) → `APPROVED`, audit `APPROVAL_GRANTED`. Rejet → `REJECTED` (`CANCELLED`), audit `APPROVAL_REJECTED`. Annulation par le demandeur → `CANCELLED`, audit `APPROVAL_CANCELLED`. Échéance → `EXPIRED`, audit `APPROVAL_EXPIRED` (acteur `SYSTEM`).
- **Exécution unique** : une fois `APPROVED`, seul le demandeur peut relancer sa requête d'origine (même `Idempotency-Key`, même charge) avec un nouveau step-up ; l'opération passe `SUCCEEDED` et enregistre `result_reference` ; toute seconde exécution est refusée (`409 CC.CONFLICT`). Le rejeu d'une opération complétée renvoie le résultat enregistré sans nouvel effet.
- **Empreinte de charge** : `payload_hash` = SHA-256 hex du JSON canonique `{ operationType, targetType, targetId, requestedBy, reason, params }` (clés triées, sans espaces) ; seul le hash et un `payloadSummary` non secret sont persistés — aucun mot de passe, secret TOTP ni clé de secours n'entre dans la charge. Charge différente sur la même clé → `409 CC.APPROVAL_PAYLOAD_MISMATCH`. Demandes `PENDING_APPROVAL`/`APPROVED` rejouées → `202` tant que non expirées et charge identique ; `REJECTED`/`CANCELLED`/`EXPIRED` → `409` codes dédiés ; même clé pour un autre type d'opération → `409 CC.CONFLICT`.
- **Traçabilité** : audits `APPROVAL_REQUESTED|GRANTED|REJECTED|CANCELLED|EXPIRED` ; l'audit d'exécution (`OPERATOR_CREATED`, `SIGNING_KEY_ROTATED`, …) porte `approvalMode`, `approvalOperationId` et `approverOperatorId` en double contrôle, `approvalMode = SINGLE_OPERATOR` en contrôle simple sensible.
- **Sessions** : plafond `cc.security.max-sessions` (défaut 5) par opérateur ; à la connexion, les sessions actives les plus anciennes sont révoquées (`OPERATOR_SESSION_EVICTED`). Liste ADMIN des sessions actives (`GET /operator/operators/{id}/sessions`) et révocation ciblée immédiate (`POST …/sessions/{sessionId}/revoke`, contrôle simple, audit `OPERATOR_SESSION_REVOKED`, `404` si la session n'est plus active).

### 3.11 Mesure continue des SLO (L12 — CC-ADR-022)

- **Migration V13 additive** : table `cc_slo_minute` (`bucket_start`, `endpoint` ∈ `health|login|heartbeat|license`, `requests`, `errors`, `le_50`, `le_100`, `le_200`, `le_300`, `le_500`, `le_1000`, `le_2000`, `le_5000`, `le_10000`, `le_inf`, `max_ms`, `updated_at`), clé primaire `(bucket_start, endpoint)`, index `cc_slo_minute_bucket_idx`.
- **Échantillonnage** : `2xx` = succès mesuré, `5xx` et `429` = erreur, autres `4xx` ignorés ; accumulateurs en mémoire par minute vidés en upsert additif (défaut 30 s), rétention 35 jours. Percentiles **conservateurs** (borne supérieure du bucket, minimum 50 ms).
- **Lecture** : `GET /operator/slo/overview?window=…` (session `read`), défaut `24h`, fenêtre inconnue → `400 CC.VALIDATION_FAILED`. Pas d'agrégation : 1 min (1 h), 10 min (24 h), 1 h (7 j), 6 h (28 j). Aucun ETag.
- **Statuts** : disponibilité `BREACH` sous la cible / `WARN` si budget restant < 25 % ; latence `BREACH` > cible p95 / `WARN` > 80 % ; sauvegarde `WARN` > 24 h, `BREACH` > 48 h ; restauration `WARN` > 90 j ou > 4 h ; `NOT_CONFIGURED` si `CC_SLO_STATUS_DIR` absent.
- **Alertes** : `SLO_NO_DATA`, `SLO_AVAILABILITY_BREACH`, `SLO_AVAILABILITY_BUDGET_LOW`, `SLO_LATENCY_BREACH`, `SLO_BACKUP_MISSING`, `SLO_BACKUP_STALE`, `SLO_RESTORE_NOT_MEASURED`, `SLO_RESTORE_STALE`, `SLO_RESTORE_SLOW` ; journalisées sans attendre la console (`SLO_ALERT <CODE> <sujet> <message>`), effacement journalisé `SLO_ALERTS_CLEARED`.
- **Manifestes** : `CC_SLO_STATUS_DIR` optionnel, JSON non secrets `cc-backup-*.json` et `restore-*.json` déposés par les scripts de sauvegarde/restauration ; lecture seule côté Control Center.

### 3.12 Site marchand public et espace client (L13 — CC-ADR-023)

- **Migration V14 additive** (`V14__portal_commerce.sql`) : `cc_portal_account` (e-mail unique normalisé, hash BCrypt, `customer_id`), `cc_portal_session` (hashes SHA-256 du jeton et du CSRF, expiration, révocation), `cc_portal_checkout` (montants HT/TVA/TTC, `provider` ∈ `STRIPE|MANUAL`, statut `PENDING|COMPLETED|CANCELLED|FAILED`, liens abonnement/facture/instance/licence, index unique partiel fournisseur/session), `cc_portal_payment_event` (unique `(provider, event_id)`), extension de `cc_billing_payment.method` à `CARD`.
- **Public `/control/v1/public/**`** (sans session opérateur) : `GET /catalog` (offres `ACTIVE`, éditions actives, catalogue marketplace filtré édition/catégorie/éditeur/curseur, limite 50) ; `POST /auth/register` (société, nom, e-mail, mot de passe 12–200 ; `409` si e-mail déjà pris) ; `POST /auth/login` (compte désactivé → `403 CC.ACCOUNT_DISABLED`, échec → `401 CC.INVALID_CREDENTIALS`) ; `POST /auth/logout` (idempotent) ; `POST /webhooks/stripe` (corps brut + `Stripe-Signature`, `503 CC.PAYMENT_PROVIDER_DISABLED` si secret vide, `400` si signature absente/invalide/expirée).
- **Session portail** : cookie `cc_portal_session` HttpOnly / SameSite=Lax / Secure en prod, TTL `cc.portal.session-ttl` (24 h) ; jeton et jeton CSRF stockés **hachés** (SHA-256) ; `GET /account/me` retourne le profil et **tourne** le jeton CSRF ; en-tête `X-CSRF-Token` obligatoire sur toute mutation du compte (`403 CC.CSRF_INVALID` sinon) ; toute ressource d'un autre compte → `404`.
- **Espace client `/control/v1/account/**`** : `GET /me` ; `GET|POST /checkouts` (création sur offre active, édition compatible, calcul serveur HT/TVA/TTC ; `201` avec `paymentUrl` Stripe ou commande `MANUAL` en attente) ; `GET /checkouts/{id}` ; `POST /checkouts/{id}/cancel` (virement en attente uniquement, `409` sinon) ; `GET /subscriptions` ; `GET /invoices` et `GET /invoices/{id}` (paiements inclus) ; `GET /instances` (état de licence) ; `POST /instances/{id}/enrollment-tokens` (jeton brut affiché une seule fois).
- **Stripe Checkout** : appel HTTP sortant direct à `{CC_STRIPE_API_BASE}/v1/checkout/sessions` (sans SDK), `CC_PORTAL_PAYMENT_MODE=auto` choisit Stripe si `CC_STRIPE_SECRET_KEY` est fournie, sinon virement manuel ; mode `stripe` forcé sans clé → `503 CC.PAYMENT_PROVIDER_DISABLED`. Aucune donnée carte n'est reçue ni stockée par le Control Center.
- **Webhooks Stripe** : HMAC-SHA256 `Stripe-Signature` (`t=…,v1=…`, tolérance `CC_STRIPE_WEBHOOK_TOLERANCE` PT5M, plusieurs `v1` acceptés) ; événements `checkout.session.completed` (`PROCESSED`), `expired`/`async_payment_failed` (échec), autres types `IGNORED` et enregistrés ; rejeu d'un `event_id` déjà vu → `DUPLICATE` sans second effet ; session/référence ou montant/devise incohérents → commande `FAILED`, événement `REJECTED`, audit.
- **Provisionnement** : à la confirmation (webhook ou opérateur), une opération idempotente crée abonnement `ACTIVE`, facture `PAID`, paiement (`CARD` référence `STRIPE:<sessionId>` ou `BANK_TRANSFER` avec référence saisie), instance `PENDING`, licence `ACTIVE` ; audit `PORTAL_CHECKOUT_COMPLETED` corrélé à l'opération (`PortalProvisioningService`). Rejeu de confirmation → même résultat, sans doublon.
- **Opérateur `/control/v1/operator/portal/**`** (permission `read` pour la lecture ; mutations avec session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`) : `GET /checkouts?status&limit`, `GET /checkouts/{id}`, `POST /checkouts/{id}/confirm` (référence ≤ 120, motif ≤ 500), `POST /checkouts/{id}/cancel` (motif ≤ 500).
- **Console** : routes publiques `/tarifs`, `/inscription`, `/connexion` et route protégée `/portail` (gardes dédiées, signaux, `OnPush`, retour Stripe `?checkout=success|cancel`) ; le champ paiement affiche `CARD` = « Carte bancaire ».

### 3.13 Identité OIDC, MFA portail et authenticité (L14 — CC-ADR-024)

- **Migration V15 additive** (`V15__oidc_identity_and_authenticity.sql`) : `cc_portal_account` étendu (`mfa_totp_secret_enc`, `mfa_enabled`, `mfa_enabled_at`) ; `cc_oidc_client` (client_id unique, hash SHA-256 du secret pour `CONFIDENTIAL`, type, édition, redirects, scopes, statut) ; `cc_oidc_auth_code` (hash, PKCE S256, consommation atomique) ; `cc_oidc_refresh_token` (hash unique, famille, rotation, révocation par famille).
- **OIDC public `/control/v1/oidc/**`** : `GET /.well-known/openid-configuration` (découverte : issuer, endpoints, `EdDSA`, `S256`, scopes, claims) ; `GET /jwks` (clés publiques OKP/Ed25519 actives et historiques) ; `GET /authorize` (Authorization Code + PKCE S256 ; sans session portail → `302` vers `/connexion?redirect=…` ; erreurs de scope/PKCE/nonce renvoyées sur `redirect_uri` ; client/redirect inconnus → `400 CC.OIDC_INVALID_REQUEST` ; client désactivé → `400 CC.OIDC_CLIENT_DISABLED`) ; `POST /token` (form-urlencoded, `Cache-Control: no-store` ; grants `authorization_code` et `refresh_token` ; authentification `client_secret_basic`, `client_secret_post` ou `none` pour les clients publics, secret interdit aux clients publics ; `{access_token, token_type, expires_in, id_token, refresh_token?, scope}` ; erreurs OAuth `{error, error_description?}` ; refresh à usage unique, rejeu → `invalid_grant` et révocation de toute la famille + audit `OIDC_REFRESH_REUSE_DETECTED`) ; `GET /userinfo` (Bearer, claims filtrés par scopes) ; `POST /revoke` (form-urlencoded, révoque un refresh et sa famille, `200` idempotent).
- **Jetons** : JWT EdDSA signés par la clé de signature du CC (`kid` dans JWKS) ; ID token `aud=client_id`, access token `aud=CC_OIDC_AUDIENCE` (défaut `authority-control-center`), claim `authority_edition` si le client est rattaché à une édition ; `refresh_token` émis uniquement avec le scope `offline_access` ; TTL par défaut code 5 min, access 15 min, ID 1 h, refresh 30 j (`cc.oidc.*`).
- **Registre opérateur `/control/v1/operator/oidc/clients`** : `GET` (permission `read`) ; `POST` création, `POST /{id}/disable`, `POST /{id}/enable` (réservés `ADMIN`, session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, motif 8–500). `PUBLIC|CONFIDENTIAL` ; `redirectUris` 1–10 HTTPS ou loopback HTTP sans fragment ni wildcard ; scopes parmi `openid profile email offline_access` ; édition active si fournie ; `client_id` normalisé `cc-<slug>-<8 hex>`. Le secret d'un client confidentiel est renvoyé **une seule fois** à la création (`{client, clientSecret}`), seul son hash est stocké ; rejeu idempotent sans secret. Audits `OIDC_CLIENT_CREATED|DISABLED|ENABLED`.
- **Connexion portail avec MFA** : si la MFA est activée, `POST /public/auth/login` renvoie `200 {mfaRequired:true, mfaToken, expiresInSeconds}` **sans cookie** ; `POST /public/auth/mfa/verify` (`{mfaToken, code}` 6 chiffres, TTL 5 min) ouvre la session (`200 PortalSessionResponse` + cookie + CSRF). Mauvais code → `401 CC.MFA_CODE_INVALID` ; défi invalide/expiré → `401 CC.MFA_CHALLENGE_INVALID`.
- **Sécurité du compte `/control/v1/account/**`** (session portail + CSRF sur mutations) : `POST /mfa/setup` (`{secret, otpauthUri}`, secret chiffré AES-GCM, audit `PORTAL_MFA_SETUP_STARTED`), `POST /mfa/enable` (`{code}`, `204`), `POST /mfa/disable` (`{password, code}`, `204` ou `403 CC.MFA_DISABLE_REFUSED`), `GET /sessions` (liste `{id, current, createdAt, expiresAt, ipAddress?, userAgent?}`), `POST /sessions/{id}/revoke` (`204`, efface le cookie si session courante), `POST /sessions/revoke-others` (`{revoked}`). `GET /account/me` expose `mfaEnabled`.
- **Authenticité `/control/v1/public/authenticity/verify`** : `POST {envelope:{v:1, alg:"ed25519", keyId, payload, signature}}` ; réponse `{valid, signatureValid, state, keyId, keyStatus, payloadHash, graceDays, verifiedAt, offlineCacheUntil, error?, assertion}` ; états `VALID|GRACE|EXPIRED|REVOKED|INVALID_SIGNATURE|UNKNOWN_KEY|INVALID_DOCUMENT` ; `valid` exige signature valide et état `VALID|GRACE` ; l'état de licence en base (révocation) prime ; l'assertion signée porte `assertionVersion`, `issuer`, `subjectHash`, `state`, `keyId`, `verifiedAt`, `offlineCacheUntil` ; enveloppe mal formée → `400 CC.VALIDATION_FAILED`. Politique client et déclinaison par édition : [`IDENTITY-AND-AUTHENTICITY-ADAPTERS.md`](IDENTITY-AND-AUTHENTICITY-ADAPTERS.md).
- **Console** : `/connexion` (seconde étape MFA) et `/portail` (section « Sécurité du compte » : MFA, sessions actives, révocation).

### 3.14 Observabilité, alertes et support distant (L15 — CC-ADR-025)

- **Migration V16 additive** (`V16__observability_alerts_and_remote_support.sql`) : `cc_alert_delivery` (canal `WEBHOOK`, `alert_code`, `severity`, `dedupe_key`, `attempt`, `status` `SENT|FAILED`, `http_status`, `error`, `duration_ms`, `created_at`), `cc_support_remote_session` (ticket, client, instance, abonnement, consentement, statut `ACTIVE|ENDED|REVOKED|EXPIRED`, `reason`, `opened_at/by`, `expires_at`, `ended_at/by/reason`), `cc_support_remote_action` (`action_type`, `parameters`, `command_id`, `outcome` `ALLOWED|DENIED`, `denial_code`, `actor_id`, `idempotency_key`, `occurred_at`) ; `cc_support_ticket_event.event_type` élargi à `REMOTE_SESSION_OPENED|ENDED|REVOKED|EXPIRED` et `REMOTE_COMMAND_REQUESTED`.
- **Métriques Prometheus** : `GET /control/v1/metrics/prometheus` (hors session opérateur), hors Actuator qui reste limité à `health,info`. Si `CC_METRICS_SCRAPE_TOKEN` est vide → `404 CC.NOT_FOUND` ; `Authorization: Bearer <jeton>` absent ou incorrect → `401 CC.UNAUTHORIZED` (comparaison en temps constant). Succès → `200`, `Content-Type: text/plain; version=0.0.4; charset=utf-8`, `Cache-Control: no-store`. Jauges Micrometer (exportées en snake_case Prometheus) : `cc.business.*` (`customers.active`, `instances.active`, `installations.active`, `licenses.issued|revoked`, `subscriptions.active`, `invoices.open`, `tickets.open`, `portal_accounts.active`, `oidc_clients.active`, `approvals.pending`, `alert_deliveries.failed`), `cc.build.info{version}`, `cc.slo.availability.percent`, `cc.slo.requests{endpoint}`, `cc.slo.errors{endpoint}`, `cc.slo.p95.ms{endpoint}` — aucun secret ni identité nominative. `http.server.requests` est désactivé.
- **Canaux d'alerte** (session opérateur, permission `read`) : `GET /control/v1/operator/alerts/channels` → `{channels:[{key, configured, detail}], repeatIntervalSeconds, retryDelaySeconds, maxAttempts, generatedAt}` ; canaux `LOG` (toujours actif) et `WEBHOOK` (configuré si `CC_ALERT_WEBHOOK_URL` et `CC_ALERT_WEBHOOK_SECRET` sont fournis, jamais exposés). `GET /control/v1/operator/alerts/deliveries?limit=…` (défaut 50, borné) → `{items:[{id, channel, alertCode, severity, dedupeKey, attempt, status, httpStatus, error, durationMs, createdAt}]}`.
- **Livraison des alertes** : `SloAlertMonitor` évalue les SLO et transmet les alertes `WARN|CRITICAL` (hors `INFO`) aux canaux actifs ; clé de déduplication `code:subjectId:severity`, pas de nouvelle livraison avant `CC_ALERT_REPEAT_INTERVAL` ; échec réseau ou statut non 2xx → nouvelle tentative après `CC_ALERT_RETRY_DELAY` jusqu'à `CC_ALERT_MAX_ATTEMPTS` ; chaque tentative `SENT|FAILED` est historisée dans `cc_alert_delivery` sans secret. Webhook : `POST` JSON de charge v1 `{version:1, source:"authority-control-center", code, severity, subjectType, subjectId, subjectLabel, message, observedAt}` avec en-têtes `X-CC-Signature: sha256=<hex(HMAC-SHA256(secret, timestamp + "." + corps brut))>`, `X-CC-Timestamp` et `X-CC-Alert-Id` ; timeout `CC_ALERT_WEBHOOK_TIMEOUT`.
- **Alerte de test** : `POST /control/v1/operator/alerts/test` (session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, corps `{reason}` 8..500) → `200 DeliveryView` ; crée une opération `ALERT_TEST_SEND` et l'audit `ALERT_TEST_SENT` ; alerte `ALERT_TEST` de sévérité `INFO` ; sans clé d'idempotence → `400 CC.IDEMPOTENCY_REQUIRED`, step-up invalide → `403 CC.STEP_UP_REQUIRED`/`CC.CSRF_INVALID` ; rejeu idempotent sans second envoi ; canal `WEBHOOK` non configuré → `409 CC.CONFLICT` (seul le canal `LOG` est alors livré).
- **Support distant — préconditions** : `POST /control/v1/operator/support/tickets/{ticketId}/remote-sessions` (session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, corps `{consentId, reason}` 8..500) → `200 SessionDetail` (idempotent : même session en rejeu). Exige un consentement de diagnostic `scope = ALL` `ACTIVE` et non expiré du couple ticket/instance, un abonnement de facturation `ACTIVE` couvrant la date du jour (`startsOn <= today` et `endsOn` absent ou `>= today`), et aucune autre session `ACTIVE` pour ce ticket/instance. Refus : `409 CC.REMOTE_CONSENT_REQUIRED` (consentement absent, non `ALL` ou expiré), `409 CC.REMOTE_SUBSCRIPTION_REQUIRED` (aucun abonnement actif), `409 CC.CONFLICT` (seconde session active). `expiresAt = min(now + CC_SUPPORT_REMOTE_SESSION_TTL, now + CC_SUPPORT_REMOTE_SESSION_MAX_TTL, consent.validUntil)`.
- **Support distant — lecture** (session opérateur, permission `read`) : `GET /control/v1/operator/support/tickets/{ticketId}/remote-sessions` → `{items:[SessionView]}` ; `GET /control/v1/operator/support/remote-sessions/{id}` → `SessionDetail {session, actions}` ; `GET /control/v1/operator/support/remote-sessions/{id}/views/{kind}` avec `kind` ∈ `TELEMETRY|REGISTRY|COMMANDS|LICENSE` → `RemoteView {kind, sessionId, instanceId, generatedAt, data}`. Les vues ne lisent que des données **déjà reçues** (télémétrie, registry, commandes, licence de l'instance) ; chaque vue autorisée persiste une action `VIEW_<KIND>` `ALLOWED` et l'audit `SUPPORT_REMOTE_VIEWED`. Session expirée → `EXPIRED` à la lecture ; `409 CC.REMOTE_SESSION_INACTIVE` ; refus persisté `DENIED` + audit `SUPPORT_REMOTE_DENIED` + événement de ticket associé.
- **Support distant — commandes** : `POST /control/v1/operator/support/remote-sessions/{id}/commands` (session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, corps `{installationId, commandType, parameters?, expiresAt?, reason}` 8..500) → `200 RemoteCommandView {actionId, sessionId, commandId, installationId, commandType, status, issuedAt, expiresAt, completedAt, result}`. Liste blanche fermée : `HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY` ; toute autre valeur → `400 CC.VALIDATION_FAILED`. La commande est émise par la liste blanche signée existante (`CommandService.issue`, opérations `SUPPORT_REMOTE_COMMAND` et `COMMAND_ISSUE`) et tracée `REQUEST_COMMAND` `ALLOWED`, audit `SUPPORT_REMOTE_COMMAND_REQUESTED` et événement `REMOTE_COMMAND_REQUESTED` ; installation hors instance ou inconnue → `400 CC.VALIDATION_FAILED` / `404 CC.NOT_FOUND` ; refus (session inactive, hors périmètre, expiration) → `DENIED` persisté + `SUPPORT_REMOTE_DENIED`.
- **Support distant — clôture** : `POST /control/v1/operator/support/remote-sessions/{id}/end` et `POST /control/v1/operator/support/remote-sessions/{id}/revoke` (session, CSRF, `X-Step-Up-Code`, `Idempotency-Key`, corps `{reason}` 8..500) → `200 SessionDetail` ; `end` pose `ENDED` (`endedBy`, `endedReason`), `revoke` pose `REVOKED` ; rejeu idempotent sans second effet, session déjà terminée → `409 CC.CONFLICT`. La révocation ou l'expiration du consentement `ALL` révoque immédiatement les sessions actives liées (`endedReason = "Consent revoked"`), événements `REMOTE_SESSION_REVOKED|EXPIRED` et audits corrélés.
- **SessionView** : `{id, ticketId, ticketNumber, customerId, instanceId, instanceName, subscriptionId, planCode, planName, consentId, status, reason, openedAt, openedBy, expiresAt, endedAt, endedBy, endedReason, active}`. **ActionView** : `{id, sessionId, actionType, parameters, commandId, outcome, denialCode, actorId, occurredAt}`.
- **Audits** : `SUPPORT_REMOTE_VIEWED`, `SUPPORT_REMOTE_DENIED`, `SUPPORT_REMOTE_SESSION_OPENED|ENDED|REVOKED|EXPIRED`, `SUPPORT_REMOTE_COMMAND_REQUESTED`, `ALERT_TEST_SENT` ; **opérations** : `SUPPORT_REMOTE_SESSION_OPEN|END|REVOKE`, `SUPPORT_REMOTE_COMMAND` (+ `COMMAND_ISSUE` de la liste blanche), `ALERT_TEST_SEND` ; **événements de ticket** : `REMOTE_SESSION_OPENED|ENDED|REVOKED|EXPIRED`, `REMOTE_COMMAND_REQUESTED`.
- **Console** : page `/slo` (section « Canaux d’alerte » : état des canaux, alerte de test, historique des livraisons) et page `/support` (section « Console de support distant » : ouverture, sessions, vues, commandes, fin/révocation).

### 3.15 Démarrage automatique runtime — bootstrap de l'installation (L16 — CC-ADR-026)

- **Aucune migration** : le bundle est calculé à la lecture depuis les tables existantes ; Flyway reste en V1–V16. L'audit utilise `cc_audit_event`.
- **Endpoint** : `GET /control/v1/installations/current/bootstrap`, authentifié par la signature de requête de l'installation (mêmes en-têtes et fenêtre de décalage que les autres routes agent ; l'endpoint est déclaré `permitAll` dans Spring Security car `AgentService.authenticate` porte le contrôle). Réponse `200` `Cache-Control: no-store`. Refus d'authentification : `403 CC.SIGNATURE_INVALID`, `CC.SIGNATURE_TIMESTAMP_SKEW`, `CC.INSTALLATION_UNKNOWN` ; installation révoquée : audit `INSTALLATION_AUTH_REJECTED` (`reason=REVOKED`) et `403 CC.INSTALLATION_REVOKED`.
- **Contrôles d'activité** : instance absente ou non `ACTIVE` → `403 CC.INSTANCE_INACTIVE` ; client absent ou non `ACTIVE` → `403 CC.CUSTOMER_INACTIVE`. Chaque refus est audité `RUNTIME_BOOTSTRAP_REFUSED` (cible `INSTALLATION`, métadonnée `reason = INSTANCE_INACTIVE|CUSTOMER_INACTIVE`), persisté même en cas de rollback applicatif (`appendAlways`).
- **Réponse** : `{ serverTime, installation: { id, instanceId, status, appVersion, platform, hostname, enrolledAt, lastSeenAt, lastHealth }, instance: { id, customerId, tenantId, name, edition, environment, status }, customer: { id, name }, license: { state, document }, entitlement: { state, assignmentId, document }, signing: { algorithm, keyId, publicKey }, bundle: { v, alg, keyId, payload, signature } }`. Tous les champs sont présents, y compris les valeurs nulles (`@JsonInclude(ALWAYS)`).
- **États** : licence `ACTIVE|GRACE|EXPIRED|REVOKED|NONE` (document servi pour `ACTIVE|GRACE|EXPIRED`, `null` sinon) ; entitlement `ACTIVE|SCHEDULED|EXPIRED|REVOKED|NONE` (document servi uniquement pour `ACTIVE`, `null` sinon ; une affectation révoquée n'étant plus `ASSIGNED`, l'état courant est `NONE` avec `assignmentId = null`).
- **Bundle** : enveloppe Ed25519 v1 `{v:1, alg:"ed25519", keyId, payload, signature}` (base64url sans padding) signée par la clé `ACTIVE`. `payload` : `bundleVersion=1`, `issuer="authority-control-center"`, `installationId`, `instanceId`, `customerId`, `edition`, `environment`, `licenseState`, `entitlementState`, `licenseDocumentHash?`, `entitlementDocumentHash?`, `issuedAt`, `refreshAfter`, `offlineCacheUntil`. Les hashs (SHA-256 hex du JSON canonique du `payload` du document signé) ne sont présents que si le document correspondant est non nul ; ils sont omis (pas de valeur `null`) sinon.
- **Fenêtres** : `refreshAfter = min(now + CC_RUNTIME_BOOTSTRAP_REFRESH_AFTER (défaut PT15M), offlineCacheUntil)`, `offlineCacheUntil = now + CC_RUNTIME_BOOTSTRAP_OFFLINE_TTL (défaut PT24H)`. `serverTime = issuedAt`.
- **Audit de succès** : `RUNTIME_BOOTSTRAP_PULLED` avec `licenseState`, `entitlementState`, `edition`, `keyId`, `offlineCacheUntil`. Aucun secret dans la réponse.
- **Politique cliente** (vérification de la signature via l'historique des clés, liaison des identifiants, fraîcheur/anti-rejeu, vérification des documents et hashs, cache atomique, échec fermé après `offlineCacheUntil`, limites d'échéance/grâce) : [`IDENTITY-AND-AUTHENTICITY-ADAPTERS.md`](IDENTITY-AND-AUTHENTICITY-ADAPTERS.md) §7 ; client runtime de référence livré en L17 (CC-ADR-027) : `tools/gate6/runtime-client.mjs`.

### 3.16 Intégration cliente du démarrage runtime (L17 — CC-ADR-027)

- **Aucune migration** : Flyway reste V1–V16 ; la rotation met à jour `cc_installation.public_key`, l'opération et l'audit utilisent `cc_operation` et `cc_audit_event`.
- **Enrôlement lié** : `POST /control/v1/installations/enroll` retourne aussi `edition` et `environment` de l'instance activée (avec `installationId`, `instanceId`, `client { id, name }`), sans aucune clé privée ni secret ; jeton toujours à usage unique (`403 CC.ENROLLMENT_TOKEN_INVALID` au rejeu).
- **Empreinte de clé d'installation** : `InstallationView` expose `keyFingerprint` = SHA-256 hex minuscules de la clé publique SPKI décodée (vue opérateur `/instances/{id}`, réponses `revoke`/`rotate-key`) ; la console **Instances** l'affiche et propose l'action « Rotation clé ».
- **Rotation de clé d'installation** : `POST /control/v1/operator/installations/{id}/rotate-key` — session opérateur (`write`), CSRF, `X-Step-Up-Code`, `Idempotency-Key` obligatoire (`400 CC.IDEMPOTENCY_REQUIRED`), corps `{ publicKey, reason }`. Réponses : `200 InstallationView` ; `400 CC.VALIDATION_FAILED` (clé Ed25519 invalide) ; `403 CC.STEP_UP_REQUIRED` ; `404 CC.NOT_FOUND` ; `409 CC.CONFLICT` (installation non `ACTIVE`, même empreinte, ou changement concurrent). Opération `INSTALLATION_KEY_ROTATE` (cible `INSTALLATION`, risque `L2`, clé d'idempotence, `resultReference=installation:<id>`) ; audit `OPERATOR`/`INSTALLATION_KEY_ROTATED` (`operationId`, `instanceId`, `keyFingerprint`, `previousKeyFingerprint`). Rejeu d'une même clé d'idempotence : même vue sans doublon ; clé déjà utilisée pour un autre type d'opération : `409 CC.CONFLICT`.
- **Effet agent** : l'ancienne clé est refusée immédiatement (`403 CC.SIGNATURE_INVALID`) ; la nouvelle clé signe les requêtes suivantes. La liaison `installationId`/`instanceId`/`customerId`/`edition`/`environment` et la clé de signature du Control Center sont inchangées.
- **Client runtime de référence** : `tools/gate6/runtime-client.mjs` implémente la politique §7 (vérification du bundle et des documents avec codes stables `BUNDLE_*`/`LICENSE_*`/`ENTITLEMENT_*`, cache atomique versionné sans secret, anti-rejeu persistant, évaluation hors ligne `CACHE_EXPIRED`/`LICENSE_REQUIRED`/`LICENSE_REVOKED`/`LICENSE_EXPIRED`/`ENTITLEMENT_INACTIVE`/`ENTITLEMENT_NOT_EFFECTIVE`/`ENTITLEMENT_EXPIRED`, maintien en `GRACE`, purge du cache sur `403 CC.INSTALLATION_REVOKED|CC.INSTALLATION_UNKNOWN|CC.INSTANCE_INACTIVE|CC.CUSTOMER_INACTIVE`, `NETWORK_ERROR` sans purge).
- **Preuve** : `tools/gate6/runtime-client-e2e.mjs` 45/45 sur base jetable (`authority_cc_gate6_client`).

### 3.17 Diagnostics de flotte du démarrage runtime (L18 — CC-ADR-028)

- **Migration V17 index-only** : `V17__fleet_bootstrap_diagnostics.sql` crée `cc_audit_event_target_idx (target_type, target_id, sequence DESC)` et `cc_audit_event_action_idx (action, sequence DESC)` ; aucune table, colonne ni donnée nouvelle.
- **Endpoint opérateur** : `GET /control/v1/operator/installations/{id}/bootstrap-diagnostics` (session opérateur, permission `read`) retourne un diagnostic en lecture seule, sans écriture d'audit. Contrôles : sans session → `401 CC.SESSION_REQUIRED` ; installation inconnue → `404 CC.NOT_FOUND`. Aucun secret ni clé privée dans la réponse.
- **Structure de réponse** : `{ generatedAt, installation{ id, instanceId, instanceName, edition, environment, status, keyFingerprint, hostname, appVersion, platform, enrolledAt, lastSeenAt, lastHealth?, revokedAt?, revokedReason? }, state, staleAfterSeconds, lastPull?, lastRefusal?, offlineCacheUntil?, offlineCacheActive, counts{ pulledTotal, refusedTotal, authRejectedTotal, pulled24h, refused24h }, recentEvents[20]{ sequence, occurredAt, action, metadata, correlationId } }`. `lastPull` provient du dernier `RUNTIME_BOOTSTRAP_PULLED` (`sequence`, `occurredAt`, `licenseState`, `entitlementState`, `edition`, `keyId`, `offlineCacheUntil`, `correlationId`) ; `lastRefusal` du dernier `RUNTIME_BOOTSTRAP_REFUSED` ou `INSTALLATION_AUTH_REJECTED` (`sequence`, `occurredAt`, `action`, `reason`, `correlationId`) ; `offlineCacheActive = offlineCacheUntil > now`.
- **Règle d'état** (`BootstrapDiagnostics.State`, domaine pur) : `REVOKED` si l'installation est révoquée ; sinon `NEVER_PULLED` si aucun pull ni refus ; sinon `REFUSED` si le dernier refus est plus récent que le dernier pull (ou sans pull) ; sinon `STALE` si le dernier pull est strictement plus ancien que `staleAfterSeconds` ; sinon `HEALTHY`. `staleAfterSeconds` provient de `CC_RUNTIME_BOOTSTRAP_DIAGNOSTICS_STALE_AFTER` (défaut `PT24H`).
- **Compteurs** : `pulledTotal` et `pulled24h` comptent `RUNTIME_BOOTSTRAP_PULLED` ; `refusedTotal` compte `RUNTIME_BOOTSTRAP_REFUSED` ; `authRejectedTotal` compte `INSTALLATION_AUTH_REJECTED` ; `refused24h` compte les deux actions de refus sur 24 h.
- **Filtres du journal d'audit** : `GET /control/v1/operator/audit` accepte `targetType`, `targetId` et `action` (en plus de `cursor` et `limit`), appliqués en SQL avant la pagination ; `targetId` sans `targetType` ou valeur hors motif → `400 CC.VALIDATION_FAILED` ; permission `audit.read` inchangée.
- **Observabilité** : jauges Prometheus `cc.business.runtime_bootstrap.pulls_24h`, `cc.business.runtime_bootstrap.refusals_24h` (les deux actions de refus) et `cc.business.runtime_bootstrap.stale_installations` (installations `ACTIVE` en état `STALE`), exposées en `cc_business_runtime_bootstrap_*`. Alertes de supervision (`GET /operator/supervision/overview`, filtre `edition` respecté) : `RUNTIME_BOOTSTRAP_REFUSING` (état `REFUSED`, `WARN`, `subjectType=INSTALLATION`, `observedAt=lastRefusalAt`) et `RUNTIME_BOOTSTRAP_STALE` (état `STALE`, `WARN`, `observedAt=lastPullAt`), installations `ACTIVE` uniquement, plafond de 20 par type ; `NEVER_PULLED` et `REVOKED` sans alerte.
- **Console** : page **Audit** avec carte « Filtres » (cible type/identifiant, action, Filtrer/Effacer, filtres conservés au chargement des pages) ; page **Instances** avec action « Diagnostic », panneau de diagnostic (état, dernier pull/refus, cache hors ligne, compteurs, 20 événements récents) et badge d'état dans la ligne de l'installation.
- **Preuve** : `tools/gate6/fleet-diagnostics-e2e.mjs` 47/47 sur base jetable (`authority_cc_gate6_fleet`).

## 4. Événements (contrats documentés, livraison différée — DEC-007)

`InstanceRegistered`, `InstanceHeartbeatReceived`, `InstanceHealthChanged`, `LicenseIssued`, `LicenseStatusChanged`, `EntitlementAssignmentChanged`, `OperationApproved`, `OperationSucceeded`, `OperationFailed`, `InstallationRevoked`. Enveloppe prévue : `{ eventId, type, schemaVersion, occurredAt, correlationId, aggregateId, payload }`. Livraison fiable (outbox/inbox) seulement si un besoin est prouvé et un ADR accepté.

## 5. Compatibilité et dérive

- Version majeure dans le chemin (`/v1`) ; évolutions mineures additives ; champs inconnus rejetés côté serveur (strict), tolérés côté client.
- `control-v1.openapi.yaml` est la référence ; un test de dérive CI compare l'API générée au fichier versionné (patron authority-pro `OpenApiContractDriftTest`).
- Toute rupture exige `/v2` et une période de coexistence N/N-1.
