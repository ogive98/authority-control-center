# AUTHORITY Control Center

Plan de contrôle unique de l'écosystème **AUTHORITY** : identité opérateur MFA, audit chaîné, clients, instances, licences signées Ed25519, entitlements, installations et opérations — pour **toutes les éditions** (Standard, Standalone, Hybrid, Pro, Classic…) via un catalogue d'éditions extensible (CC-ADR-010). Les frontières de sécurité restent : aucun accès SQL aux bases métier/legacy, contrats `/control/v1` uniquement.

## Décisions (docs/adr)

- [CC-ADR-001](docs/adr/CC-ADR-001-stack-angular-spring-boot.md) — Angular + Spring Boot (modular monolith, PostgreSQL)
- [CC-ADR-002](docs/adr/CC-ADR-002-verticale-ts-gelee.md) — verticale TS gelée, aucun code repris
- [CC-ADR-004](docs/adr/CC-ADR-004-separation-licence-entitlement.md) — licence = droit signé Ed25519, entitlement séparé
- [CC-ADR-005](docs/adr/CC-ADR-005-identite-operateur-autonome.md) — identité opérateur autonome
- [CC-ADR-006](docs/adr/CC-ADR-006-agent-mtls-phase-passive.md) — agent sortant signé, passif d'abord
- [CC-ADR-007](docs/adr/CC-ADR-007-modele-operation-administrative.md) — opérations administratives persistées/idempotentes
- [CC-ADR-008](docs/adr/CC-ADR-008-contrats-api-audit-correle.md) — contrats `/control/v1`, OpenAPI, audit corrélé
- [CC-ADR-009](docs/adr/CC-ADR-009-perimetre-authority-pro-uniquement.md) — périmètre AUTHORITY PRO uniquement (superseded par CC-ADR-010)
- [CC-ADR-010](docs/adr/CC-ADR-010-plateforme-unique-toutes-editions.md) — plateforme unique toutes éditions AUTHORITY (catalogue extensible, `edition` sur instance/licence)
- [CC-ADR-011](docs/adr/CC-ADR-011-entitlements-separes-affectation-versionnee.md) — entitlements séparés versionnés signés, pull agent, cycle de vie, RBAC progressif
- [CC-ADR-012](docs/adr/CC-ADR-012-telemetrie-commandes-allowlistees.md) — télémétrie passive, commandes allowlistées signées (nonce, expiration, idempotence)
- [CC-ADR-013](docs/adr/CC-ADR-013-registry-gouvernance-manifestes-release.md) — gouvernance registry par contrat, manifestes de release signés (artéfacts, empreinte, provenance)
- [CC-ADR-014](docs/adr/CC-ADR-014-supervision-connexions-operations.md) — supervision en lecture seule (connexions, commandes, opérations, alertes calculées)
- [CC-ADR-015](docs/adr/CC-ADR-015-facturation-domaine-separe.md) — facturation : domaine commercial autonome, séparé du métier ERP (offres, abonnements, factures, encaissements manuels, tableau de bord)
- [CC-ADR-016](docs/adr/CC-ADR-016-durcissement-gate-6.md) — durcissement Gate 6 : clé privée de signature chiffrée en base, rôles PostgreSQL à privilèges minimaux, garde-fou de production, CSP, limitation par IP, vérification hors ligne de l'audit, sauvegarde chiffrée
- [CC-ADR-017](docs/adr/CC-ADR-017-identite-revocation-rotation.md) — identité : révocation, réinitialisation et rotation (R-21) — administration des opérateurs, mot de passe obligatoire, rotation de la paire Ed25519 et de `CC_MFA_ENCRYPTION_KEY`
- [CC-ADR-018](docs/adr/CC-ADR-018-marketplace.md) — Marketplace : éditeurs, fiches, versions certifiées, manifeste de version signé Ed25519, droits par client/instance et catalogue agent filtré par édition et compatibilité
- [CC-ADR-019](docs/adr/CC-ADR-019-support-customer-success.md) — Support & Customer Success : tickets et SLA dérivés, diagnostic sous consentement temporaire (≤ 7 jours, lecture seule), interventions, documentation, satisfaction, historique client
- [CC-ADR-020](docs/adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md) — dépendances, performance et gouvernance des correctifs : versions épinglées, Actuator réduit, gzip statique, lazy routes, projections SQL, clé privée à la demande, Dependabot/Trivy/SBOM
- [CC-ADR-021](docs/adr/CC-ADR-021-multi-operateurs-separation-taches.md) — multi-opérateurs et séparation des tâches (R-05, R-16, V12) : double contrôle automatique dès le 2e administrateur actif, matrice de rôles effective (`audit.read`), gouvernance des rôles, plafond et révocation ciblée des sessions
- [CC-ADR-022](docs/adr/CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md) — mesure continue des SLO (V13 `cc_slo_minute`, `GET /operator/slo/overview`, console SLO, alertes `SLO_ALERT`) et performance différée G5 (`OnPush`), G7 (threads virtuels en option), G8 (`@defer`, ETag conditionnel, défilement virtuel rejeté)
- [CC-ADR-023](docs/adr/CC-ADR-023-site-marchand-portail-stripe.md) — site marchand public et espace client : catalogue public, comptes/sessions portail, Stripe Checkout hébergé et virement manuel, webhooks signés idempotents, provisionnement automatique abonnement/facture/instance/licence (V14)
- [CC-ADR-024](docs/adr/CC-ADR-024-oidc-mfa-authenticite.md) — fournisseur d'identité OIDC/OAuth2 (Authorization Code + PKCE S256, JWKS EdDSA, refresh rotatifs), MFA TOTP et sessions portail, vérification d'authenticité avec cache hors ligne signé, contrat d'adaptation commun PRO/legacy/desktop (V15)
- [CC-ADR-025](docs/adr/CC-ADR-025-observabilite-alertes-support-distant.md) — observabilité Prometheus à jeton, canaux d'alerte signés HMAC avec relances et déduplication, console de support distant sous abonnement actif et consentement ALL temporaire audité (V16)
- [CC-ADR-026](docs/adr/CC-ADR-026-demarrage-automatique-runtime-bootstrap.md) — démarrage automatique runtime : bootstrap signé `GET /control/v1/installations/current/bootstrap`, bundle Ed25519 liant installation/instance/client/licence/entitlement avec fenêtres `refreshAfter`/`offlineCacheUntil`, refus audités et politique cliente de vérification/cache hors ligne (sans migration, V1–V16)

