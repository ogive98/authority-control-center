# CAPABILITY INVENTORY — Phase 0

- **Date** : 2026-12-17
- **Objet** : inventaire des capacités existantes avec statut vérifié et preuves.
- **Règle** : une documentation ou une intention n'est jamais une preuve d'implémentation. `EXISTING_VERIFIED` = présent dans le code/l'environnement avec preuve ; `PARTIALLY_IMPLEMENTED` = partiel avec preuves et limites ; `DOCUMENTED_ONLY` = décrit, non prouvé dans le code ; `TO_DESIGN` / `PLANNED` / `DEFERRED` / `REJECTED` = non implémenté.

## A. Socle AUTHORITY PRO (`C:\Users\admin\Documents\authority-pro`)

| ID | Capacité | Preuves (chemins, symboles) | Statut | Limites |
|---|---|---|---|---|
| AP-01 | Squelette Spring Boot 4.1.2 / Java 21 / Maven | `backend/pom.xml`, `com/authoritypro/platform/AuthorityProApplication` | `EXISTING_VERIFIED` | — |
| AP-02 | Modular monolith + frontières ArchUnit | manifestes `resources/authority-pro/modules/*.json` ; tests `architecture/BoundaryRules`, `PlatformArchitectureTest` | `EXISTING_VERIFIED` | 5 racines fermées ; exports futurs gatés |
| AP-03 | Multi-tenancy partagée + RLS forcée | `V1__tenancy_foundation.sql` (`tenancy.tenants/companies/sites/memberships`) ; `TenantTransactions.scoped/requiresNew/userScoped` | `EXISTING_VERIFIED` (local) | base principale en V1 seulement (ADR-0015) ; **interdit `app.platform_scope`/bypass** (ADR-0003) |
| AP-04 | Auth session cookie + CSRF + BCrypt 12 + plafond sessions + throttle login | `identity/AuthController` (`/api/v1/auth`), `SpringPasswordHasher`, `CappedSessionRepository`, `JdbcSessionLimiter`, `JdbcLoginThrottle` (V6) | `EXISTING_VERIFIED` | pas de MFA/TOTP/OIDC/WebAuthn |
| AP-05 | Provisioning/lifecycle opérateurs par CLI sécurisée | `LocalOperatorProvisioner`, `LocalAccountLifecycle`, `LocalPasswordResetter`, `LocalSessionRevoker` ; `tools/identity-lifecycle.mjs`, `password-reset.mjs`, `operator-sessions.mjs` | `EXISTING_VERIFIED` | pas d'API HTTP admin (ADR-0019/0020/0021) |
| AP-06 | RBAC par permissions (tenant) | `access/RoleCode` (`TENANT_OWNER/ADMIN/AUDITOR`), 6 `Permission`, `PermissionEvaluator`, `JdbcScopedGrantResolver`, `GET /api/v1/access/bootstrap` | `PARTIALLY_IMPLEMENTED` | pas d'ABAC, pas de rôles plateforme, pas de granularité `create/update/approve/execute/revoke/export` |
| AP-07 | Audit append-only atomique + familles + rétention | `audit/*`, `V2__audit_foundation.sql`, `JdbcAuditStore`, `AttemptAdmission`, `AuditController` (`GET /api/v1/audit/tenant-records`) | `PARTIALLY_IMPLEMENTED` | pas de hash chain par ligne ; tranches A/C/D ADR-0024 différées ; pas d'API lecture control-plane |
| AP-08 | Preuve d'intégrité par ancres SHA-256 | `tools/audit-integrity.mjs` `anchor|verify`, action `audit.integrity.anchored` | `EXISTING_VERIFIED` | tranche B seulement ; pas tamper-proof |
| AP-09 | Inventaire protégé + catalogue de modules statiques | `runtime/InventoryController` (`GET /api/v1/platform/inventory`), `ClasspathModuleCatalogueLoader`, `ModuleManifestValidator` | `EXISTING_VERIFIED` | catalogue statique ; sans activation/licence |
| AP-10 | API versionnée `/api/v1`, erreurs RFC 9457, corrélation | `HttpProblems`, `HttpProblemAdvice`, `RequestCorrelationFilter` | `EXISTING_VERIFIED` | — |
| AP-11 | OpenAPI versionné avec test de dérive | `docs/15-FOUNDATION-9.5/phase-2/openapi/authority-pro-v1.yaml`, `OpenApiContractDriftTest` | `EXISTING_VERIFIED` | springdoc désactivé au runtime |
| AP-12 | Santé + métriques Prometheus | Actuator (`health`, `prometheus`, groupes `liveness`/`readiness`), Micrometer | `EXISTING_VERIFIED` | `NucleusHealthIndicator` en OutOfService ; pas de stack déployée |
| AP-13 | Sécurité HTTP (CSP, HSTS, cookies, profils) | `SecurityHeadersFilter`, `ProductionHttpProfile` | `EXISTING_VERIFIED` | CORS désactivé ; pas de rate-limit global HTTP |
| AP-14 | CI 5 jobs + gitleaks/Trivy/SBOM | `.github/workflows/foundation.yml` | `EXISTING_VERIFIED` | pas de preuve de passage récent dans cet audit |
| AP-15 | Frontend Angular 22 (login, shell, tenants sélection, overview, inventaire, audit, préférences) + i18n FR/EN/IT/AR + RTL + thème sombre/clair | `frontend/src/app/app.routes.ts`, `core/i18n`, `core/preferences` | `EXISTING_VERIFIED` | aucune écriture d'administration depuis l'UI |
| AP-16 | Sauvegarde/restauration, escrow, provenance | Foundation 9.5 (`docs/15-FOUNDATION-9.5/*`, ADR-0016/0027/0028) | `PARTIALLY_IMPLEMENTED` | selon CURRENT-STATE : preuves bornées, H09 re-scopé |
| AP-17 | Registry consolidé (read model, 7 vues logiques) | ADR-0029, `docs/17-LEVEL-B-CONTRACTS/` | `DOCUMENTED_ONLY` | aucune classe, aucun endpoint |
| AP-18 | Catalogue/UCC (dialecte `authority-catalogue-record` 0.1.0) | ADR-0030 | `DOCUMENTED_ONLY` | design baseline seulement |
| AP-19 | Commander (orchestration durable possédée par Runtime) | ADR-0031 | `DOCUMENTED_ONLY` | non implémenté |
| AP-20 | Entitlement / licence / flags (4 portes) | ADR-0032 | `DOCUMENTED_ONLY` | « NOT IMPLEMENTED », 0 table, 0 classe |
| AP-21 | Outbox / inbox / idempotence | ADR-0006 (PROPOSED), ADR-0017/0031 | `DOCUMENTED_ONLY` | aucun mécanisme durable sélectionné |
| AP-22 | AI Gateway + autorisation d'outils | ADR-0033 | `DOCUMENTED_ONLY` | provider non choisi |
| AP-23 | Fleet control / agent local / infrastructure control plane | `docs/02-ARCHITECTURE/*` | `TO_DESIGN` | « candidats L3 », non implémenté |
| AP-24 | OIDC / MFA / impersonation | docs, absent du code | `DEFERRED` | OIDC cité comme différé |

