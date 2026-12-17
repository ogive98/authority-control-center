# AUDIT AUTHORITY PRO — Phase 0 (Control Center)

- **Date** : 2026-12-17
- **Programme** : AUTHORITY PRO Control Center — phase 0 « Audit »
- **Statut** : constats établis, soumis à acceptation (Gate 0)
- **Périmètre audité** : dépôt `C:\Users\admin\Documents\authority-pro` (socle), dépôt legacy `C:\Users\admin\Documents\Qoder\2026-10-12\f0a3f41f\authority` (ERP pilote Fattorie Covelli), verticale TS locale `C:\Users\admin\Documents\Authority Control Center` (gelée), pack `docs/pack-control-center/` (cahier des charges + blueprint).
- **Méthode** : lecture du code, des tests, des migrations et des workflows ; vérification `git` ; aucun build ni test exécuté pendant l'audit ; aucune modification des dépôts audités. Les affirmations issues de documents seuls sont marquées `DOCUMENTED_ONLY`.

Statuts utilisés : `EXISTING_VERIFIED`, `PARTIALLY_IMPLEMENTED`, `DOCUMENTED_ONLY`, `TO_DESIGN`, `PLANNED`, `DEFERRED`, `REJECTED`.

> **Amendement de périmètre (2026-12-17, CC-ADR-009)** : ce projet concerne **AUTHORITY PRO uniquement**. Le dépôt legacy AUTHORITY, la verticale TS et le pack restent audités à titre de contexte historique ; ils sont **hors périmètre cible** et ne constituent ni une contrainte de compatibilité ni une source de réutilisation.

---

## 1. Dépôts et chemins confirmés

| Périmètre | Chemin | Référence git constatée | Rôle |
|---|---|---|---|
| Socle AUTHORITY PRO | `C:\Users\admin\Documents\authority-pro` | `main`, HEAD `3e739ba` (docs Level B) ; 2 fichiers non suivis `tools/h09-machine-b.*` | Cible d'intégration (Runtime / Data Plane) |
| ERP legacy (pilote) | `C:\Users\admin\Documents\Qoder\2026-10-12\f0a3f41f\authority` | `main`, HEAD `f32b085` ; 3 icônes PWA modifiées non liées | Instance existante à gérer (AUTHORITY desktop 1.0.15) |
| Verticale CC TS | `C:\Users\admin\Documents\Authority Control Center` | dépôt local initialisé, aucun commit, fichiers non suivis | Preuve technique gelée (voir §4) |
| Pack de cadrage | `docs/pack-control-center/` (copie de `scratch/blueprint/...`) | v1.0.0 du 2026-12-17 | Exigences |

Aucun ticket, aucun broker, aucun outil de monitoring déployé n'a été trouvé en dehors de ce qui est décrit ci-dessous.

---

## 2. Socle AUTHORITY PRO (dépôt de référence)

### 2.1 Stack réelle — `EXISTING_VERIFIED`
- Backend : `backend/pom.xml`, parent Spring Boot **4.1.2**, Java 21, Maven Wrapper 3.9.16, Spring Modulith (`spring-modulith-api/core`), Spring Security, Spring Session JDBC, Flyway, springdoc, Micrometer/Prometheus, ArchUnit, Spotless, JaCoCo (`backend/src/main/java/com/authoritypro/platform/AuthorityProApplication.java`).
- Frontend : `frontend/package.json`, Angular **22.3.2**, TypeScript ~6.0.2, Vitest 5.1.2, ESLint 10.16.0, `@ngx-translate/core` (FR/EN/IT/AR + RTL).
- Un seul workflow CI : `.github/workflows/foundation.yml` — 5 jobs : `documentation`, `frontend`, `backend`, `migrations`, `security` (gitleaks, Trivy HIGH/CRITICAL bloquants, SBOM CycloneDX).
- Déploiement : `deploy/nginx/authority-pro.conf.example`, `deploy/observability/prometheus-rules.yml` + `prometheus-scrape.example.yml`, `compose.yaml`.