Dossier de validation, blueprint, contrats et UX : `docs/PHASE-1-VALIDATION.md`, `docs/PHASE-2-VALIDATION.md`, `docs/blueprint/`, `docs/contracts/`, `docs/ux/`. Durcissement (revue de sécurité, SLO, charge, restauration) : `docs/hardening/` ; acceptation Gate 6 : `docs/GATE-6-VALIDATION.md` ; procédures d'exploitation : `docs/runbooks/`.

## Structure

```
backend/   Spring Boot 4.1.4 / Java 21 — identité opérateur MFA, audit chaîné, health (port 8081)
frontend/  Angular 22.3.4 (CLI/build 22.3.2) — site public et espace client (`/tarifs`, `/inscription`, `/connexion`, `/portail` : offres, commandes Stripe/virement, abonnements, factures, instances, jetons d'installation) + connexion opérateur MFA et console : Supervision (accueil), Clients, Instances (télémétrie, registre déclaré), Licences, Entitlements, Commandes, Registre, Releases, Facturation, Marketplace, Support, Audit, Éditions, Opérateurs (ADMIN, clés de signature), changement de mot de passe, SLO, sélecteur d'édition et vue consolidée « Toutes éditions »
docs/      ADR, blueprint, contrats, UX, validations, hardening, runbooks
tools/     contrôles documentaires, rôles PostgreSQL (db), sauvegarde et restauration (backup), tests de bout en bout, charge et retour arrière (gate6)
```

## Prérequis

- JDK 21, Node.js 24.24 (voir `.nvmrc`), Docker (PostgreSQL 16.16 en local sur le port 5440)

## Démarrage local