## B. ERP legacy — pilote Fattorie Covelli (`...\Qoder\2026-10-12\f0a3f41f\authority`)

> **Hors périmètre cible (CC-ADR-009 — 2026-12-17)** : section conservée comme contexte historique uniquement. Le Control Center sert **AUTHORITY PRO exclusivement** ; aucune capacité, aucun format, aucune donnée legacy n'est réutilisé ni supporté.

| ID | Capacité | Preuves | Statut | Limites |
|---|---|---|---|---|
| LG-01 | Format de licence `AUTH1.<b64url>.<hex>` + vérification HMAC-SHA256 | `apps/api/src/license/license-key.ts`, `license-crypto.ts`, `license.service.ts` | `EXISTING_VERIFIED` | clé de dev en env ; pas de keyId/rotation |
| LG-02 | Plans demo/starter/pro/enterprise + limites + modules always-on | `apps/api/src/license/license-editions.ts` | `EXISTING_VERIFIED` | par instance, pas par client/contrat |
| LG-03 | Enforcement modules/flags/capabilities | `modules-registry/module.guard.ts` (`@RequireModule`), `flag.guard.ts`, `capability.guard.ts`, `entitlement-evaluator.service.ts` | `EXISTING_VERIFIED` | couplé registre local |
| LG-04 | Ancre démo anti-réinstallation | `license-anchor.service.ts` (`license-anchor.json`, `HKCU\Software\AUTHORITY\License`) | `EXISTING_VERIFIED` | Windows |
| LG-05 | Registre de modules (39 manifestes) + activation + flags | `apps/api/src/modules-registry/*`, routes `/api/v1/modules`, `/me/registry`, `/capabilities` | `EXISTING_VERIFIED` | mono-société |
| LG-06 | Super-admin (TOTP step-up, recovery codes, passkeys, 15 contrôleurs admin) | récupérable dans `5a85efe^` (`apps/api/src/super-admin/*`) | `REJECTED` dans l'ERP | supprimé du HEAD le 2026-12-16 (commit `5a85efe`) ; concepts réutilisables séparément |
| LG-07 | `.authupdate` + historique de mises à jour | `apps/electron/src/updates-format.js`, `updates.js`, `scripts/make-update.js`, `updates-panel.tsx` | `PARTIALLY_IMPLEMENTED` | manifeste **non signé** (SHA-256 seul) |
| LG-08 | RBAC métier + tenancy mono-société | `identity/business-roles.ts` (`admin/manager/accountant/operator`), `permissions/`, `organization/tenancy.guard.ts` | `EXISTING_VERIFIED` | hors périmètre CC ; accès SQL direct interdit |
| LG-09 | Instance desktop pilote 1.0.15 | release v1.0.15 publiée, installée sur poste de test | `EXISTING_VERIFIED` | compatible `AUTH1` aujourd'hui |

