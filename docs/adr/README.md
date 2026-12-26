# ADR du Control Center AUTHORITY

## Série en vigueur (plateforme unique toutes éditions AUTHORITY — CC-ADR-010)

| ADR | Titre | Statut |
|---|---|---|
| [CC-ADR-001](CC-ADR-001-stack-angular-spring-boot.md) | Stack Angular + Spring Boot | Accepted |
| [CC-ADR-002](CC-ADR-002-verticale-ts-gelee.md) | Verticale TS gelée, aucun code repris | Accepted |
| [CC-ADR-003](CC-ADR-003-perimetre-pilote-covelli.md) | Périmètre pilote Fattorie Covelli d'abord | Superseded par CC-009 |
| [CC-004](CC-ADR-004-separation-licence-entitlement.md) | Séparation licence / entitlement | Accepted |
| [CC-ADR-005](CC-ADR-005-identite-operateur-autonome.md) | Identité opérateur autonome | Accepted (Gate 1, 2026-12-17) |
| [CC-ADR-006](CC-ADR-006-agent-mtls-phase-passive.md) | Agent : mTLS, enveloppe signée, passif d'abord | Accepted (Gate 1, 2026-12-17) |
| [CC-ADR-007](CC-ADR-007-modele-operation-administrative.md) | Modèle d'opération administrative | Accepted (Gate 1, 2026-12-17) |
| [CC-ADR-008](CC-ADR-008-contrats-api-audit-correle.md) | Contrats `/control/v1`, OpenAPI, audit corrélé | Accepted (Gate 1, 2026-12-17) |
| [CC-ADR-009](CC-ADR-009-perimetre-authority-pro-uniquement.md) | Périmètre : AUTHORITY PRO uniquement (frontières de sécurité conservées) | Superseded par CC-010 |
| [CC-ADR-010](CC-ADR-010-plateforme-unique-toutes-editions.md) | Plateforme unique : toutes les éditions AUTHORITY (catalogue extensible, `edition` sur instance/licence, navigation par édition + vue consolidée) | Accepted (2026-12-17) |
| [CC-ADR-011](CC-ADR-011-entitlements-separes-affectation-versionnee.md) | Entitlements séparés : affectation versionnée signée, pull agent, cycle de vie, RBAC progressif (owner-delegated) | Accepted (2026-12-18) |
| [CC-ADR-012](CC-ADR-012-telemetrie-commandes-allowlistees.md) | Télémétrie passive et commandes allowlistées signées (enveloppe, nonce, expiration, idempotence) (owner-delegated) | Accepted (2026-12-18) |
| [CC-ADR-013](CC-ADR-013-registry-gouvernance-manifestes-release.md) | Gouvernance registry par contrat et manifestes de release signés (artéfacts, empreinte, provenance) (owner-delegated) | Accepted (2026-12-18) |
| [CC-ADR-014](CC-ADR-014-supervision-connexions-operations.md) | Supervision en lecture seule des connexions, commandes et opérations ; alertes calculées, read model dérivé (owner-delegated) | Accepted (2026-12-18) |
| [CC-ADR-015](CC-ADR-015-facturation-domaine-separe.md) | Facturation : domaine commercial autonome, séparé du métier ERP (offres, abonnements, factures, encaissements manuels, tableau de bord) (owner-delegated) | Accepted (2026-12-19) |
| [CC-ADR-016](CC-ADR-016-durcissement-gate-6.md) | Durcissement Gate 6 : clé privée de signature chiffrée en base, rôles PostgreSQL à privilèges minimaux, garde-fou de production, CSP, limitation par IP, vérification hors ligne de l'audit, sauvegarde chiffrée et exercices (choix du lot et des options par le propriétaire, conception owner-delegated) | Accepted (2026-12-19) |
| [CC-ADR-017](CC-ADR-017-identite-revocation-rotation.md) | Identité : révocation, réinitialisation et rotation (dette R-21, suite de F-10) — administration des opérateurs, changement de mot de passe obligatoire, rotation de la paire Ed25519 et de `CC_MFA_ENCRYPTION_KEY` (owner-delegated) | Accepted (2026-12-22) |
| [CC-ADR-018](CC-ADR-018-marketplace.md) | Marketplace : éditeurs, fiches, versions semver revues et certifiées, manifeste de version signé Ed25519, catalogue opérateur, droits par client/instance et catalogue agent filtré par édition et compatibilité (owner-delegated) | Accepted (2026-12-22) |
| [CC-ADR-019](CC-ADR-019-support-customer-success.md) | Support & Customer Success : tickets et SLA dérivés, diagnostic à distance sous consentement temporaire, interventions, documentation, satisfaction, historique client (owner-delegated) | Accepted (2026-12-22) |
| [CC-ADR-020](CC-ADR-020-dependances-performance-gouvernance-correctifs.md) | Dépendances, performance et gouvernance des correctifs : versions épinglées, Actuator réduit, gzip statique, lazy routes, projections SQL, clé privée à la demande, mémoire conteneurs, Dependabot/Trivy/SBOM (owner-delegated) | Accepted (2026-12-22) |
| [CC-ADR-021](CC-ADR-021-multi-operateurs-separation-taches.md) | Multi-opérateurs et séparation des tâches (R-05, R-16) : double contrôle automatique dès le 2e administrateur actif, matrice de rôles effective (`audit.read`), gouvernance des rôles, plafond et révocation ciblée des sessions (V12, `approvals-e2e.mjs` 166/166) | **Accepted** (2026-12-23) |
| [CC-ADR-022](CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md) | Mesure continue des SLO : échantillonnage, agrégats par minute (V13), API `slo/overview`, tableau de bord et alertes journalisées ; performance différée G5 (`OnPush`), G7 (threads virtuels en option), G8 (`@defer`, ETag conditionnel, défilement virtuel rejeté) (`slo-e2e.mjs` 46/46) | **Accepted** (2026-12-23) |
| [CC-ADR-024](CC-ADR-024-oidc-mfa-authenticite.md) | Fournisseur d'identité OIDC/OAuth2 (Authorization Code + PKCE S256, JWKS EdDSA, refresh rotatifs avec détection de rejeu), MFA TOTP et gestion des sessions portail, vérification d'authenticité logicielle avec assertion et cache hors ligne signé, contrat commun pour toutes les éditions (V15, `oidc-e2e.mjs` 67/67) | **Accepted** (2026-12-24) |
| [CC-ADR-023](CC-ADR-023-site-marchand-portail-stripe.md) | Site marchand public et espace client : catalogue public, comptes clients et sessions portail, commandes Stripe Checkout hébergées (aucune donnée carte) et virement manuel, webhooks signés idempotents, provisionnement automatique abonnement/facture/instance/licence, console publique `/tarifs`, `/inscription`, `/connexion`, `/portail` (V14, `portal-e2e.mjs` 56/56) | **Accepted** (2026-12-23) |
| [CC-ADR-025](CC-ADR-025-observabilite-alertes-support-distant.md) | Observabilité Prometheus à jeton (jauges métier/SLO), canaux d'alerte `LOG`/`WEBHOOK` signés HMAC avec relances, déduplication et alerte de test idempotente, console de support distant sous abonnement actif et consentement `ALL` temporaire audité (vues, commandes allowlistées signées, révocation, refus journalisés) (V16, `observability-e2e.mjs` 91/91) | **Accepted** (2026-12-24) |
| [CC-ADR-026](CC-ADR-026-demarrage-automatique-runtime-bootstrap.md) | Démarrage automatique runtime : `GET /control/v1/installations/current/bootstrap` signé retournant identité installation/instance/client, licence et entitlement courants liés par un bundle Ed25519 v1 (hashs SHA-256 canoniques des documents), fenêtres `refreshAfter`/`offlineCacheUntil` plafonnées, refus tracés (`CC.INSTANCE_INACTIVE`, `CC.CUSTOMER_INACTIVE`, `CC.INSTALLATION_REVOKED`) et politique cliente de vérification/cache hors ligne ; sans migration (V1–V16) (`bootstrap-e2e.mjs` 38/38) | **Accepted** (2026-12-24) |
| [CC-ADR-027](CC-ADR-027-integration-cliente-demarrage-runtime.md) | Intégration cliente du démarrage runtime : réponse d'enrôlement liée (`edition`, `environment`), `keyFingerprint` SHA-256 SPKI exposé à l'opérateur, rotation de la clé d'installation (`POST /operator/installations/{id}/rotate-key`, opération `INSTALLATION_KEY_ROTATE` L2, audit `INSTALLATION_KEY_ROTATED`, rejeu idempotent), client runtime de référence (vérifications, cache atomique, hors ligne, purge sur révocation) ; sans migration (V1–V16) (`runtime-client-e2e.mjs` 45/45) | **Accepted** (2026-12-25) |
| [CC-ADR-028](CC-ADR-028-diagnostics-flotte.md) | Diagnostics de flotte du démarrage runtime : index d'audit V17, endpoint opérateur `GET /operator/installations/{id}/bootstrap-diagnostics` (état `NEVER_PULLED|HEALTHY|STALE|REFUSED|REVOKED`, dernier pull/refus, compteurs, cache hors ligne, événements récents, lecture seule), filtres serveur `targetType`/`targetId`/`action` du journal d'audit, console (filtres Audit, panneau Diagnostic Instances), jauges Prometheus `cc.business.runtime_bootstrap.*` et alertes `RUNTIME_BOOTSTRAP_REFUSING`/`RUNTIME_BOOTSTRAP_STALE` (V17, `fleet-diagnostics-e2e.mjs` 47/47) | **Accepted** (2026-12-26) |