```bash
cp .env.example .env
# éditer .env : renseigner CC_DB_PASSWORD, CC_MFA_ENCRYPTION_KEY, CC_MFA_CHALLENGE_SECRET et CC_SIGNING_MASTER_KEY
#   openssl rand -base64 32   (trois fois, valeurs distinctes)
docker compose up -d db
# Pile locale créée avant le lot L10 (volume existant) : appliquer une seule fois les rôles à privilèges minimaux
#   docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d authority_cc -v ON_ERROR_STOP=1' < tools/db/roles.sql
#   docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d postgres' -e 'ALTER DATABASE authority_cc OWNER TO cc_migrator'
#   puis, en interactif (psql ... puis \password cc_app et \password cc_migrator), fixer les mots de passe de CC_DB_PASSWORD et CC_FLYWAY_PASSWORD

# 1. Provisionner le premier opérateur (une seule fois, sortie affichée une seule fois : notez TOTP + clés de secours)
set -a && . ./.env && set +a
cd backend && ./mvnw -DskipTests package
java -jar target/authority-control-center-backend-0.1.0-SNAPSHOT.jar --provision

# 2. Démarrer le backend
java -jar target/authority-control-center-backend-0.1.0-SNAPSHOT.jar

# 3. Démarrer le frontend (proxy /control → http://127.0.0.1:8081)
cd ../frontend && npm ci && npm start
```

- Frontend : http://localhost:4200
- API : http://127.0.0.1:8081/control/v1/health — Actuator : `/actuator/health`, `/actuator/health/ready`
- Pile conteneurisée : `docker compose up --build` → frontend sur http://127.0.0.1:8088

## Tests

```bash
cd backend && ./mvnw test          # unitaires (TOTP RFC 6238, AES-GCM, clés de secours, challenge, Ed25519, audit, ArchUnit)
cd frontend && npm run build
node tools/check-docs.mjs          # liens et présences documentaires

# Tests de durcissement (base jetable dédiée obligatoire : conteneur PostgreSQL sur le port 5441, jamais la production)
node tools/gate6/e2e.mjs                   # 42 contrôles : en-têtes, session MFA, CSRF, limitation par IP, clé chiffrée, audit, garde-fou
node tools/gate6/identity-e2e.mjs          # 88 contrôles : opérateurs (désactivation, réinitialisations, sessions), mot de passe obligatoire, rotation Ed25519 et clé MFA
node tools/gate6/marketplace-e2e.mjs       # 66 contrôles : éditeurs, fiches, versions (revue, certification, manifeste signé vérifié), catalogue, droits, pull agent
node tools/gate6/support-e2e.mjs           # 98 contrôles : tickets, SLA, consentement diagnostic, interventions, documentation, historique client, tableau de bord
node tools/gate6/approvals-e2e.mjs         # 166 contrôles : double contrôle (202 → approbation → exécution), rejet/annulation/expiration, rôles, matrice audit.read, plafond et révocation de sessions
node tools/gate6/portal-e2e.mjs            # 56 contrôles : catalogue public, inscription/connexion portail, CSRF, Stripe Checkout et webhooks signés idempotents, virement manuel opérateur, provisionnement abonnement/facture/instance/licence, jetons d'enrôlement
node tools/gate6/restore-rollback-test.mjs # restauration d'une sauvegarde chiffrée et retour arrière (version précédente, schéma V7 → courant V16)
node tools/gate6/slo-e2e.mjs               # 46 contrôles : mesure continue SLO (échantillonnage, V13, API 4 fenêtres, alertes, manifestes, rétention, ETag 304)
node tools/gate6/oidc-e2e.mjs              # 67 contrôles : clients OIDC, PKCE/refresh rotatifs, JWKS EdDSA, MFA TOTP et sessions portail, vérification d'authenticité et assertion hors ligne
node tools/gate6/observability-e2e.mjs     # 91 contrôles : scrape Prometheus à jeton et jauges, webhook signé HMAC (relance, déduplication), alerte de test, support distant sous abonnement + consentement ALL, vues auditées, commandes allowlistées, révocation et refus journalisés
node tools/gate6/load.mjs                  # charge : santé, connexion, battement et retrait signés, lecture (1, 10, 50 simultanées)   # option CC_GATE6_VIRTUAL_THREADS=true pour le A/B threads virtuels
```

CI GitHub Actions : `.github/workflows/ci.yml` (documentation, frontend, backend, migrations, images, sécurité) ; mises à jour hebdomadaires des dépendances via `.github/dependabot.yml` ; politique de correctifs : `docs/hardening/PATCH-POLICY.md` ; remédiation audit 2026-12-22 : `docs/hardening/REMEDIATION-2026-12-22.md`.

## Sécurité