## C. Verticale CC TypeScript gelée (`C:\Users\admin\Documents\Authority Control Center`)

| ID | Capacité | Preuves | Statut cible | Note |
|---|---|---|---|---|
| TS-01 | Auth opérateur mot de passe + TOTP + clés de secours + step-up | `server/src/operator/*`, `server/src/crypto/*` | `REJECTED` (gelée) | preuve que le parcours est réalisable ; non réutilisée |
| TS-02 | Clients, jetons d'enrôlement à usage unique | `server/src/clients/*` | `REJECTED` (gelée) | — |
| TS-03 | Licences signées Ed25519 + pull + révocation | `server/src/licenses/*`, `agent/src/index.ts` | `REJECTED` (gelée) | mélange licence + entitlements (à séparer) |
| TS-04 | Agent : enrôlement sortant, heartbeat signé, pull licence | `agent/src/index.ts`, `server/src/agent/*` | `REJECTED` (gelée) | — |
| TS-05 | Audit chaîné + overview + UI Next.js | `server/src/audit/*`, `web/src/app/*` | `REJECTED` (gelée) | — |
| TS-06 | E2E 30 assertions | `scripts/e2e-vertical.mjs` | `EXISTING_VERIFIED` (preuve locale) | référence de critères d'acceptation pour la cible |

## D. Capacités cibles du Control Center (pack) — statut par domaine

| Domaine (pack) | Statut au 2026-12-17 | Cible pilote ? |
|---|---|---|
| 01 Command Dashboard | `TO_DESIGN` | version minimale (santé, licences, instances) |
| 02 Client & Tenant Management | `TO_DESIGN` | oui (client de référence) |
| 03 Instance & Environment Manager | `TO_DESIGN` | oui (instance AUTHORITY PRO) |
| 04 License & Entitlement Manager | `TO_DESIGN` (ADR-0032 `DOCUMENTED_ONLY`) | oui (cœur) |
| 05 Global Identity & Access | `TO_DESIGN` (socle AP-04/05/06 partiel côté authority-pro, non fédérable) | oui (opérateur CC + rôles) |
| 06 Module & Feature Registry | `DOCUMENTED_ONLY` (ADR-0029/0030) | différé (après pilote) |
| 07 Builders & Engines | `DOCUMENTED_ONLY` | différé |
| 08 Release & Update Manager | `TO_DESIGN` | différé (sauf préparation) |
| 09 Commander & Connectivity | `DOCUMENTED_ONLY` (ADR-0031) | différé (phase 6) |
| 10 Infrastructure & Resource Manager | `TO_DESIGN` | hors pilote |
| 11 Security & Compliance | `TO_DESIGN` | transverse dès squelette |
| 12 AI & Model Management | `DOCUMENTED_ONLY` (ADR-0033) | différé |
| 13 Audit & Activity | `TO_DESIGN` côté CC (patrons AP-07/08) | oui (dès squelette) |
| 14 Health/Diagnostics & Repair | `TO_DESIGN` | oui (agent passif) |
| 15 Billing & Finance | `DEFERRED` | non |
| 16 Marketplace | `DEFERRED` | non |
| 17 Support | `DEFERRED` | non |
| 18 Communication & Notification | `TO_DESIGN` | différé |

---

*Inventaire établi en lecture seule ; preuves détaillées dans `AUDIT-AUTHORITY-PRO.md`.*
