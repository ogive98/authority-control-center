# PLAN D'IMPLÉMENTATION PAR LOTS — Control Center (périmètre AUTHORITY PRO)

- **Date** : 2026-12-17
- **Statut** : proposition soumise à autorisation (Gate 0 → Gate 1). Aucun lot de code ne démarre sans autorisation explicite.
- **Périmètre** : **AUTHORITY PRO uniquement** (CC-ADR-009). Le legacy AUTHORITY est hors périmètre.
- **Règle** : une phase = un jalon ; un lot = une tranche verticale complète avec rapport au format imposé (`QODER-INSTRUCTIONS.md` §Format). Un lot ne démarre qu'après acceptation du gate précédent.

## Vue d'ensemble

| Phase | Lots | Sortie | Gate |
|---|---|---|---|
| **0 — Audit** | — | `AUDIT-AUTHORITY-PRO.md`, `CAPABILITY-INVENTORY.md`, `INTEGRATION-GAP-ANALYSIS.md`, `RISK-REGISTER.md`, ADR, ce plan | **Gate 0** (acceptation) |
| **1 — Blueprint** | L1.1 Architecture + bounded contexts + modèle de données ; L1.2 Modèle de menace ; L1.3 Contrats `/control/v1` + événements ; L1.4 ADR finalisés (005–008) + ADR d'impact séparé côté authority-pro (non appliqué) | `docs/blueprint/*`, `docs/contracts/*`, ADR | **Gate 1** |
| **2 — UX** | L2.1 Design system graphite/lime/cyan + sombre/clair ; L2.2 Prototype des parcours (login+MFA, dashboard, clients/tenants, instances, licences, entitlements, audit) + états erreur/hors-ligne + FR/EN/IT/AR RTL | Prototype + parcours validés | **Gate 2** |
| **3 — Squelette** | L3.1 Projet Spring Boot + Angular + CI (5 jobs) + Flyway ; L3.2 Auth opérateur (mot de passe + TOTP + clés de secours + step-up) + CLI d'amorçage ; L3.3 Audit administratif corrélé + health + opérations (squelette) ; L3.4 Déploiement test Compose | Squelette déployé sur environnement de test | **Gate 3** |
| **4 — Vertical slice** | L4.1 Opérateur → tenant/client de référence → instance AUTHORITY PRO → licence signée → agent passif (enrôlement, heartbeat, pull licence) → révocation → audit corrélé (E2E + contrôle d'accès négatif) | Première tranche complète de bout en bout | **Gate 4** |
| **5 — Tenants / instances / licences / entitlements** | L5.1 Référentiel tenants/clients + instances ; L5.2 Licence signée versionnée (droit) ; L5.3 Entitlements séparés + contrat d'application Runtime ; L5.4 Jetons d'enrôlement, révocation ; L5.5 Rôles/permissions/politiques (activation progressive) | Contrats de cycle de vie complets | Gate 4/5 partiel |
| **6 — Observabilité / Agent** | L6.1 Télémétrie passive (santé, version, métriques, horodatage) ; L6.2 Commandes allowlistées signées (enveloppe, nonce, expiration, idempotence) + test hors-ligne/reconnexion | Agent passif puis commandes limitées | **Gate 5** |
| **7 — Registry / releases** | L7.1 Lecture/gouvernance registry par contrat (sans doubler le read model Runtime) ; L7.2 Manifestes de release signés | Gouvernance composants | Gate 5→6 |
| **8 — Commander / IA** | L8.1 Supervision des connexions/opérations ; L8.2 AI Gateway (évaluation DEC-013) | Hors pilote | — |
| **9 — Commercial / support** | L9.1 Billing (DEC-014) ✅ livré (CC-ADR-015) ; **L9.2 Marketplace ✅ livré le 2026-12-22 (CC-ADR-018, V10, owner-delegated)** : éditeurs, fiches, versions semver revues et certifiées, manifeste signé Ed25519, catalogue opérateur, droits par client/instance, catalogue agent filtré par édition et compatibilité ; **L9.3 Support ✅ livré le 2026-12-22 (CC-ADR-019, V11, owner-delegated)** : tickets et SLA dérivés, diagnostic sous consentement temporaire, interventions, documentation, satisfaction, historique client | Hors pilote | — |
| **10 — Hardening** | L10 ✅ livré (CC-ADR-016) : revue sécurité, clé de signature chiffrée (V8), rôles à privilèges minimaux, garde-fou de production, CSP, limitation par IP, vérification hors ligne de l'audit, sauvegarde chiffrée, exercices de restauration / retour arrière et de charge, SLO/SLI, 4 runbooks. **L10.1 ✅ livré le 2026-12-22 (CC-ADR-017, V9, owner-delegated)** : dette R-21 / F-10 — administration des opérateurs (création, désactivation, réinitialisation mot de passe / TOTP, révocation des sessions), changement de mot de passe obligatoire, rotation Ed25519 avec historique public, rotation `CC_MFA_ENCRYPTION_KEY` | Dossier Gate 6 accepté le 2026-12-21 ([`GATE-6-VALIDATION.md`](GATE-6-VALIDATION.md), owner-delegated, preuves locales ; CI distante verte le 2026-12-22, run `51070967676`, à rejouer en production) ; preuves R-21 locales (`tools/gate6/identity-e2e.mjs` 88/88) | **Gate 6** |
| **11 — Post-Gate 6 (exploitation)** | **L11 ✅ livré le 2026-12-23 (CC-ADR-021 Accepted, V12, owner-delegated)** : multi-opérateurs et séparation des tâches (R-05, R-16) — double contrôle automatique dès le 2e administrateur actif, matrice de rôles effective (`audit.read`), gouvernance des rôles, plafond et révocation ciblée des sessions, migration V12 additive ; repli `SINGLE_OPERATOR` tracé en mono-opérateur | Preuves locales : `tools/gate6/approvals-e2e.mjs` 166/166, non-régression 42/88/66/98, `mvnw test` 147 tests (1 conditionnel qualifié séparément), `npm run build`, `check-docs` ; ouverture multi-opérateurs en production conditionnée à R-12 et aux exercices de production | — |
| **12 — Post-Gate 6 (observabilité et performance)** | **L12 ✅ livré le 2026-12-23 (CC-ADR-022 Accepted, V13, owner-delegated)** : mesure continue des SLO — échantillonnage des 4 SLI, agrégats conservateurs par minute (`cc_slo_minute`, rétention 35 jours), API `GET /control/v1/operator/slo/overview` (1 h/24 h/7 j/28 j), console **SLO**, alertes journalisées `SLO_ALERT`, manifestes sauvegarde/restauration (`CC_SLO_STATUS_DIR`) ; performance différée : `OnPush` sur tous les composants (G5), threads virtuels en option avec A/B mesuré (G7), `@defer` et ETag conditionnel `editions`/`me` (G8, défilement virtuel rejeté) | Preuves locales : `tools/gate6/slo-e2e.mjs` 46/46, non-régression `e2e`/`identity-e2e`/`marketplace-e2e`/`support-e2e`/`approvals-e2e` et `restore-rollback-test`, `mvnw test`, charge A/B `load.mjs` 6/6 dans les deux modes, `npm run build`, `check-docs` ; sonde externe et manifestes SLO à configurer en production ; CI distante verte le 2026-12-23, run `51301265877` | — |
| **13 — Site marchand et espace client** | **L13 ✅ livré le 2026-12-23 (CC-ADR-023 Accepted, V14, owner-delegated)** : backend du site public et de la marketplace — catalogue public, comptes clients et sessions portail (cookie HttpOnly, CSRF tourné, secrets hachés), commandes Stripe Checkout hébergées (aucune donnée carte, webhooks signés idempotents, contrôle montant/devise/référence) et virement manuel (confirmation/annulation opérateur step-up + idempotence), provisionnement automatique abonnement/facture/instance/licence, espace client Angular (`/tarifs`, `/inscription`, `/connexion`, `/portail`) | Preuves locales : `tools/gate6/portal-e2e.mjs` 56/56, non-régression `e2e.mjs` 42/42, `MigrationQualificationTest` V14, tests unitaires `PortalRulesTest`/`StripeSignatureTest`/`ArchitectureTest`, `npm run build`, `check-docs` ; CI distante verte le 2026-12-23, run `51356263069` ; compte Stripe, clés, webhook, domaine/TLS et CGV/TVA à la charge du propriétaire | — |

## Détail du lot vertical pilote (L4.1)

- **Objectif** : prouver de bout en bout, en Angular + Spring Boot, sur AUTHORITY PRO : opérateur → tenant/client de référence → instance → licence → agent passif → révocation → audit corrélé.
- **Périmètre** : authentification opérateur avec MFA + step-up ; création tenant/client de référence et instance AUTHORITY PRO ; génération de jeton d'enrôlement ; émission de licence signée (droit seul) ; endpoint clé publique ; enrôlement agent (jeton + clé/certificat d'installation) ; heartbeat signé ; pull de licence ; révocation licence ; révocation installation ; audit + corrélation ; contrôle d'accès négatif (sans session, mauvais step-up, jeton rejoué).
- **Hors périmètre de ce lot** : entitlements (L5.3), mTLS complet (entrée en matière en L6.1 selon phasage retenu), UI complète (minimale), agent actif, toute compatibilité legacy (CC-ADR-009).
- **Fichiers pressentis (indicatif, confirmé lot par lot)** : nouveau projet `backend/` + `frontend/` (emplacement à valider en Gate 1), migrations Flyway (`V1__admin_foundation.sql`…), modules `identity`, `access`, `audit`, `tenants`, `instances`, `licenses`, `agent`, `operations`, `frontend` pages + tests + CI.
- **Critères d'acceptation** : Gate 4 du pack (`docs/pack-control-center/docs/ROADMAP-ET-CRITERES.md`) + critères de `docs/blueprint/FEATURE-SPEC-PILOTE.md`.
- **Tests** : unitaires, intégration (PostgreSQL réel), architecture (ArchUnit), contrat OpenAPI dérive, E2E.
- **Dépendances** : Gate 3 acceptée ; ADR-004 à 008 acceptés.

## Séquencement recommandé

1. **Gate 0** : acceptation du dossier de phase 0.
2. **Phase 1** : blueprint adapté + menace + contrats + modèle de données + ADR ; **aucun code**.
3. **Gate 1** accepté → **Phase 2** UX → **Gate 2**.
4. **Gate 2** acceptée → **Lot L3.1** (squelette) sur autorisation explicite, lot par lot.

## Points de vigilance de planification

- Aucun lot ne dépend d'une migration de la base principale authority-pro (figée V1, ADR-0015) pendant le pilote.
- Le contrat d'application de l'entitlement côté Runtime AUTHORITY PRO (ADR-0032 non implémenté, pas d'API admin HTTP) doit faire l'objet d'un **ADR d'impact séparé côté authority-pro**, présenté et non appliqué ici.
- Aucun accès DB direct aux données AUTHORITY PRO ; aucun `platform_scope` / bypass RLS (ADR-0003).
- Le dépôt/l'emplacement du projet cible (Angular+Spring) sera créé uniquement après Gate 2, sur autorisation.