### 2.2 Modules réellement présents en code — `EXISTING_VERIFIED`
5 racines Modulith fermées (manifestes `backend/src/main/resources/authority-pro/modules/*.json`, règles `src/test/.../architecture/BoundaryRules` et `PlatformArchitectureTest`) :

| Package | Contenu réel | Limites constatées |
|---|---|---|
| `identity` | `AuthController` (`/api/v1/auth` : `csrf`, `login`, `logout`, `sessions`, `sessions/revoke`, `sessions/revoke-others`, `me`) ; BCrypt force 12 ; Spring Session JDBC ; `CappedSessionRepository`/`JdbcSessionLimiter` ; provisioning CLI `LocalOperatorProvisioner`, `LocalAccountLifecycle`, `LocalPasswordResetter`, `LocalSessionRevoker` via `ServiceLoader` + outils `tools/identity-lifecycle.mjs`, `password-reset.mjs`, `operator-sessions.mjs` | **Aucun MFA/TOTP/WebAuthn/OIDC**, **aucune API HTTP d'administration** (ADR-0019/0020/0021) |
| `access` | `RoleCode` = `TENANT_OWNER`, `TENANT_ADMIN`, `TENANT_AUDITOR` ; 6 `Permission` (`audit.read.tenant`, `audit.read.control_plane`, `security.attempts.read`, `tenancy.settings.manage`, `access.membership.manage`, `platform.inventory.read`) ; `PermissionEvaluator`, `AccessDecision`, `JdbcScopedGrantResolver`, `ScopedAccessController` (`GET /api/v1/access/bootstrap`) | **Pas d'ABAC**, **pas de rôle plateforme**, pas de hiérarchie/permissions fines par action |
| `audit` | Tables `audit.tenant_records`, `audit.control_plane_records`, `audit.security_attempts` (V2) ; `JdbcAuditStore`, `JdbcAuditRecordReader`, `AttemptAdmission`/`FailedAttemptLimiter` ; `AuditFamily = TENANT | CONTROL_PLANE` ; `AuditController` `GET /api/v1/audit/tenant-records` ; rétention V9/V10 ; ancres SHA-256 `tools/audit-integrity.mjs` (ADR-0024 tranche B) | **Pas de chaînage par ligne** (tranches A/C/D différées) ; **aucun endpoint de lecture `control_plane`** malgré la permission ; pas de non-répudiation |
| `tenancy` | Tables `tenancy.tenants|companies|sites|memberships` avec `ENABLE` + `FORCE ROW LEVEL SECURITY` (policies `app.tenant_id` / `app.user_id`) ; `TenantTransactions.scoped/requiresNew/userScoped` ; rôles PostgreSQL `authority_pro_owner/runtime/provisioner/migrator` | **Interdit tout `app.platform_scope`, tout bypass RLS, tout backdoor support** (ADR-0003) ; aucun endpoint de provisioning HTTP |
| `runtime` | `InventoryController` `GET /api/v1/platform/inventory` (révision + modules issus de `ClasspathModuleCatalogueLoader`), `ModuleManifestValidator`, `ModuleCatalogueHealthIndicator` | Catalogue statique ; « ne prétend ni activation ni licence » |

### 2.3 Migrations — `EXISTING_VERIFIED` (mais niveau de la base principale : `PARTIALLY_IMPLEMENTED`)
Flyway : `V1__tenancy_foundation.sql`, `V2__audit_foundation.sql`, `V3__identity_access_foundation.sql`, `V4__session_store_and_provisioning.sql`, `V5__platform_inventory_permission.sql`, `V6__login_throttle_store.sql`, `V7__identity_account_lifecycle.sql`, `V8__identity_password_reset.sql`, `V9__audit_retention_tenant_enumeration.sql`, `V10__audit_orphan_tenant_enumeration.sql` (`backend/src/main/resources/db/migration`).
**Contradiction assumée** : la base principale reste en **V1** (ADR-0015 accepté le 2026-11-30) ; V2–V10 ne sont qualifiées que sur bases jetables / copies.

