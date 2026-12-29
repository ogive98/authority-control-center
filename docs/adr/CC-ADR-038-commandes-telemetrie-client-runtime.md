# CC-ADR-038 — Consommation des commandes allowlistées signées et télémétrie par le client runtime de référence (L28)

- **Statut** : Accepted (owner-delegated, 2026-12-29)
- **Contexte** : L6 (CC-ADR-012) a livré le contrat serveur des commandes allowlistées signées (`HEALTH_CHECK`, `SYNC_NOW`, `COLLECT_TELEMETRY`) et de la télémétrie passive. L25 (CC-ADR-035) a livré le client runtime de référence limité à `enroll`, `pull`, `status` et `fingerprint`. Le client ne consommait ni les commandes ni la télémétrie, et laissait R-09 sans preuve d'échec fermé côté agent.
- **Décideur** : propriétaire (mandat du 2026-12-29 « continue tt les L28 puis enchaine avec integration embarquée dans authority et authority pro ») ; conception, implémentation et preuves owner-delegated sur base jetable.

## Contexte et choix de périmètre

- La tranche est livrée **dans le Control Center** (client runtime de référence, preuves Gate 6, documentation). **Aucun changement backend, aucune migration** : la chaîne Flyway reste **V1–V21**, l'OpenAPI reste `0.27.0-draft`, aucun endpoint n'est ajouté ou modifié.
- **Hors périmètre explicite** : tout fichier de `authority-pro` ou du legacy AUTHORITY (l'intégration embarquée reste régie par la proposition d'impact `docs/blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md`, non appliquée) ; toute forme d'exécution de shell, de script ou d'action arbitraire ; une file d'attente persistante côté agent au-delà du registre local de résultats.
- Le client de référence reste sans dépendance externe : Node.js 24, bibliothèque `tools/gate6/runtime-client.mjs` (modèle exécutable, ajout d'une requête signée générique) et CLI `tools/runtime-client/cc-runtime-client.mjs` (`commands`, `telemetry`).

## Décisions

### D-L28-01 — Requête signée générique côté client de référence

- `RuntimeBootstrapClient` expose `signedRequest(method, path, rawBody)` : message canonique `METHOD\npath\ntimestampMs\nsha256hex(rawBody)` identique à `AgentSignature` côté serveur, signature Ed25519 encodée base64, en-têtes `X-Installation-Id`, `X-Request-Timestamp`, `X-Request-Signature`, `Content-Type: application/json` pour les méthodes autres que `GET`.
- `signedGet(path)` reste l'encapsulation `GET` existante (comportement bootstrap inchangé) ; `signedPost(path, bodyObject)` signe le corps JSON exact transmis.

### D-L28-02 — Tirage et vérification stricte des commandes signées

- `cc-runtime-client.mjs commands --state-dir <dir> [--json]` appelle `GET /control/v1/installations/current/commands` en requête signée, puis récupère les ancres via `GET /control/v1/keys/history`.
- Refus préalable : réseau → `COMMANDS_REFUSED code=NETWORK_ERROR` (exit 3) ; `403` → `reason = body.code`, purge du cache si `CC.INSTALLATION_REVOKED`, `CC.INSTALLATION_UNKNOWN`, `CC.INSTANCE_INACTIVE` ou `CC.CUSTOMER_INACTIVE` (`COMMANDS_REFUSED code=<raison> status=403 purged=<bool>`) ; autre statut → `COMMANDS_REFUSED code=HTTP_<statut> status=<statut> purged=false` ; clés indisponibles → `KEY_HISTORY_UNAVAILABLE`.
- Pour chaque commande livrée, vérification dans l'ordre : enveloppe `{v:1, alg:"ed25519", keyId, payload, signature}` (`COMMAND_FORMAT_INVALID`) ; ancres `keyId` (`COMMAND_KEY_UNKNOWN`) ; signature Ed25519 sur le JSON canonique du payload (`COMMAND_SIGNATURE_INVALID`) ; liaison `payload.commandId` UUID identique au `commandId` livré, `agentId = installationId`, `targetInstanceId = instanceId`, `commandType` identique au type livré, `schemaVersion = 1`, clé d'idempotence non vide, `parameters` objet facultatif (`COMMAND_BINDING_MISMATCH`) ; allowlist `HEALTH_CHECK|SYNC_NOW|COLLECT_TELEMETRY` (`COMMAND_UNKNOWN_TYPE`) ; `expiresAt` ISO valide et strictement future (`COMMAND_EXPIRED`).
- Toute commande en échec de vérification est **ignorée** : ajoutée à `skipped` avec son code, jamais exécutée, jamais rapportée, jamais inscrite au registre local.

### D-L28-03 — Exécution locale sans shell et résultats bornés

- `HEALTH_CHECK` : n'exécute que l'évaluation locale du cache ; résultat `SUCCEEDED` avec `data {cache_present, usable, rights, key_protection}` et résumé `Runtime healthy` ou `Runtime degraded: <raison>`.
- `SYNC_NOW` : périmètre `scope` ∈ `ALL|LICENSE|ENTITLEMENTS` (défaut `ALL`) ; appelle `refresh()` signé du bundle ; en cas de refus serveur, résultat `FAILED` (`Sync refused: <raison>`) avec `data {scope}` ; sinon `SUCCEEDED` avec `data {scope, license, entitlement, usable}`.
- `COLLECT_TELEMETRY` : envoie l'instantané de télémétrie calculé localement puis rapporte `SUCCEEDED` (`data {health, sent, cache_present}`) ou `FAILED` si l'envoi est refusé.
- Aucun shell, aucun script, aucun téléchargement de code : les seules actions sont l'évaluation locale du cache, le tirage signé du bundle et l'envoi de télémétrie. Une erreur d'exécution produit `FAILED` avec un résumé borné à 500 caractères ; les schémas de résultat restent ceux de `CommandResults` (clés `^[a-z][a-z0-9_.-]{0,39}$`, valeurs chaîne ≤ 200, booléens, nombres bornés, ≤ 30 entrées).

### D-L28-04 — Registre local idempotent et rapport exact des résultats

- `commands-ledger.json` (version 1, `entries` indexées par `commandId`) est écrit atomiquement (`0600`, fichier temporaire + `fsync` + renommage via `writeJsonAtomic`). Chaque entrée contient `idempotencyKey`, `executedAt`, `result`, `reportedAt`, `outcome` (`PENDING`, `REPORTED`, `REPLAYED`, `CC.COMMAND_EXPIRED`, `CC.CONFLICT`, `RESULT_REJECTED`). Il ne contient jamais le jeton d'enrôlement ni de matériel de clé privée.
- Redélivrance : une commande déjà rapportée (`reportedAt` renseigné) est ignorée (`COMMAND_ALREADY_REPORTED`) sans réexécution ni `POST` ; une clé d'idempotence divergente pour un même `commandId` est refusée (`COMMAND_IDEMPOTENCY_MISMATCH`).
- Accusé perdu : si le registre contient un résultat non rapporté (`reportedAt` nul), le client **rejoue le résultat mémorisé** sans réexécuter la commande ; le serveur répond `200 {replayed:true}` et l'entrée passe à `REPLAYED`. Un `409 CC.COMMAND_EXPIRED` ou `CC.CONFLICT` est terminal (`reportedAt` renseigné, `outcome` = code) ; un autre refus laisse l'entrée reprenable (`RESULT_REJECTED`/`RESULT_NOT_REPORTED`).
- Sortie : texte `COMMANDS_PROCESSED installation=<id> pulled=<n> reported=<n> skipped=<n>` ou JSON `{ok, installationId, pulled, reported, skipped[], results[]}` ; chaque résultat expose `{commandId, commandType, status, reported, replayed, code}`.

### D-L28-05 — Télémétrie fermée et émission autonome

- `cc-runtime-client.mjs telemetry --state-dir <dir> [--json]` envoie un instantané fermé sur `POST /control/v1/installations/telemetry` : `appVersion` (version déclarée à l'enrôlement via `--app-version`, défaut `0.1.0`, conservée dans `client-state.json`, tronquée à 64), `health` (`OK` si le cache accorde des droits utilisables, `DEGRADED` sinon), `collectedAt` ISO, `components [{name:"runtime", status:"UP"|"DEGRADED"}]`, `metrics {cache_present, rights_usable}` ; `clockSkewMs` n'est pas émis par le client de référence.
- Réponse `200` : `TELEMETRY_SENT installation=<id> health=<santé>` (JSON `{ok, installationId, health, usable, cachePresent, collectedAt}`), exit 0. Refus `403` : `TELEMETRY_REFUSED code=<raison> status=403 purged=<bool>`, purge du cache si code de purge, exit 3. Autre refus : `TELEMETRY_REFUSED code=HTTP_<statut> status=<statut> purged=false`, exit 3. Le même calcul d'instantané alimente `COLLECT_TELEMETRY` et `HEALTH_CHECK`.

### D-L28-06 — Documentation, contrats et périmètre

- Aucun changement backend, aucune migration (V1–V21), aucun changement OpenAPI (`0.27.0-draft`).
- Documentation : présent ADR, `docs/adr/README.md`, `docs/PLAN-LOTS.md` (L28), `docs/RISK-REGISTER.md` (R-09), `docs/runbooks/RUNTIME-CLIENT.md` (commandes, télémétrie, registre, codes), `docs/blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md` (consommation commandes/télémétrie, toujours **non appliquée**), `docs/GATE-6-VALIDATION.md`, `README.md`.
- Preuve : nouvelle suite `tools/gate6/runtime-client-commands-e2e.mjs` (base jetable `authority_cc_gate6_client_commands`, port HTTP 8127), avec un serveur HTTP local de test qui relaie les résultats au backend réel et sert des commandes forgées pour prouver l'échec fermé.
- Aucun fichier de `authority-pro` ni du legacy n'est créé ou modifié ; l'intégration embarquée reste une décision propre à chaque dépôt.

## Conséquences

- Le client runtime de référence consomme désormais les deux contrats L6 (commandes et télémétrie) avec vérification cryptographique, échec fermé, registre idempotent sans secret et sorties stables.
- R-09 reçoit une preuve côté agent : allowlist, enveloppe signée, liaison à l'installation, expiration, idempotence locale et serveur, journal d'audit unique, aucun shell. L'exécution embarquée réelle dans les éditions reste à livrer par leurs dépôts.
- Les commandes non conformes, forgées ou expirées ne quittent jamais le client sans trace d'exécution ; une copie du répertoire d'état ne donne pas accès à la clé privée, protégée par le coffre OS.

## Preuves (2026-12-29, base jetable `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/runtime-client-commands-e2e.mjs` : **42/42** (exit 0, base `authority_cc_gate6_client_commands`, HTTP 8127). Couverture : migrations V1–V21 sans migration L28 ; enrôlement avec version `1.2.3` conservée ; premier tirage vide et registre créé ; `HEALTH_CHECK` (tirage signé, exécution locale, résultat `SUCCEEDED`, vue opérateur `cache_present=true/usable=false/LICENSE_REQUIRED/WINDOWS_DPAPI`, événements `DELIVERED`/`SUCCEEDED`, audit `COMMAND_SUCCEEDED` unique) ; redélivrance déjà rapportée ignorée sans `POST` (`COMMAND_ALREADY_REPORTED`) ; accusé perdu simulé → rejeu du résultat mémorisé sans réexécution, serveur `replayed=true`, `outcome=REPLAYED`, audit inchangé ; registre local sans jeton ni clé privée ; `SYNC_NOW` `scope=LICENSE` (`NONE`/`NONE`/`usable=false`) ; `COLLECT_TELEMETRY` (`DEGRADED`, `sent=true`, `cache_present=true`, vue opérateur version/santé/métriques/fraîcheur `FRESH`, audit `TELEMETRY_RECEIVED`) et télémétrie autonome (audit incrémenté à 2) ; commande expirée non délivrée, statut `EXPIRED`, événement `system`, audit `COMMAND_EXPIRED`, absente du registre ; cinq commandes forgées (clé inconnue, signature altérée, liaison rompue, type `EXEC_SHELL`, expirée) refusées avant exécution avec codes `COMMAND_KEY_UNKNOWN`, `COMMAND_SIGNATURE_INVALID`, `COMMAND_BINDING_MISMATCH`, `COMMAND_UNKNOWN_TYPE`, `COMMAND_EXPIRED`, aucun `POST` ni trace au registre ; révocation → `COMMANDS_REFUSED CC.INSTALLATION_REVOKED status=403 purged=true` et `TELEMETRY_REFUSED`, cache purgé ; contrôles statiques ADR, impact, runbook, plan, risques et absence d'appel shell dans le CLI.
- Non-régression des suites touchées par la bibliothèque client : `runtime-client-e2e` **45/45**, `runtime-client-protection-e2e` **40/40**, `bootstrap-e2e` **38/38**, `observability-e2e` **91/91**, `agent-mtls-pki-e2e` **43/43** (backend jar L27 inchangé, aucun changement backend).
- Backend : `./mvnw -B test` — **255 tests, 0 échec, 0 erreur, 1 skip**, `BUILD SUCCESS` ; frontend non modifié.
- Documentation : `node tools/check-docs.mjs` vert ; OpenAPI inchangé (`0.27.0-draft`), YAML revalidé avec PyYAML (182 chemins).
- Voir aussi [`runbooks/RUNTIME-CLIENT.md`](../runbooks/RUNTIME-CLIENT.md), [`adr/CC-ADR-012-telemetrie-commandes-allowlistees.md`](CC-ADR-012-telemetrie-commandes-allowlistees.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