Série « scope legacy AUTHORITY » (ADR-0001…0005, audit Control Center pour AUTHORITY legacy, pilote Fattorie Covelli) : **archivée localement** dans `docs/archive/scope-legacy-authority/` (hors Git) — hors périmètre de ce projet, conservée pour historique uniquement.

Les ADR `ADR-0001` → `ADR-0034` du dépôt `authority-pro` restent la référence du socle AUTHORITY PRO ; les ADR `CC-ADR-*` ci-dessus sont propres au Control Center.

## Décisions de conception validées au Gate 1 (2026-12-17)

- Signature des documents licence/entitlement : **Ed25519** sur JSON canonique (clés triées, UTF-8, sans espaces, nombres normalisés — profil type RFC 8785).
- Hash des mots de passe opérateur : **argon2id** (m=19456 KiB, t=2, p=1) ; BCrypt 12 reste propre au socle authority-pro.
- Transport agent : **polling HTTPS sortant** avec backoff exponentiel + jitter et `ETag`/`If-None-Match` ; SSE/WebSocket évalués en L6.
- Préfixe d'erreur RFC 9457 : `urn:authority-cc:problem:*`.
- Emplacement du projet : ce dépôt, `backend/` (Spring Boot) et `frontend/` (Angular), `agent/` (Java 21) plus tard — créés **après Gate 2 uniquement**.
- L4.1 livré **sans application Runtime** : la licence est tirée par l'agent, sans modification du socle `authority-pro`.