### 2.4 Sécurité HTTP — `EXISTING_VERIFIED`
- En-têtes `SecurityHeadersFilter` : CSP `default-src 'none'…`, `X-Frame-Options: DENY`, `nosniff`, `Referrer-Policy: no-referrer`, `Permissions-Policy`, HSTS paramétrable (0 en local, 15768000 en prod) ; `ProductionHttpProfile` (cookie sécurisé, `forward-headers-strategy=native`).
- CSRF cookie (`SpaCsrfTokenRequestHandler`), sessions `IF_REQUIRED` sur l'auth, `CappedSessionRepository`, throttle login `JdbcLoginThrottle` (5 échecs → 429, V6).
- CORS désactivé (pas de configuration CORS).
- Erreurs normalisées RFC 7807 via `HttpProblems`/`HttpProblemAdvice` (`urn:authority-pro:problem:<kind>`, `code`, `traceId`, `instance`), corrélation `RequestCorrelationFilter`.
- Contrat OpenAPI versionné : `docs/15-FOUNDATION-9.5/phase-2/openapi/authority-pro-v1.yaml` vérifié par `OpenApiContractDriftTest` (springdoc désactivé au runtime).
- Santé : Actuator `health` + `prometheus`, groupes `liveness`/`readiness` ; `NucleusHealthIndicator` encore en `OutOfService`.

### 2.5 Tests, preuves et CI — `EXISTING_VERIFIED`
- 87 fichiers de tests Java (`backend/src/test`) incluant architectures (`BoundaryRules`), HTTP, identité, audit, inventaire, OpenAPI drift, qualifications JDBC.
- 16 fichiers `*.spec.ts` Angular (README annonce 113 tests), ~40 outils `tools/*.mjs` + tests, `tools/e2e/l07-ui.spec.mjs` (11 parcours).
- `docs/15-FOUNDATION-9.5/CURRENT-STATE.md` : L08 « acceptation bornée » (option A, 2026-12-11) = `acceptance=false`, 14 items globaux `NOT RUN`, item 11 `ABSENT` ; H09 reporté/re-scopé. **Cohérence locale ≠ acceptation produit.**
- CI : 5 jobs verts sur la dernière référence qualifiée (voir `CURRENT-STATE.md`), actions épinglées par SHA.

### 2.6 Documentation — inventaire
- 116 fichiers `.md` : `docs/` (13 dossiers) + 5 racine ; 34 ADR (`docs/adr/ADR-0001` → `ADR-0034`).
- `docs/16-GLOBAL-PLATFORM-BLUEPRINT/` = consolidation documentaire cible (52 modules métier, 15 builders, 64 responsabilités moteurs, matrices de statut) — **aucune implémentation**.
- `docs/17-LEVEL-B-CONTRACTS/` = package de conception (dialecte `authority-catalogue-record` 0.1.0, UCC, read model registre) approuvé « design baseline only » 2026-12-17, sans code.
- Recherche : « Control Center » = **0 occurrence** ; « remote agent » = 0 ; « mTLS » = 0 ; « super-admin » = 0 ; « OIDC » = 8 (toujours différé) ; « control plane » = identité/audit + « fleet control » ; « entitlement » = 37 ; « licen » = 44 ; « marketplace » = 31 ; « provisioning » = 48 (CLI opérateur).

---

## 3. ERP legacy (pilote Fattorie Covelli)

