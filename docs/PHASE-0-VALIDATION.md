# PHASE 0 — Dossier de validation (Gate 0)

- **Date** : 2026-12-17
- **Objet** : présentation obligatoire avant toute implémentation (pack, étape 4 « Validation obligatoire »).
- **Statut** : en attente de ton autorisation explicite. Aucun code d'application n'a été créé ni modifié.

## 1. Constats

1. Le socle AUTHORITY PRO est un modular monolith Spring Boot 4.1.2 / Angular 22.3.2 avec 5 racines (`identity`, `access`, `audit`, `tenancy`, `runtime`). Sont réellement implémentés : sessions/CSRF/BCrypt/throttle, RLS forcée, RBAC tenant limité, audit append-only (sans chaînage par ligne, ancres SHA-256 tranche B), inventaire + catalogue statique, API `/api/v1` RFC 9457, OpenAPI versionné avec test de dérive, CI 5 jobs avec gitleaks/Trivy/SBOM, Angular i18n FR/EN/IT/AR + RTL thème sombre/clair.
2. Ne sont **pas** implémentés (documentation/ADR seulement) : MFA/TOTP/OIDC, ABAC et rôles plateforme, API HTTP d'administration (ADR-0019–0021 : CLI gardée), registry consolidé (ADR-0029), catalogue UCC (ADR-0030), Commander (ADR-0031), entitlement/licence/flags (ADR-0032 : NOT IMPLEMENTED), outbox/inbox (ADR-0006 PROPOSED), AI Gateway (ADR-0033), agent distant/mTLS, observabilité déployée, coffre de secrets.
3. ADR-0003 interdit tout `platform_scope` / bypass RLS : le CC ne peut pas lire les données clients en base.
4. **Hors périmètre cible (CC-ADR-009)** — contexte historique seulement : le legacy AUTHORITY (ERP Fattorie Covelli, instance desktop 1.0.15) possède le format de licence `AUTH1` HMAC-SHA256, un registre de modules (39 manifestes), un `.authupdate` à manifeste non signé, un super-admin retiré du HEAD par `5a85efe` ; mono-société, pas de multi-clients. **Le Control Center sert AUTHORITY PRO exclusivement ; aucune compatibilité ni reprise legacy.**
5. La verticale 1 TS (30 assertions e2e vertes localement) est **gelée** ; aucun code n'est repris dans la cible Angular/Spring.
6. Contradictions doc/code : statuts Level B/CURRENT-STATE, base principale figée en V1, `audit.read.control_plane` sans endpoint, compteurs de tests divergents (détaillées dans `AUDIT-AUTHORITY-PRO.md` §6).

## 2. Preuves

- `docs/AUDIT-AUTHORITY-PRO.md` — audit détaillé, chemins et symboles.
- `docs/CAPABILITY-INVENTORY.md` — 24 capacités socle + 9 legacy + 6 verticale + 18 domaines cibles, statut par capacité.
- `docs/INTEGRATION-GAP-ANALYSIS.md` — réutilisation, frontières, contrats manquants, doublons, DEC-001→014.
- `docs/RISK-REGISTER.md` — 19 risques.
- `docs/adr/CC-ADR-001…008` — ADR proposés.
- `docs/PLAN-LOTS.md` — plan par phases et lots.
- Preuves locales verticale : `scripts/e2e-vertical.mjs` (gelée) ; `authority-pro/docs/15-FOUNDATION-9.5/CURRENT-STATE.md`.

## 3. Décisions propriétaire actées le 2026-12-17

| Décision | Statut |
|---|---|
| Stack cible Angular + Spring Boot, verticale TS gelée et repartir de zéro | Accepté (CC-ADR-001, CC-ADR-002) |
| **Périmètre : AUTHORITY PRO uniquement, legacy AUTHORITY hors périmètre** | Accepté (CC-ADR-009, remplace CC-ADR-003) |
| Licence (droit contractuel) / entitlement (capacité) séparés | Accepté (CC-ADR-004) |

## 4. Architecture proposée (résumé, détail en phase 1)

- Application indépendante Angular + Spring Boot modular monolith (DDD/hexagonal), base PostgreSQL administrative dédiée, Flyway, `/control/v1`, RFC 9457, OpenAPI versionné.
- IAM opérateur autonome (MFA TOTP, clés de secours, step-up, sessions révocables) ; pas de fédération ni accès aux identités clients (CC-ADR-005).
- Agent d'instance sortant HTTPS + mTLS + enveloppe signée ; phase passive au pilote, phase active seulement Gate 5, jamais de shell (CC-ADR-006).
- Modèle d'opération administrative persisté dès le squelette, idempotence + corrélation ; pilote mono-opérateur = step-up + raison, séparation des rôles dès second opérateur (CC-ADR-007).
- Audit CC append-only corrélé (champs pack), preuve d'intégrité à préciser ; événements différés (CC-ADR-008).
- Frontière : données métier et application des entitlements restent au Runtime (aligné ADR-0032) ; le CC ne double ni Commander, ni registre, ni Thunder Control.

### Fichiers qui seraient créés/modifiés (lot suivant uniquement, après autorisation)

- Phase 1 (documentation uniquement) : `docs/blueprint/*` (architecture, menace, bounded contexts, modèle de données), `docs/contracts/*.yaml`, mises à jour des ADR, `docs/adr/README.md`.
- Aucun fichier de code, aucun nouveau dépôt, aucune modification d'AUTHORITY PRO ni du legacy tant que Gate 2 n'est pas acceptée.

## 5. Risques principaux

Voir `RISK-REGISTER.md` : périmètre (R-01), frontières RLS/ADR-0003 (R-02), verrouillage API admin (R-03), transition licence `AUTH1` (R-04), mono-opérateur (R-05), base principale V1 (R-06), absence d'événements (R-07), PKI/mTLS (R-08), commandes actives (R-09), processus/rechute (R-11), secrets (R-12).

## 6. Tests prévus

- Gate 0 : revue de cohérence documentaire (ce dossier) ; aucun test de code.
- Gate 3 : build reproductible, CI verte, auth/authz serveur, audit, health, déploiement test.
- Gate 4 : E2E complet + contrôle d'accès négatif + audit corrélé + tests de contrat OpenAPI + ArchUnit + unitaires/intégration Postgres.
- Gate 5 : enrôlement/révocation, commandes signées allowlistées, anti-rejeu, expiration, hors-ligne/reconnexion, aucun shell.

## 7. Plan de livraison proposé

`docs/PLAN-LOTS.md` — phases 0→10 du pack ; prochaines étapes : Gate 0 (ta validation) → phase 1 Blueprint (docs/contrats/ADR) → Gate 1 → phase 2 UX → Gate 2 → squelette (L3) sur autorisation.

## 8. Ce que j'attends de toi

- **Gate 0** : accepter ce dossier, ou demander des corrections.
- Points à confirmer en Gate 1 : nom/emplacement du futur projet Angular+Spring ; format de licence signée AUTHORITY PRO ; contrat d'application de l'entitlement côté Runtime (ADR d'impact séparé authority-pro) ; préfixes d'erreur (`urn:authority-cc:problem:*`) ; transport agent (polling long/SSE) ; maintien de `CC-ADR-005…008` en « Proposed » jusqu'à validation.