- Opérateur : mot de passe BCrypt (12), TOTP chiffré AES-256-GCM (`CC_MFA_ENCRYPTION_KEY`), défi MFA HMAC (`CC_MFA_CHALLENGE_SECRET`), clés de secours à usage unique (lot de 3, rotation à l'usage).
- Session : cookie `cc_session` HttpOnly / SameSite=Strict / Secure en prod, TTL 15 min, en-tête `X-CSRF-Token` obligatoire sur les actions authentifiées.
- Anti-bruteforce : 5 échecs / 15 min par e-mail et par facteur → `429 CC.RATE_LIMITED`.
- Erreurs RFC 9457 (`application/problem+json`) avec `code`, `traceId`, `instance` ; corrélation `X-Request-Id`.
- Audit append-only chaîné (SHA-256, verrou consultatif PostgreSQL) : provisioning, connexions, MFA, récupération, déconnexion.
- Aucune clé ni table partagée avec un autre système (CC-ADR-009).
- Lot L10 (CC-ADR-016) : clé privée de signature chiffrée en base (AES-256-GCM sous `CC_SIGNING_MASTER_KEY`, rotation avec clé précédente) ; l'application se connecte avec le rôle `cc_app` (ni superutilisateur ni propriétaire, audit en ajout seul) et les migrations avec `cc_migrator` (`tools/db/roles.sql`) ; démarrage refusé en production (`CC_ENV=production`) si la configuration est dangereuse ; CSP et en-têtes de sécurité ; IP réelle derrière proxy (`CC_FORWARD_HEADERS_STRATEGY=native`) et limitation par IP des routes d'authentification (`429 CC.RATE_LIMITED`) ; contrôle hors ligne de l'audit : `java -jar <jar> --verify-audit` ; sauvegarde chiffrée : `tools/backup/cc-backup.sh` et `tools/backup/cc-restore.sh` (procédures dans `docs/runbooks/`).

- Lot L10.1 (CC-ADR-017, R-21) : administration des opérateurs par le rôle `ADMIN` (création, désactivation/réactivation, réinitialisation mot de passe / TOTP, révocation des sessions, step-up + motif + idempotence + audit) ; changement de mot de passe obligatoire (`mustChangePassword`, `403 CC.PASSWORD_CHANGE_REQUIRED`) ; rotation de la paire Ed25519 de signature (historique public `GET /control/v1/keys/history`) ; rotation de `CC_MFA_ENCRYPTION_KEY` via `CC_MFA_ENCRYPTION_KEY_PREVIOUS` et rechiffrement au démarrage des secrets TOTP.
- Lot L9.2 (CC-ADR-018, V10) : Marketplace — éditeurs `OFFICIAL|PARTNER`, fiches `MODULE|EXTENSION|CONNECTOR|TEMPLATE|COMPONENT`, versions semver avec revue de sécurité et certification définitives, publication d'un manifeste signé Ed25519 (empreinte SHA-256 de l'artefact, aucun binaire hébergé), catalogue opérateur, droits par client/instance (`ACTIVE`/`REVOKED`), pull agent filtré par édition, droit et compatibilité applicative (`GET /control/v1/installations/current/marketplace`).
- Lot L9.3 (CC-ADR-019, V11) : Support & Customer Success — tickets `SUP-AAAA-%06d` et SLA dérivés par priorité (`P1`–`P4`), affectation, commentaires, statuts, satisfaction, consentement de diagnostic temporaire (≤ 7 jours, révocable, un seul actif par ticket/instance) donnant une lecture seule de la télémétrie et du registry **déjà reçus** (audit `SUPPORT_DIAGNOSTIC_VIEWED`), interventions déclarées, documentation `INTERNAL|CUSTOMER`, historique client et tableau de bord ; aucune donnée ERP, aucune session distante.
- Lot L13 (CC-ADR-023, V14) : site marchand public et espace client — catalogue public (offres actives, éditions, marketplace), inscription/connexion portail (cookie `cc_portal_session` HttpOnly, CSRF tourné, jeton et CSRF hachés), commandes Stripe Checkout hébergées (aucune donnée carte dans le CC, webhooks `Stripe-Signature` HMAC et idempotents, contrôle montant/devise/référence) ou virement manuel (confirmation/annulation opérateur avec step-up et idempotence), provisionnement automatique abonnement `ACTIVE` + facture `PAID` + paiement `CARD|BANK_TRANSFER` + instance + licence `ACTIVE`, espace client (abonnements, factures, instances, jetons d'enrôlement) ; clés Stripe et URL publique fournies par l'environnement (`CC_STRIPE_SECRET_KEY`, `CC_STRIPE_WEBHOOK_SECRET`, `CC_PORTAL_PUBLIC_URL`, `.env.example`).
- Lot L14 (CC-ADR-024, V15) : identité et authenticité pour toutes les éditions — fournisseur OpenID Connect / OAuth 2.0 (`/control/v1/oidc/.well-known/openid-configuration`, `jwks`, `authorize`, `token`, `userinfo`, `revoke` ; Authorization Code + PKCE S256, jetons JWT EdDSA, refresh opaques rotatifs avec révocation de famille sur rejeu), registre opérateur des clients par édition (`/control/v1/operator/oidc/clients`), MFA TOTP (`POST /public/auth/mfa/verify`) et gestion des sessions de l'espace client (`/account/sessions/**`, `/account/mfa/**`), vérification publique d'authenticité (`POST /control/v1/public/authenticity/verify`) avec assertion et cache hors ligne signé, contrat d'adaptation commun (`docs/contracts/IDENTITY-AND-AUTHENTICITY-ADAPTERS.md`).
- Lot L15 (CC-ADR-025, V16) : observabilité et support distant — point de scrape Prometheus dédié protégé par jeton Bearer (`GET /control/v1/metrics/prometheus`, jauges `cc.business.*`, `cc.build.info`, `cc.slo.*` ; `CC_METRICS_SCRAPE_TOKEN` vide = endpoint désactivé), canaux d'alerte `LOG`/`WEBHOOK` (`GET /operator/alerts/channels`, `GET /operator/alerts/deliveries`, `POST /operator/alerts/test` idempotent), webhook sortant signé `X-CC-Signature` HMAC-SHA256 avec charge v1, relances et déduplication persistées (`cc_alert_delivery`), console de support distant par abonnement actif et consentement `ALL` temporaire (`/control/v1/operator/support/tickets/{id}/remote-sessions`, `GET /remote-sessions/{id}/views/{TELEMETRY|REGISTRY|COMMANDS|LICENSE}`, commandes allowlistées signées, fin/révocation, refus journalisés `SUPPORT_REMOTE_DENIED`), console **SLO** (canaux d'alerte) et console **Support** (console de support distant).
- Lot L16 (CC-ADR-026, sans migration) : démarrage automatique runtime — `GET /control/v1/installations/current/bootstrap` authentifié par signature d'installation, réponse `Cache-Control: no-store` avec identité installation/instance/client, licence et entitlement courants et bundle Ed25519 v1 liant identité/édition/environnement, états, hashs SHA-256 canoniques des documents servis et fenêtres `refreshAfter`/`offlineCacheUntil` (`PT15M`/`PT24H` par défaut, variables `CC_RUNTIME_BOOTSTRAP_REFRESH_AFTER`/`CC_RUNTIME_BOOTSTRAP_OFFLINE_TTL`), refus explicites audités (`CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, `CC.INSTALLATION_REVOKED`, `RUNTIME_BOOTSTRAP_REFUSED`), audit `RUNTIME_BOOTSTRAP_PULLED`, contrat OpenAPI `0.16.0-draft` et politique cliente dans `docs/contracts/IDENTITY-AND-AUTHENTICITY-ADAPTERS.md` §7.

