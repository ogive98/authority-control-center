# PHASE 1 — Dossier de validation (Gate 1)

- **Date** : 2026-12-17
- **Objet** : livrables de la phase 1 « Blueprint » (architecture, contrats, menace, ADR), présentation obligatoire avant la phase 2.
- **Statut** : **Gate 1 validé le 2026-12-17** (réponse propriétaire « continue », périmètre AUTHORITY PRO sans Fattorie Covelli). Aucun code d'application créé ou modifié. Périmètre : **AUTHORITY PRO uniquement** (CC-ADR-009).
- **Réconciliation 2026-12-17** : la série `ADR-0001…0005` + `AUDIT-CONTROL-CENTER-AUTHORITY.md` apparue hors de ce chat (scope AUTHORITY legacy / Fattorie Covelli) est archivée dans `docs/archive/scope-legacy-authority/` ; CC-ADR-009 réaffirmé.

## 1. Constats et corrections de périmètre

- Correction actée : le Control Center sert **AUTHORITY PRO exclusivement** ; le legacy AUTHORITY (ERP, `AUTH1`, `.authupdate`, desktop 1.0.15) est hors périmètre, conservé seulement comme contexte historique dans l'audit (CC-ADR-009, `CC-ADR-003` superseded, `CC-ADR-004` et `CC-ADR-006` mis à jour, `RISK-REGISTER` ajusté : R-04 devient « contrat Runtime absent », R-10 « releases hors pilote », R-17 « agent Java 21 proposé »).
- `PLAN-LOTS.md`, `PHASE-0-VALIDATION.md`, `AUDIT-AUTHORITY-PRO.md`, `CAPABILITY-INVENTORY.md` et `INTEGRATION-GAP-ANALYSIS.md` portent l'amendement.

## 2. Livrables de phase 1

| Livrable | Contenu |
|---|---|
| [docs/blueprint/ARCHITECTURE-CC.md](blueprint/ARCHITECTURE-CC.md) | Contexte C4, frontières Control Plane/Data Plane, bounded contexts, flux pilote, stack, sécurité, non-fonctionnel |
| [docs/blueprint/DATA-MODEL-CC.md](blueprint/DATA-MODEL-CC.md) | Tables admin (opérateurs, clients/tenants référencés, instances/installations/jetons, licences, entitlements, opérations/approbations/audit), contraintes, états, évolution |
| [docs/blueprint/THREAT-MODEL.md](blueprint/THREAT-MODEL.md) | Zones de confiance, 24 menaces avec mesures, contrôles transverses, risques résiduels |
| [docs/blueprint/FEATURE-SPEC-PILOTE.md](blueprint/FEATURE-SPEC-PILOTE.md) | Spécification de la verticale pilote (L4.1) : périmètre, permissions, états, critères d'acceptation, tests |
| [docs/blueprint/ADR-IMPACT-AUTHORITY-PRO-PROPOSITION.md](blueprint/ADR-IMPACT-AUTHORITY-PRO-PROPOSITION.md) | Impacts proposés côté socle AUTHORITY PRO (contrat d'application entitlement, ADR-0032, ADR-0015), **non appliqués** |
| [docs/contracts/CONTRACTS-CONTROL-V1.md](contracts/CONTRACTS-CONTROL-V1.md) | Conventions `/control/v1`, endpoints, documents signés licence/entitlement, événements, compatibilité N/N-1 |
| [docs/contracts/control-v1.openapi.yaml](contracts/control-v1.openapi.yaml) | Contrat OpenAPI 3.1 brouillon (agent + opération) |
| `docs/adr/CC-ADR-009` | Périmètre AUTHORITY PRO uniquement (Accepted) |

## 3. Architecture proposée (résumé)

- Application indépendante Angular 22 + Spring Boot 4.1.x (Java 21), modular monolith DDD/hexagonal, PostgreSQL admin dédié, Flyway, `/control/v1`, RFC 9457, OpenAPI versionné + test de dérive.
- Contextes : `identity`, `access`, `audit`, `customers`, `instances`, `licensing`, `entitlements`, `operations`, `agent-gateway` ; le reste des 18 domaines différé.
- Licence = droit signé (sans modules/quotas) ; entitlement = affectation séparée (modules, limites) ; le Runtime APPLIQUE via contrat, Access reste décisif.
- Agent Java 21 sortant HTTPS (+ mTLS L6.1), requêtes signées Ed25519, jeton d'enrôlement à usage unique ; passif au pilote ; actif seulement Gate 5 ; jamais de shell.
- Opération persistée + idempotence + corrélation dès le squelette ; pilote mono-opérateur = step-up TOTP + raison, séparation des rôles dès 2e opérateur.
- Audit append-only corrélé avec chaînage de hash ; ancrage périodique à figer en L3.3.

## 4. Décisions acceptées (Gate 1, 2026-12-17)

- CC-ADR-005, CC-ADR-006, CC-ADR-007, CC-ADR-008 : passées à `Accepted`.
- Points de conception tranchés : signature Ed25519 sur JSON canonique (clés triées, UTF-8, sans espaces, nombres normalisés) ; format de licence §3.1 ; **argon2id** (m=19456 KiB, t=2, p=1) pour l'opérateur (BCrypt 12 reste propre à authority-pro) ; transport agent = polling HTTPS sortant avec backoff exponentiel + jitter et ETag, SSE/WS évalués en L6 ; préfixe `urn:authority-cc:problem:*` ; projet dans ce dépôt : `backend/` + `frontend/` (et `agent/` en L4), créés après Gate 2 ; L4.1 sans application Runtime (licence tirée par l'agent).
- Le document `ADR-IMPACT-AUTHORITY-PRO-PROPOSITION.md` est à transmettre/valider séparément par le propriétaire du socle ; aucun changement n'est appliqué dans `authority-pro`.

## 5. Risques

`docs/RISK-REGISTER.md` (20 risques ; principaux pour Gate 1 : R-01 périmètre, R-02 frontières RLS, R-03 verrouillage API admin, R-04 contrat Runtime absent, R-06 base V1, R-08 PKI/mTLS).

## 6. Tests prévus (rappel)

- Gate 1 : revue documentaire, cohérence contrats ↔ modèle de données ↔ menace.
- Phase 2 : validation des parcours/états/erreurs, i18n/RTL, accessibilité.
- Gate 3 : build reproductible, CI verte, auth/authz, audit, health, déploiement test.
- Gate 4 : E2E complet, contrôles négatifs, dérive OpenAPI, ArchUnit, tests d'intégration Postgres.

## 7. Fichiers créés/modifiés

- Créés : `docs/blueprint/*` (5 fichiers), `docs/contracts/*` (2 fichiers), `docs/adr/CC-ADR-009-*.md`, ce fichier.
- Modifiés : `docs/adr/CC-ADR-003` (superseded), `CC-ADR-004`, `CC-ADR-006`, `docs/adr/README.md`, `docs/AUDIT-AUTHORITY-PRO.md`, `docs/CAPABILITY-INVENTORY.md`, `docs/INTEGRATION-GAP-ANALYSIS.md`, `docs/RISK-REGISTER.md`, `docs/PLAN-LOTS.md`, `docs/PHASE-0-VALIDATION.md`.
- Aucun fichier de code, aucun dépôt de code, aucune modification d'`authority-pro`.

## 8. Prochaine étape proposée

Ta validation du **Gate 1** (accepter ce dossier et les points du §4, ou demander des corrections) → phase 2 UX (design system graphite/lime/cyan, prototype des parcours, i18n FR/EN/IT/AR + RTL) → Gate 2 → sur autorisation explicite, lot L3.1 squelette.
