# CC-ADR-011 — Entitlements séparés : affectation versionnée signée, cycle de vie et RBAC progressif

- **Statut** : Accepted (2026-12-18)
- **Portée** : lot L5 — L5.1 référentiel/cycle de vie, L5.2 licence signée versionnée événementielle, L5.3 entitlements séparés + contrat Runtime, L5.4 jetons/révocation, L5.5 squelette rôles/permissions/politiques
- **Traçabilité** : décisions **owner-delegated** (2026-12-18). Le propriétaire a délégué les décisions recommandées (« prends les décisions recommandées à ma place, ne te bloque pas ») ; elles sont consignées comme `design-only` — aucune acceptation ADR formelle distincte n'est revendiquée.
- **Contexte** : CC-ADR-004 sépare la licence (droit contractuel) de l'entitlement (capacité). Le contrat `GET /control/v1/installations/current/entitlements` existait dès L4.1 mais l'agent retournait toujours `assignment: null`. L4.2 a ouvert la plateforme toutes éditions (CC-ADR-010) et la console opérateur.

## Décisions

### D-L5-01 — Affectation par instance, signée par le même anneau de clés

- Une affectation d'entitlement porte sur **une instance** (`instance_id`), hérite de `edition_code` de l'instance (filtre/affichage), et est signée **Ed25519** avec la clé de signature courante (`keyId` `lic-…`), publiée par `GET /control/v1/keys/license`.
- Le payload signé est exactement celui du contrat §3.2 : `assignmentId`, `customerId`, `instanceId`, `modules`, `limits`, `effectiveFrom`, `expiresAt`, `assignmentVersion` — **sans édition** ni permission.
- Enveloppe v1 identique à la licence : `{ v: 1, alg: "ed25519", keyId, payload, signature }` sur `canonical_json(payload)` ; `document_hash` = SHA-256 du payload canonique.

### D-L5-02 — Une seule affectation vivante par instance, versions croissantes

- Index unique partiel `cc_entitlement_assignment (instance_id) WHERE status = 'ASSIGNED'`.
- Une nouvelle affectation **remplace** l'affectation vivante précédente dans la même transaction : l'ancienne passe `REVOKED` avec motif « Remplacée par l'affectation vN » et reçoit un événement `SUPERSEDED` (métadonnées `supersededBy`, `assignmentVersion`).
- `assignment_version` = `max(assignment_version) + 1` par instance (contrainte `UNIQUE (instance_id, assignment_version)`).

### D-L5-03 — Normalisation et validation

- Modules : clés `^[a-z][a-z0-9_.-]{0,39}$`, ≤ 50, minuscules, dédoublonnées, triées.
- Limites : mêmes clés, valeurs entières 0…1 000 000 000, ≤ 50, triées.
- Au moins un module ou une limite requis. `effectiveFrom` par défaut = now (microsecondes), refusé s'il est dans le passé. `expiresAt` requis, strictement après `effectiveFrom` et après now.
- Client `ACTIVE` et instance ni `REVOKED` ni `DISABLED` exigés (409 sinon).

### D-L5-04 — Pull agent authentifié, document servi seulement si ACTIVE

- `GET /control/v1/installations/current/entitlements` authentifie l'installation (signature de requête Ed25519) puis retourne `{ assignment: <document signé> }` **uniquement** si l'affectation vivante est `ASSIGNED` et `effectiveFrom ≤ now < expiresAt` (état dérivé `ACTIVE`), sinon `{ assignment: null }`.
- Audit `ENTITLEMENTS_PULLED` (acteur AGENT, métadonnées `state`, `assignmentId` si présent).

### D-L5-05 — API opérateur des entitlements

- `/control/v1/operator/entitlements` : `GET` liste paginée (filtres `edition`, `instanceId`), `POST` affectation (L2 : step-up TOTP + `Idempotency-Key`, opération `ENTITLEMENT_ASSIGN`, rejeu idempotent `entitlement:<id>`), `GET /{id}` (détail + événements), `POST /{id}/revoke` (L2 : step-up TOTP + `Idempotency-Key`, opération `ENTITLEMENT_REVOKE`).
- Audit chaîné `ENTITLEMENT_ASSIGNED` / `ENTITLEMENT_REVOKED` (métadonnées `operationId`, `instanceId`, `edition`, `assignmentVersion`, `supersededAssignmentId` le cas échéant).
- Événements d'affectation : `ASSIGNED`, `SUPERSEDED`, `REVOKED` dans `cc_entitlement_event`.