## Lots suivants

- **L4.1** ✅ verticale pilote : clients/tenants de référence, instances, jetons d'enrôlement, licence signée Ed25519, agent passif (enrôlement, heartbeat, pull licence), révocations, audit corrélé
- **L5** ✅ entitlements séparés signés (affectation versionnée, pull agent, révocation), cycle de vie clients/instances, événements licence, jetons expirés, squelette RBAC (CC-ADR-011)
- **L6** ✅ télémétrie passive (santé, version, métriques, fraîcheur), commandes allowlistées signées Ed25519 (enveloppe, nonce, expiration, idempotence, pull agent, résultat idempotent), test hors-ligne/reconnexion (CC-ADR-012)
- **L7** ✅ gouvernance registry par contrat (déclaration agent fermée, vue agrégée, qualification de cycle de vie) et manifestes de release signés Ed25519 (édition/canal, artéfacts avec empreinte SHA-256, provenance, pull agent STABLE/BETA) — sans exécution de déploiement distant (CC-ADR-013)
- **L8** ✅ supervision en lecture seule des connexions (états dérivés, seuils de fraîcheur), commandes (débit, latence, taux d'échec, activité 7 jours) et opérations (historique, filtres risque/type), alertes calculées — read model dérivé sans nouvelle table (CC-ADR-014) ; L8.2 évaluation DEC-013 AI Gateway : non retenu dans le CC, moteur Runtime, gouvernance par contrat différée (`docs/blueprint/EVALUATION-DEC-013-AI-GATEWAY.md`)
- **L9** ✅ (hors pilote) L9.1 facturation : domaine commercial autonome séparé du métier ERP (DEC-014, CC-ADR-015) — offres/tarifs (TVA unique 0..30 %), abonnements, factures à numérotation annuelle `INV-AAAA-%06d` (brouillon → émise → payée/annulée, unicité de période non annulée), encaissements manuels (virement/chèque/espèces/autre, partiels, sans dépassement), tableau de bord MRR/ARR/encours/taux d'encaissement/activité 6 mois ; aucun connecteur de paiement, aucune donnée comptable ERP ; **L9.2** ✅ Marketplace (CC-ADR-018, V10) : éditeurs, fiches, versions revues/certifiées, manifeste signé, catalogue et droits, pull agent ; **L9.3** ✅ Support (CC-ADR-019, V11, owner-delegated) : tickets et SLA dérivés, diagnostic sous consentement temporaire, interventions, documentation, satisfaction, historique client
- **L10** ✅ durcissement Gate 6 (CC-ADR-016) : revue de sécurité (12 constats : 10 corrigés après L10.1, 2 acceptés), clé privée de signature chiffrée (V8), rôles à privilèges minimaux, garde-fou de production, CSP, limitation par IP, vérification hors ligne de l'audit, sauvegarde chiffrée, exercices de restauration / retour arrière (20 contrôles, RTO 15 s) et de charge (cibles SLO respectées à charge nominale), 4 runbooks ; **L10.1** ✅ identité R-21 (CC-ADR-017, V9) : F-10 corrigé (administration des opérateurs, mot de passe obligatoire, rotation Ed25519 et clé MFA)
- **L11** ✅ livré le 2026-12-23 (CC-ADR-021, V12, owner-delegated) : multi-opérateurs et séparation des tâches (R-05, R-16) — double contrôle automatique dès le 2e administrateur actif (`202` → approbation par un ADMIN distinct → exécution idempotente par le demandeur ; résidu `SINGLE_OPERATOR` tracé en mono-opérateur), matrice de rôles effective (`audit.read` sur l'audit brut et le détail des opérations), gouvernance des rôles, plafond de 5 sessions avec éviction et révocation ciblée ; preuve locale `tools/gate6/approvals-e2e.mjs` 166/166 ; ouverture multi-opérateurs en production conditionnée à R-12 et aux exercices de production
- **L12** ✅ livré le 2026-12-23 (CC-ADR-022, V13, owner-delegated) : mesure continue des SLO — échantillonnage des 4 SLI, agrégats conservateurs par minute (`cc_slo_minute`, rétention 35 jours), API `GET /control/v1/operator/slo/overview` (1 h/24 h/7 j/28 j), console **SLO**, alertes journalisées `SLO_ALERT`, manifestes sauvegarde/restauration (`CC_SLO_STATUS_DIR`), scripts `cc-backup.sh`/`cc-restore.sh` ; performance différée : `OnPush` sur tous les composants (G5), threads virtuels en option A/B mesuré (G7), `@defer` et ETag conditionnel `editions`/`me` (G8, défilement virtuel rejeté) ; preuve locale `tools/gate6/slo-e2e.mjs` 46/46 ; mesure SLO en production (sonde externe) encore à rejouer
- **Remédiation 2026-12-22** ✅ (CC-ADR-020) : Spring Boot 4.1.4, Angular 22.3.4 (CLI/build 22.3.2), PostgreSQL 16.16, Node.js 24.24 pour le build, images durcies (Temurin 21.0.13.1, nginx 1.31.11, mises à jour Ubuntu/Alpine au build) ; Actuator réduit (`health,info`, `heapdump.access: none`), gzip des actifs statiques uniquement, routes Angular paresseuses, projections SQL explicites, clé privée déchiffrée à la demande, limites mémoire des conteneurs, Dependabot et job CI `images` (Trivy) ; preuves locales (backend 132 tests, E2E 294/294, restauration 20/20 avec RTO 18 s, charge 6/6) ; **CI distante verte le 2026-12-22** (run `51070967676`, 6/6 jobs), aucune preuve en production
- **L13** ✅ livré le 2026-12-23 (CC-ADR-023, V14, owner-delegated) : site marchand public et espace client — `/tarifs`, `/inscription`, `/connexion`, `/portail` ; API publique `/control/v1/public/**` et compte `/control/v1/account/**` ; supervision opérateur `/control/v1/operator/portal/**` ; preuve locale `tools/gate6/portal-e2e.mjs` 56/56, non-régression `e2e.mjs` 42/42, `MigrationQualificationTest` (V14) et `npm run build` verts ; CI distante verte le 2026-12-23, run `51356263069` ; compte Stripe, clés, endpoint webhook, domaine/TLS et CGV/TVA restent à la charge du propriétaire
- **L14** ✅ livré le 2026-12-24 (CC-ADR-024, V15, owner-delegated) : fournisseur d'identité OIDC/OAuth2, MFA TOTP et sessions portail, vérification d'authenticité avec cache hors ligne signé et contrat commun PRO/legacy/desktop ; preuve locale `tools/gate6/oidc-e2e.mjs` 67/67, non-régression `portal-e2e.mjs` 56/56 et `identity-e2e.mjs` 88/88, `mvnw test` 174 tests (1 skip) et `npm run build` verts ; domaine/TLS, `CC_OIDC_ISSUER`/`CC_PORTAL_PUBLIC_URL` publics et enregistrement des clients OIDC réels par édition restent à la charge du propriétaire
- **L15** ✅ livré le 2026-12-24 (CC-ADR-025, V16, owner-delegated) : métriques Prometheus à jeton et jauges métier/SLO, canaux d'alerte `LOG`/`WEBHOOK` signés HMAC avec relances, déduplication et alerte de test idempotente, console de support distant sous abonnement actif et consentement `ALL` temporaire audité (vues TELEMETRY/REGISTRY/COMMANDS/LICENSE, commandes allowlistées signées, révocation automatique du consentement, refus journalisés) ; preuve locale `tools/gate6/observability-e2e.mjs` 91/91, non-régression `e2e` 42/42, `identity-e2e` 88/88, `portal-e2e` 56/56, `slo-e2e` 46/46, `support-e2e` 98/98, `approvals-e2e` 166/166, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `mvnw test` 174 tests (1 skip) et `npm run build` verts ; jeton de scrape, endpoint webhook/secret HMAC, règle Prometheus/Grafana et politique de consentement restent à la charge du propriétaire
- **L16** ✅ livré le 2026-12-24 (CC-ADR-026, sans migration V17, owner-delegated) : démarrage automatique runtime — endpoint agent signé `GET /control/v1/installations/current/bootstrap` retournant identité installation/instance/client, licence et entitlement courants et bundle Ed25519 v1 (hashs SHA-256 canoniques, fenêtres `refreshAfter`/`offlineCacheUntil` plafonnées), refus explicites et persistés (`CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, `CC.INSTALLATION_REVOKED`), audit `RUNTIME_BOOTSTRAP_PULLED`/`RUNTIME_BOOTSTRAP_REFUSED` ; preuve locale `tools/gate6/bootstrap-e2e.mjs` 38/38, non-régression `e2e` 42/42, `identity-e2e` 88/88, `marketplace-e2e` 66/66, `support-e2e` 98/98, `approvals-e2e` 166/166, `slo-e2e` 46/46, `portal-e2e` 56/56, `oidc-e2e` 67/67, `observability-e2e` 91/91, `mvnw test` 178 tests (1 skip), `npm run build` et `check-docs` verts ; implémentation du client de démarrage dans chaque édition (protection OS de la clé privée, cache atomique, mode hors ligne), domaine/TLS, sauvegarde des clés et coffre de secrets restent à la charge du propriétaire
