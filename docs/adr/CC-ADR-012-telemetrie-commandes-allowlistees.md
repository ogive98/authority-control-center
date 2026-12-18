# CC-ADR-012 — Télémétrie passive et commandes allowlistées signées

- **Statut** : Accepted (2026-12-18)
- **Portée** : lot L6 — L6.1 télémétrie passive (santé, version, métriques, horodatage), L6.2 commandes allowlistées signées (enveloppe, nonce, expiration, idempotence) + test hors-ligne/reconnexion, Gate 5
- **Traçabilité** : décisions **owner-delegated** (2026-12-18). Le propriétaire a délégué les décisions recommandées (« prends les décisions recommandées à ma place, ne te bloque pas ») ; elles sont consignées comme `design-only` — aucune acceptation ADR formelle distincte n'est revendiquée.
- **Contexte** : CC-ADR-006 prévoit un agent sortant signé, passif d'abord. L4.1 a livré l'enrôlement, le heartbeat et le pull de licence ; L5 les entitlements. Le Gate 5 exige : agent enrôlé et révocable, télémétrie passive, commandes signées allowlistées, anti-rejeu et expiration, aucun shell arbitraire, test hors-ligne/reconnexion, journal et résultat vérifiables.

## Décisions

### D-L6-01 — Télémétrie passive : endpoint agent signé, instantané unique par installation

- `POST /control/v1/installations/telemetry` authentifié par la signature de requête de l'installation (même mécanisme que heartbeat/licence/entitlements : `X-Installation-Id`, `X-Request-Timestamp`, `X-Request-Signature`). Une installation révoquée reçoit 403 `CC.INSTALLATION_REVOKED`.
- Charge utile **strictement fermée** (`TelemetryPayloads`) : `appVersion` (≤ 64), `health` ∈ `OK|DEGRADED|FAILING`, `collectedAt` (ISO 8601 dans la fenêtre ±5 min), `components` optionnel (≤ 50 : `name` `^[a-z][a-z0-9_.-]{0,39}$` unique, `status` ∈ `UP|DEGRADED|DOWN`, `message` ≤ 200), `metrics` optionnel (≤ 50 : clés normalisées, valeurs numériques finies bornées à ±1e15), `clockSkewMs` optionnel (entier borné). Tout champ inconnu est refusé (400 `CC.VALIDATION_FAILED`).
- Stockage : un **instantané par installation** (`cc_installation_telemetry`, clé primaire `installation_id`, upsert) contenant `app_version`, `health`, `components` (jsonb), `metrics` (jsonb), `collected_at`, `received_at`, `clock_skew_ms`. Le heartbeat met à jour `last_seen_at`/version/santé comme avant.
- Audit `TELEMETRY_RECEIVED` (acteur AGENT, cible INSTALLATION, métadonnées `health`, `components`, `metrics` = nombres d'entrées — jamais le contenu brut).

### D-L6-02 — Fraîcheur dérivée et vue opérateur

- `GET /control/v1/operator/instances/{id}/telemetry` (session opérateur, `read`) retourne `{ instanceId, staleAfterSeconds, offlineAfterSeconds, generatedAt, installations[] }`.
- Chaque ligne d'installation : `installationId`, `installationStatus`, `lastSeenAt`, `lastHealth`, `freshness`, `lastContactAt`, `ageSeconds`, `telemetry` (instantané ou absent).
- Dernier contact = `max(last_seen_at, telemetry.received_at)`. Fraîcheur (`TelemetryFreshness`) : `FRESH` si âge ≤ `cc.telemetry.stale-after` (défaut PT2M), `STALE` si ≤ `cc.telemetry.offline-after` (défaut PT5M), sinon `OFFLINE` ; `NONE` sans aucun contact ; un horodatage futur est traité comme `FRESH`.
- L'agent n'est pas modifié côté socle : l'endpoint est un contrat additionnel `/control/v1`, aucune écriture dans la base métier.

### D-L6-03 — Allowlist de commandes, paramètres stricts

- Trois types seulement (`CommandTypes.ALLOWLIST`) : `HEALTH_CHECK` (aucun paramètre), `SYNC_NOW` (`scope` optionnel ∈ `ALL|LICENSE|ENTITLEMENTS`), `COLLECT_TELEMETRY` (`includeMetrics` booléen optionnel). Tout autre type (ex. `EXEC_SHELL`) est refusé (400) ; aucun shell, script ni chemin n'est accepté. Paramètres inconnus refusés, clés triées, `schemaVersion = 1`.

### D-L6-04 — Enveloppe signée v1, nonce et expiration

- `CommandDocuments.payload(...)` produit exactement 12 champs : `commandId`, `operationId`, `agentId`, `targetInstanceId`, `commandType`, `schemaVersion`, `issuedAt`, `expiresAt`, `nonce`, `idempotencyKey`, `parameters`, `policyContext`.
- Signature Ed25519 avec la clé courante (`keyId` `lic-…`, même anneau que licence/entitlements, vérifiable via `GET /control/v1/keys/license`) ; enveloppe `{ v: 1, alg: "ed25519", keyId, payload, signature }` sur `canonical_json(payload)` ; `document_hash` = SHA-256 du payload canonique.
- `nonce` aléatoire unique (16 octets, contrainte UNIQUE), `idempotency_key` unique, `expires_at` : défaut now + `cc.agent.command-default-ttl` (PT10M), plafond `cc.agent.command-max-ttl` (PT1H), doit être dans le futur.
- Le document signé est stocké tel quel (`cc_command.document` jsonb) et relisible à l'identique.

### D-L6-05 — Émission / annulation opérateur (L2, step-up, idempotence)

- `POST /control/v1/operator/commands` : L2 (step-up TOTP + `Idempotency-Key`), opération `COMMAND_ISSUE`, raison ≥ 8, installation `ACTIVE` (409 sinon), instance `ACTIVE` (409), client `ACTIVE` (409). Rejeu d'une clé connue → même commande. Événement `ISSUED`, audit `COMMAND_ISSUED`.
- `POST /control/v1/operator/commands/{id}/cancel` : L2 (step-up + `Idempotency-Key`), opération `COMMAND_CANCEL`, uniquement une commande `ISSUED` (409 si déjà livrée, terminée ou annulée). Événement `CANCELLED`, audit `COMMAND_CANCELLED`.
- `GET /operator/commands` (curseur, filtres `edition`, `instanceId`, `installationId`, `status`), `GET /operator/commands/{id}` (détail + événements + document signé).

### D-L6-06 — Livraison par pull agent, anti-rejeu et expiration paresseuse

- `GET /control/v1/installations/current/commands` : l'installation ne voit **que ses propres** commandes `ISSUED|DELIVERED` non expirées (≤ 20 par pull, ordre `issued_at, id`). Une commande `ISSUED` passe `DELIVERED` (`delivered_at`) avec événement `DELIVERED` ; une commande déjà `DELIVERED` non expirée est **redélivrée** (l'agent doit dédupliquer par `commandId` + `idempotencyKey` et vérifier la signature). Audit `COMMANDS_PULLED` (nombre).
- `POST /control/v1/installations/current/commands/{commandId}/result` : charge utile fermée `{ status: SUCCEEDED|FAILED, summary ≤ 500, data ≤ 30 entrées }` (`CommandResults`). Refusé si la commande n'appartient pas à l'installation (404), n'est pas `DELIVERED` (409), est expirée (409 `CC.COMMAND_EXPIRED`) ou annulée (409).
- **Premier résultat gagnant** : un second résultat identique (comparaison canonique) est un rejeu idempotent (200, `replayed: true`) ; un résultat différent est un conflit (409). Événement `SUCCEEDED`/`FAILED`, audit `COMMAND_SUCCEEDED`/`COMMAND_FAILED`.
- **Expiration paresseuse** : `expireStale(now)` s'exécute à chaque lecture/émission/pull/annulation et passe les commandes ouvertes échues à `EXPIRED` (`completed_at`), avec événement `EXPIRED` (acteur `system`) et audit `COMMAND_EXPIRED`. Une commande expirée n'est plus livrée ni acceptable. **Test hors-ligne/reconnexion** : une commande non tirée pendant la coupure expire sans effet ; au retour de l'agent, elle n'est pas livrée et un résultat tardif est refusé en 409 `CC.COMMAND_EXPIRED` ; la télémétrie au retour repasse la fraîcheur à `FRESH`.