- **Stack** : monorepo npm workspaces `apps/api` (NestJS + Prisma/PostgreSQL), `apps/web` (Next.js), `apps/electron` (pack 1.0.15), `apps/portal-pwa`, `apps/authority-x`. CI `.github/workflows/ci.yml` + `release-desktop.yml` ; ~235 fichiers de specs API.
- **Licences** — `EXISTING_VERIFIED` :
  - `apps/api/src/license/license-key.ts` : `AUTH1.<base64url(JSON)>.<hex 64>` (`plan/maxSites/maxUsers/expiresAt/issuedAt`).
  - `apps/api/src/license/license-crypto.ts` : HMAC-SHA256 (`resolveSigningKey()`, env `AUTHORITY_LICENSE_DEV_SIGNING_KEY`).
  - `apps/api/src/license/license-editions.ts` : plans `demo` (30 j, 1 site, 5 comptes), `starter` (10), `pro` (3/50), `enterprise` (999/9999), `LICENSE_ALWAYS_ON_MODULES` (`identity`, `platform`, `settings`, `backup`, `audit`).
  - `apps/api/src/license/license-anchor.service.ts` : ancre démo (`license-anchor.json` dans `%PROGRAMDATA%\AUTHORITY` / `%APPDATA%\AUTHORITY` + registre `HKCU\Software\AUTHORITY\License`).
  - Enforcement : `apps/api/src/entitlements/entitlement-evaluator.service.ts`, `apps/api/src/modules-registry/module.guard.ts` (`@RequireModule`), `flag.guard.ts`, `capability.guard.ts`.
  - **Limite** : licences par instance, contrôle de limites + modules, pas par client/contrat.
- **Modules** — `EXISTING_VERIFIED` : registre `apps/api/src/modules-registry/` (catalogue 39 manifestes, `module-activation.service.ts`, `feature-flag.service.ts`, `capability-resolver.service.ts`), routes `GET /api/v1/modules`, `GET /api/v1/me/registry`, `GET /api/v1/capabilities`.
- **Super-admin / MFA legacy** : supprimé du HEAD par le commit `5a85efe` (« détache le Control Center dans un projet autonome ») ; récupérable dans `5a85efe^` : `apps/api/src/super-admin/` (15 contrôleurs `api/super-admin/v1/*` : access, audit, backups, companies, flags, industry-packs, keys, license, metrics, modules, roles, thunder, users, passkeys), `totp.service.ts`, `recovery-codes.ts`, `mfa-crypto.ts`, `passkey.*`, `super-admin-session.guard.ts`. Ces mécanismes sont hors ERP désormais.
- **Mises à jour** — `PARTIALLY_IMPLEMENTED` : format `.authupdate` (`apps/electron/src/updates-format.js` : `[installeur][manifest.json][queue 60 o]`, magies `AUTHUPD1`/`AUTHUPDF`), génération `make-update.js`, historique `updates/history.json` ; **signature du manifeste absente** (SHA-256 seul, non signé).
- **Données métier** : schéma mono-société (`org_company`, `org_site`, `org_warehouse`, `org_department`, `org_team`, `org_user_assignment`, `iam_*`), rôles métier `admin|manager|accountant|operator` (`apps/api/src/identity/business-roles.ts`), RBAC `apps/api/src/permissions/`, tenancy `apps/api/src/organization/tenancy.guard.ts`. **Aucun multi-clients / multi-instances** ; aucun Control Center dans le HEAD.
- **Conséquence** : un Control Center ne doit jamais attaquer ces tables en SQL direct (données personnelles, hachages, sessions, intégrité métier portée par les services).

---

## 4. Verticale 1 TypeScript (gelée par décision du 2026-12-17)