### D-L5-06 — Cycle de vie clients / instances (L5.1)

- `POST /operator/customers/{id}/tenants` : ajout d'un tenant de référence (L1 + step-up, opération `TENANT_CREATE`, audit `TENANT_CREATED`).
- `POST /operator/customers/{id}/status` : `ACTIVE ↔ DISABLED` (L2 + step-up ; 400 si autre valeur, 409 si statut identique ; opération `CUSTOMER_STATUS_CHANGE`).
- `POST /operator/instances/{id}/status` : `ACTIVE ↔ DISABLED` (L2 + step-up ; `REVOKED` terminal → 409 ; `ACTIVE` refusé depuis `PENDING` → 409 « waiting enrollment » ; statut identique → 409 ; opération `INSTANCE_STATUS_CHANGE`).
- `LicenseService.issue` et l'affectation d'entitlement refusent un client non `ACTIVE` (409).

### D-L5-07 — Licence : détails événementiels (L5.2)

- Le détail `GET /operator/licenses/{id}` expose `events` (`LicenseEventView` : `id`, `type`, `actorId`, `occurredAt`, `metadata`) ; la liste omet `events`. Chaque émission/révocation trace `ISSUED` / `REVOKED`.

### D-L5-08 — Jetons d'enrôlement : expiration dérivée et révocation gardée (L5.4)

- Le statut exposé dérive `EXPIRED` lorsqu'un jeton `ACTIVE` a dépassé `expires_at` (`EnrollmentToken.effectiveStatus(now)`).
- La révocation n'affecte plus qu'un jeton `ACTIVE` **et non expiré** (`expires_at > now`), sinon 409.

### D-L5-09 — Squelette RBAC / politiques, activation progressive (L5.5)

- Migration V4 : `cc_role` (OPERATOR, ADMIN, AUDITOR), `cc_permission` (`read`, `create`, `update`, `approve`, `execute`, `revoke`, `export`), `cc_role_permission` (OPERATOR : read/create/update/execute/revoke ; ADMIN : les 7 ; AUDITOR : read/export), `cc_policy` (vide).
- Le runtime opérateur reste sur les rôles existants (`cc_operator.roles` → permissions `read`/`write`/`admin`/`audit.read`) : activation progressive, aucun changement de comportement d'autorisation.

### D-L5-10 — Console opérateur

- Nouvelle page `/entitlements` (onglet « Entitlements ») : liste scopée par édition + vue consolidée, formulaire d'affectation (modules virgule, limites `clé=valeur` par ligne, début effectif optionnel, expiration, motif, TOTP ; clé d'idempotence conservée jusqu'au succès), révocation, détail avec événements et document signé.
- Licences : timeline des événements sur le détail. Clients : ajout de tenant et désactivation/réactivation. Instances : désactivation/réactivation (L2).

## Conséquences

- Le contrat agent L5.3 est désormais réellement servi ; l'agent peut vérifier la signature avec `GET /control/v1/keys/license` et appliquer modules/limites sous sa propre décision (le Runtime reste décideur final).
- La licence reste strictement le droit ; aucun module ni quota n'entre dans le payload licence.
- Le catalogue RBAC est présent en base pour une activation ultérieure sans refonte ; les tests de migration vérifient les rôles/permissions seedés.
- OpenAPI passe en `0.3.0-draft` (ajouts uniquement : endpoints opérateur, schémas `Entitlement`, `EntitlementEvent`, `LicenseEvent`, requêtes de statut/tenant, `events` sur le détail licence).

## Références

- CC-ADR-004 (séparation licence / entitlement), CC-ADR-006 (agent signé), CC-ADR-007 (opérations), CC-ADR-008 (contrats/audit), CC-ADR-010 (toutes éditions).
- `docs/contracts/CONTRACTS-CONTROL-V1.md` §2–§3.2, `docs/contracts/control-v1.openapi.yaml` 0.3.0-draft.
- Migration `backend/src/main/resources/db/migration/V4__entitlements_and_lifecycle.sql`.