### D-L6-07 — Console opérateur

- Page `/commands` (onglet « Commandes ») : émission (choix d'installation active, type, paramètres conditionnels, expiration optionnelle, motif, TOTP), liste scopée par édition + filtre instance, détail (paramètres, résultat, événements, document signé), annulation des commandes `ISSUED`.
- Détail d'instance : section « Télémétrie » (fraîcheur, dernière synchro, version/santé, composants, métriques, alerte hors ligne) et lien « Commandes » vers `/commands?instanceId=…`.

### D-L6-08 — Portée de sécurité et différés

- Transport : signature de requête Ed25519 par installation (déjà en place) ; le renforcement mTLS complet reste un chantier de durcissement déploiement (aucune PKI d'agent émise à ce lot) — non revendiqué comme livré.
- Aucun shell arbitraire, aucune exécution de commande système par le CC : le serveur ne fait que signer l'intention allowlistée ; l'agent (hors socle ici) reste responsable de l'exécution et rend un résultat borné.
- Tests : unitaires domaine (`CommandTypesTest`, `CommandResultsTest`, `CommandDocumentsTest`, `TelemetryPayloadsTest`, `TelemetryFreshnessTest`), ArchUnit (pureté `commands.domain`), migration V5, E2E API avec PostgreSQL jetable (télémétrie, fraîcheur, expiration/offline, idempotence, anti-rejeu, révocation) et E2E navigateur.

## Conséquences

- Migration V5 : `cc_installation_telemetry`, `cc_command`, `cc_command_event` (+ index dont index partiel sur `expires_at` des commandes ouvertes).
- OpenAPI passe en `0.4.0-draft` (ajouts uniquement : endpoints agent télémétrie/commandes/résultat, endpoints opérateur télémétrie d'instance et commandes, schémas `Command`, `CommandEvent`, `DeliveredCommand`, `TelemetrySnapshot`, `InstallationTelemetry`, `InstanceTelemetry`, requêtes d'émission/annulation/résultat ; code `CC.COMMAND_EXPIRED`).
- Le socle AUTHORITY PRO n'est pas modifié ; l'agent d'application consommant ces contrats reste à livrer (lot agent ultérieur).

## Références

- CC-ADR-006 (agent signé, passif d'abord), CC-ADR-007 (opérations), CC-ADR-008 (contrats/audit), CC-ADR-011 (entitlements/step-up/idempotence).
- `docs/contracts/CONTRACTS-CONTROL-V1.md` §2–§3.3, `docs/contracts/control-v1.openapi.yaml` 0.4.0-draft.
- Migration `backend/src/main/resources/db/migration/V5__telemetry_and_commands.sql`.