- **Ce qui existait** : `server/src/{operator,agent,licenses,clients,installations,overview,audit,crypto,common,prisma,health}`, `agent/src/index.ts` (SDK zéro dépendance `CcAgent`, `verifyLicenseDocument`, `evaluateLicense`), `web/src/app/{login,(console)/…,clients,installations,licences}`, `scripts/e2e-vertical.mjs` (30 assertions), `docker-compose.yml`, `deploy/Caddyfile`.
- **Endpoints** : `/api/operator/v1/auth/{login,mfa/verify,recovery,logout,me}`, `/api/operator/v1/clients|enrollment-tokens|installations|licenses|overview`, `/api/agent/v1/{license/public-key,enroll,heartbeat,license/current}`.
- **Preuve locale** : chaîne opérateur (mot de passe + TOTP + cookie) → client → jeton `CCENR-` → clé Ed25519 → enrôlement → heartbeat → licence signée avec step-up TOTP obligatoire (`CC.STEP_UP_REQUIRED`) → pull + vérification Ed25519 (`VALID`) → révocation licence et installation (`CC.INSTALLATION_REVOKED`) → refus de rejeu → audit chaîné → logout. **`EXISTING_VERIFIED` localement (outil ≠ acceptation).**
- **Statut cible** : **gelée — REJECTED pour réutilisation** (décision propriétaire du 2026-12-17 : migration Angular + Spring Boot, redémarrage sur la phase 0) ; conservée comme preuve technique, aucun code repris. Ses identifiants de test (`scratch/e2e-operator.json`) n'ont pas été lus.

---

## 5. État des composants du pack dans le socle réel

