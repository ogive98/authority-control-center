# FEATURE SPEC — Verticale pilote (Gate 4)

- **ID** : FEAT-PILOT-01
- **Statut** : proposé (Gate 1)
- **Date** : 2026-12-17
- **Périmètre** : AUTHORITY PRO uniquement (CC-ADR-009)
- **ADRs liés** : CC-ADR-001, 002, 004, 005, 006, 007, 008

## 1. Valeur

Prouver de bout en bout, sur une architecture Angular + Spring Boot indépendante, la chaîne de gouvernance du Control Center : un opérateur authentifié crée une référence client, une instance AUTHORITY PRO, émet une licence signée (droit) séparée des entitlements, enrôle un agent passif, reçoit ses heartbeats, sert la licence au pull, révoque, et laisse une trace d'audit corrélée.

## 2. Dans le périmètre

1. Connexion opérateur : mot de passe → défi TOTP → session (`cc_session`), step-up TOTP pour toute action sensible.
2. Référentiel client (`platform_customer`) et référence de tenant (`tenant_reference`).
3. Instance gérée (`managed_instance`) et jeton d'enrôlement à usage unique (`enrollment_token`) affiché une seule fois.
4. Clé publique de licence exposée par contrat (`GET /control/v1/keys/license`).
5. Enrôlement d'installation (`POST /control/v1/installations/enroll`) avec jeton + clé publique d'installation ; mTLS en préparation.
6. Heartbeat signé (`POST /control/v1/installations/heartbeat`) : version, santé, décalage horaire.
7. Émission de licence signée (`POST /control/v1/operator/licenses`) — document de droit seul, signature Ed25519 + `keyId`.
8. Pull de la licence courante (`GET /control/v1/installations/current/license`) et vérification locale de la signature.
9. Révocation de licence et d'installation (avec step-up + raison, idempotente, opération persistée).
10. Audit corrélé (`correlation_id`) de toutes les étapes + vue minimale console.

## 3. Hors périmètre (lots suivants)

Entitlements (assignation + application) — L5.3 ; mTLS complet et PKI — L6.1 ; agent actif/commandes — Gate 5 ; UI complète et design system — phase 2 ; rôles multiples, ABAC appris — L5.5 ; releases/registry/IA/billing — différés.

## 4. Permissions (matrice proposée)

| Action | Permission | Niveau risque | Step-up | Opération persistée |
|---|---|---|---|---|
| Lire dashboard, listes | `read` | L0 | non | non |
| Créer client/tenant/instance | `create` | L1 | obligatoire (pilote) | oui |
| Générer/révoquer jeton d'enrôlement | `create`/`revoke` | L2 | oui | oui |
| Émettre licence | `create` | L2 | oui | oui |
| Révoquer licence | `revoke` | L2 | oui | oui |
| Révoquer installation | `revoke` | L2 | oui | oui |
| Enrôler / heartbeat / pull (agent) | contrat agent (mTLS+signature) | — | signature requête | événement audit |

Pilote : un opérateur avec rôle `PLATFORM_OWNER` ; la séparation demandeur/approbateur/exécutant s'active dès qu'un second opérateur existe.

## 5. États et transitions

- `managed_instance` : `PENDING` (créée) → `ACTIVE` (premier heartbeat) → `REVOKED` | `DISABLED`.
- `enrollment_token` : `ACTIVE` → `USED` (consommé atomiquement) | `EXPIRED` | `REVOKED`.
- `installation` : `ACTIVE` → `REVOKED` (heartbeat/pull suivants → `403` code stable).
- `license` : `ISSUED` → état dérivé `ACTIVE` / `GRACE` / `EXPIRED` / `REVOKED` (cf. `DATA-MODEL-CC.md`).
- `operation` : `PENDING_APPROVAL → APPROVED → RUNNING → SUCCEEDED|FAILED|EXPIRED|CANCELLED` (états du pack sans `DISPATCHED/ACKNOWLEDGED` au pilote).

## 6. Contrats impactés

`GET /control/v1/keys/license`, `POST /control/v1/installations/enroll`, `POST /control/v1/installations/heartbeat`, `GET /control/v1/installations/current/license`, routes opérateur internes sous `/control/v1/operator/**` (session + CSRF + step-up), erreurs RFC 9457 `urn:authority-cc:problem:*`. Voir `docs/contracts/CONTRACTS-CONTROL-V1.md` et `control-v1.openapi.yaml`. Événements : noms documentés, livraison différée.

## 7. Critères d'acceptation

- **Parcours nominal** : le scénario complet (login+MFA → client → instance → jeton → enrôlement → heartbeat → licence émise → pull vérifié → révocation licence → pull reflète `REVOKED` → révocation installation → heartbeat refusé) passe en E2E.
- **Contrôles d'accès négatifs** : sans session → 401 ; session sans step-up sur émission avec code erroné → 403 code stable ; jeton d'enrôlement rejoué → refus ; requête signée avec horodatage hors fenêtre → refus ; signature altérée → refus ; jeton d'une autre installation pour un pull → refus.
- **Audit** : chaque étape produit un enregistrement corrélé (`correlation_id`), avec acteur, action, cible, résultat ; l'opération sensible est reliée à son audit.
- **Contrat** : `control-v1.openapi.yaml` à jour, test de dérive vert.
- **Architecture** : ArchUnit (frontières modules), aucune dépendance à une base métier/legacy.
- **Tests** : unitaires, intégration PostgreSQL réel, contrat, E2E, négatifs ; CI verte.
- **Docs** : feature spec + ADR + modèle de données à jour.

## 8. Risques (rappel)

R-02/R-03/R-04/R-06 : le contrat d'application côté Runtime AUTHORITY PRO n'existe pas encore — hors pilote L4.1 (la licence est tirée par l'agent, sans application dans le Runtime). R-05 : mono-opérateur accepté. R-08 : mTLS complet en L6.1.

## 9. Questions ouvertes

- Nom/emplacement du projet Angular+Spring (Gate 1).
- Algorithme de signature : Ed25519 proposé (aligné socle/ADR-0032 à confirmer).
- Format exact du document de licence (`licenseVersion`, champs) et de l'enveloppe d'entitlement.
- Transport agent (polling HTTPS avec backoff par défaut, SSE/WebSocket à évaluer en L6).
- Réutilisation d'argon2id vs BCrypt 12 pour les mots de passe opérateur (proposé argon2id).
