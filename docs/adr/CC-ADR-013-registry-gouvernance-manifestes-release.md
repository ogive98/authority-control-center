# CC-ADR-013 — Gouvernance registry par contrat et manifestes de release signés

- **Statut** : Accepted (2026-12-18)
- **Portée** : lot L7 — L7.1 lecture/gouvernance du registry par contrat (sans dupliquer le read model du Runtime), L7.2 manifestes de release signés (version, canal, artéfacts, empreinte, provenance), Gate 5→6
- **Traçabilité** : décisions **owner-delegated** (2026-12-18). Le propriétaire a délégué les décisions recommandées (« prends les décisions recommandées à ma place, ne te bloque pas ») ; elles sont consignées comme `design-only` — aucune acceptation ADR formelle distincte n'est revendiquée.
- **Contexte** : le cahier des charges (§06 Module & Feature Registry, §08 Release & Update Manager) exige un catalogue de composants (identifiants stables, version, cycle de vie, disponibilité) et un catalogue de releases (versions, notes, artéfacts, **signature et provenance des packages**). L'architecture interdit de réimplémenter les moteurs du Runtime (registry ADR-0029, catalogue ADR-0030) : le CC gouverne **par contrat**. Aucune exécution de déploiement ou de mise à jour distante n'est livrée à ce lot (CC-ADR-006 : agent passif d'abord).

## Décisions

### D-L7-01 — Registry : déclaration agent fermée, instantané par installation

- `POST /control/v1/installations/registry` authentifié par la signature de requête de l'installation (même mécanisme que heartbeat/télémétrie ; une installation révoquée reçoit 403 `CC.INSTALLATION_REVOKED`).
- Charge utile **strictement fermée** (`RegistryPayloads`) : `collectedAt` (ISO 8601 dans la fenêtre ±5 min), `components` (1 à 100 entrées : `key` `^[a-z][a-z0-9_.-]{0,39}$` unique, `version` semver `x.y.z[-préversion]` ≤ 40 caractères). Tout champ inconnu, clé dupliquée ou version non semver est refusé (400 `CC.VALIDATION_FAILED`). Les composants sont triés par clé.
- Stockage : un **instantané par installation** (`cc_installation_registry`, clé primaire `installation_id`, upsert) et ses composants (`cc_installation_component`, clé primaire `installation_id, component_key`, remplacés à chaque déclaration). Le CC ne stocke aucune donnée métier ni chemin, et ne duplique pas le read model du Runtime : il reçoit une déclaration bornée de l'agent.
- Audit `REGISTRY_DECLARED` (acteur AGENT, cible INSTALLATION, métadonnées = nombre de composants uniquement).

### D-L7-02 — Gouvernance opérateur : vue agrégée et qualification de cycle de vie

- `GET /control/v1/operator/registry/components` (session, `read`) : vue agrégée paginée par clé (curseur de clé, limite 1..100, défaut 50 ; filtres `edition`, `instanceId`). Seules les installations `ACTIVE` sont comptées. Chaque ligne : `key`, `lifecycle` (`SUPPORTED|DEPRECATED|RETIRED` ou absent si non qualifié), `note`, `installationCount`, `lastReceivedAt`, `versions[{ version, installations }]`.
- `GET /control/v1/operator/instances/{instanceId}/registry` (session, `read`) : par installation de l'instance, la déclaration (`declared`, `collectedAt`, `receivedAt`, `components` avec cycle de vie qualifié).
- `POST /control/v1/operator/registry/components/{key}/lifecycle` : **L1** (step-up TOTP + CSRF, motif ≥ 8), opération `COMPONENT_LIFECYCLE_SET`, audit `COMPONENT_LIFECYCLE_CHANGED`. Le catalogue `cc_component_governance` peut qualifier un composant avant son déploiement (pré-qualification) ; la qualification est une décision de gouvernance tracée, **non propagée automatiquement** au Runtime.
- La déclaration d'un composant n'est pas une permission : le Runtime reste décideur final de ses modules et fonctionnalités (même principe que CC-ADR-004/011).

### D-L7-03 — Manifestes de release signés Ed25519 (signature et provenance)

- Enveloppe v1 identique aux autres documents (`ReleaseManifests.sign`) : `{ v: 1, alg: "ed25519", keyId, payload, signature }` sur `canonical_json(payload)` ; `keyId` `lic-…` de l'anneau de signature courant, clé publique exposée par `GET /control/v1/keys/license` et `GET /control/v1/keys/release` (alias de la même clé) ; `document_hash` = SHA-256 du payload canonique.
- Payload exact : `manifestId`, `edition` (code d'édition ou `"all"`), `version`, `channel` (`STABLE|BETA`), `minSupportedVersion` (optionnel), `notes` (optionnel), `releasedAt`, `artifacts[]`, `manifestVersion` (= 1). Chaque artéfact : `name`, `sha256` (64 hex minuscules, normalisé), `platform` (`WINDOWS|LINUX|MACOS|ANY`, défaut `ANY`), `sizeBytes` (optionnel, 0…10¹²), `url` (optionnel, `https://` uniquement).
- Validation fermée (`ReleaseManifests.normalize`) : 1 à 20 artéfacts, noms uniques (insensible à la casse), version semver, `minSupportedVersion` ≤ `version` (comparaison des triples majeurs/mineurs/correctifs), `notes` ≤ 1000, `editionCode` normalisé ou `all`, édition existante et active exigée sinon 400/404. Toute violation → 400 `CC.VALIDATION_FAILED`.
- Un seul manifeste par `(édition ou all, version, canal)` (index unique sur `coalesce(edition_code,'*'), version, channel`) : duplication → 409 `CC.CONFLICT`. Un manifeste garde son enregistrement même révoqué ; seuls `PUBLISHED` et `REVOKED` existent.

### D-L7-04 — Publication, révocation, liste et pull agent

- `POST /control/v1/operator/releases` : **L2** (step-up TOTP + CSRF + `Idempotency-Key`), opération `RELEASE_PUBLISH` (référence `release:<id>`), événement `PUBLISHED`, audit `RELEASE_PUBLISHED` (métadonnées : opération, édition ou `all`, version, canal, nombre d'artéfacts). Rejeu d'une clé connue → même manifeste.
- `POST /control/v1/operator/releases/{id}/revoke` : **L2** (step-up + `Idempotency-Key`), opération `RELEASE_REVOKE`, événement `REVOKED`, audit `RELEASE_REVOKED` ; 409 si déjà révoqué.
- `GET /control/v1/operator/releases` (curseur `publishedAt` décroissant ; filtres `edition` = manifestes applicables à l'édition, `version`, `channel`, `status`) et `GET /control/v1/operator/releases/{id}` (détail + événements + document signé).
- `GET /control/v1/installations/current/release` (signature de requête, paramètre optionnel `channel`, défaut `STABLE`) : retourne `{ channel, edition, release: { manifestId, version, channel, edition, releasedAt, documentHash, document } | null }`. Est servi le manifeste `PUBLISHED` du canal demandé applicable à l'édition de l'instance (manifeste spécifique à l'édition ou `all`), le plus récent par `publishedAt` ; un manifeste révoqué n'est jamais servi. Audit `RELEASE_PULLED` (canal, édition, état, manifeste/version si présent).
- **Aucune exécution de déploiement ou de mise à jour distante** : le CC publie et signe des manifestes (gouvernance), l'agent les tire ; leur application reste hors périmètre (CC-ADR-006, durcissement déploiement ultérieur).

### D-L7-05 — Console opérateur, tests et différés

- Console : onglet « Registre » (`/registry`) — tableau agrégé des composants, versions/installations, qualification de cycle de vie (TOTP), filtre instance ; onglet « Releases » (`/releases`) — publication d'un manifeste signé (édition, version, canal, version minimale, notes, artéfacts `nom | sha256 | plateforme | url`, motif, TOTP), filtres canal/statut, détail (artéfacts, événements, document signé), révocation ; détail d'instance — section « Registre déclaré » et lien « Registre » vers `/registry?instanceId=…`.
- Tests : unitaires domaine (`RegistryPayloadsTest`, `ReleaseManifestsTest`), ArchUnit (pureté `registry.domain`/`releases.domain`), migration V6 (tables + contraintes), E2E API avec PostgreSQL jetable (déclaration, refus, agrégation, qualification, publication/validation/signature vérifiée avec `/keys/release`, idempotence, doublon 409, pull STABLE/BETA/édition/all, révocation, audit) et E2E navigateur.
- Différés : exécution de déploiement/canary/rollback distant, registre des dépendances entre composants, alertes de fin de support, signature de paquets au-delà du manifeste, mTLS complet de l'agent (durcissement déploiement).

## Conséquences

- Migration V6 : `cc_installation_registry`, `cc_installation_component`, `cc_component_governance`, `cc_release_manifest`, `cc_release_event` (+ index dont index unique de portée et index partiel des manifestes publiés).
- OpenAPI passe en `0.5.0-draft` (ajouts uniquement : `/keys/release`, `/installations/registry`, `/installations/current/release`, `/operator/registry/components`, `/operator/registry/components/{key}/lifecycle`, `/operator/instances/{instanceId}/registry`, `/operator/releases`, `/operator/releases/{id}`, `/operator/releases/{id}/revoke` ; schémas `RegistryDeclarationRequest`, `RegistryDeclarationReceipt`, `RegistryComponentSummary`, `RegistryComponents`, `InstanceRegistry`, `ComponentLifecycleRequest`, `ComponentGovernance`, `ReleaseArtifact`, `PublishReleaseRequest`, `ReleaseEvent`, `ReleaseManifest`, `ReleaseList`, `ReleaseRef`, `CurrentReleaseResponse`).
- Le socle AUTHORITY PRO n'est pas modifié ; aucun accès SQL aux bases métier/legacy ; aucun shell, script ou chemin dans les contrats.

## Références

- CC-ADR-004 (licence/entitlement séparés), CC-ADR-006 (agent sortant passif), CC-ADR-007 (opérations), CC-ADR-008 (contrats/audit), CC-ADR-011 (step-up/idempotence), CC-ADR-012 (télémétrie/commandes).
- `docs/contracts/CONTRACTS-CONTROL-V1.md` §2–§3.4, `docs/contracts/control-v1.openapi.yaml` 0.5.0-draft.
- Migration `backend/src/main/resources/db/migration/V6__registry_and_releases.sql`.