| Composant attendu par le pack | Statut réel au 2026-12-17 | Preuve / limite |
|---|---|---|
| Modular monolith Spring Boot + ArchUnit | `EXISTING_VERIFIED` | 5 racines, tests de frontières |
| API versionnée `/api/v1` + RFC 9457 + OpenAPI versionné | `EXISTING_VERIFIED` | drift test, `HttpProblemAdvice` |
| Identité opérateur plateforme + MFA + RBAC/ABAC | `PARTIALLY_IMPLEMENTED` (tenants uniquement, pas de MFA/ABAC/rôle plateforme) | `identity`, `access` |
| Tenancy + RLS forcée | `EXISTING_VERIFIED` (local) | V1, `TenantTransactions`, ADR-0003 |
| Audit append-only + intégrité | `PARTIALLY_IMPLEMENTED` (pas de hash chain ; ancres B seulement ; pas d'API control-plane) | ADR-0024, `JdbcAuditStore` |
| Registry / catalogue | `DOCUMENTED_ONLY` (ADR-0029/0030, Level B design) | 0 classe |
| Commander / Engines / Builders | `DOCUMENTED_ONLY` | ADR-0031 |
| Entitlement / licence / flags | `DOCUMENTED_ONLY` (ADR-0032 : NOT IMPLEMENTED) | 0 code, 0 table |
| Outbox / inbox | `DOCUMENTED_ONLY` (ADR-0006 PROPOSED) | spring-modulith non utilisé durablement |
| AI Gateway | `DOCUMENTED_ONLY` (ADR-0033) | 0 code |
| Remote agent / mTLS / mise à jour / télémetrie | `TO_DESIGN` | aucune occurrence |
| Observabilité (Prometheus/Micrometer) | `PARTIALLY_IMPLEMENTED` | actuator expose `prometheus`, règles d'exemple, pas de stack déployée |
| Chiffrement des secrets / coffre | `TO_DESIGN` | env + `.env.example`, pas de coffre |
| Multi-opérateurs / OIDC | `DEFERRED` | OIDC cité mais différé |
| Billing / marketplace / support | `DEFERRED` (hors pilote) | doc seulement |
| Pilote Fattorie Covelli (instance legacy) | `EXISTING_VERIFIED` (desktop 1.0.15) | dépôt legacy |

---

## 6. Contradictions et inconnues constatées

**Contradictions documentaires / code**
1. `docs/README.md` dit « Design proposals only … Owner approval is pending » alors que `17-LEVEL-B-CONTRACTS/00-LEVEL-B-DESIGN-OVERVIEW.md` indique « DESIGN BASELINE APPROVED (design only) 2026-12-17 ».
2. `CURRENT-STATE.md` contient dans le même paragraphe « identifier-length spike … not run » puis « décidé le 2026-12-17 ».
3. `16-GLOBAL-PLATFORM-BLUEPRINT` (§23) et `00-LEVEL-B` §5 non mis à jour après la clôture bornée D5 du 2026-12-17.
4. ADR-0006 reste `PROPOSED` alors qu'ADR-0031 tranche la frontière (mécanisme concret non choisi).
5. README qualifie ADR-0024 de « proposed » alors qu'elle est ACCEPTED (tranche B).
6. `02-ARCHITECTURE` / `FRONTEND-ARCHITECTURE` / `API-ARCHITECTURE` affichent encore « NOT IMPLEMENTED » alors que L03/L05/L07 sont livrés ; compteurs de tests divergents (245/8, 281/8, 283/8 ; 314 vs 337 outils).
7. Flyway V1–V10 présentes mais base principale figée en V1 (ADR-0015).
8. Permission `audit.read.control_plane` sans endpoint de lecture consommateur.
9. Pack (Angular/Spring « sous réserve de cohérence ») vs exigences antérieures — résolu par décision propriétaire du 2026-12-17 (Angular + Spring Boot).

**Inconnues**
- État réel de `.github/dependabot.yml` / `.github/security/trivyignore`.
- Aucun store d'événements durable ni broker ; aucune stack de monitoring déployée.
- Aucun mécanisme de coffre de secrets.
- Quel runtime/transport sera retenu pour l'agent (le pack cite mTLS, la décision ancienne « connexion sortante signée » ; voir CC-ADR-006).
- Quel format de licence pour les instances desktop existantes (format legacy `AUTH1` HMAC vs futur document signé).
- Quel chemin de migration pour amener la base principale authority-pro au-delà de V1 avant toute intégration (ADR-0015).
- Quels endpoints de contrôle le Runtime pourra exposer sans rouvrir les gardes ADR-0003 / ADR-0019–0021.

---

## 7. Conséquences pour le Control Center

1. Le dépôt AUTHORITY PRO n'offre **aucun** contrat d'administration inter-tenant : son identité (sessions/mot de passe) est orientée tenants, sans MFA ni API admin HTTP, et l'accès aux données clients est volontairement fermé (RLS + ADR-0003). Le CC ne peut être qu'une **application indépendante** avec sa propre base administrative et ses propres opérateurs.
2. Les briques « registry, commander, entitlement, outbox » du pack n'existent qu'en ADR : elles ne peuvent pas être « réutilisées » au pilote ; le CC pilote doit s'appuyer sur des **nouveaux contrats versionnés** et l'instance legacy, sans créer de doublon (Commander reste propriété du Runtime — ADR-0031).
3. Patrons réutilisables (par contrat, pas en copiant du code sans ADR) : modular monolith + ArchUnit, `ProblemDetail` RFC 9457, OpenAPI versionné + contract drift, RLS/transaction scoping, en-têtes de sécurité, session plafonnée, throttle, CI à 5 jobs avec gitleaks/Trivy/SBOM, CLI gardée pour l'amorçage.
4. Le legacy AUTHORITY est **hors périmètre** (CC-ADR-009) : aucune compatibilité `AUTH1` n'est requise. Licence et entitlement sont des objets neufs pour AUTHORITY PRO ; le contrat d'application côté Runtime (ADR-0032 non implémenté, pas d'API admin HTTP) est le point d'intégration critique à concevoir en phase 1 et à porter par un ADR séparé côté authority-pro.
5. Tant que ADR-0019–0021 et ADR-0003 ne sont pas amendées par un ADR dédié approuvé, toute intégration runtime devra rester **sortante côté instance / contrat de lecture**, sans ouverture de SQL ni d'API admin.

---

*Fin de l'audit de phase 0 — aucun code modifié.*
