# CC-ADR-035 — Protection OS/TPM de la clé d'installation et client runtime embarqué (L25)

- **Statut** : Accepted (owner-delegated, 2026-12-28)
- **Contexte** : L17 a livré un client runtime de référence sans stockage de clé privée et a laissé ouverts deux points de R-26 : la protection OS/TPM de la clé d'installation et l'intégration embarquée dans `authority-pro` et le legacy. L25 outille la référence côté Control Center, fixe la politique opposable et présente un ADR d'impact séparé pour les dépôts clients, sans les modifier.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur base jetable.

## Contexte et choix de périmètre

- La tranche est livrée **dans le Control Center** : politique serveur, console, client de référence, runbook, preuves Gate 6 et ADR d'impact documentaire. Aucun fichier de `authority-pro` ni du legacy n'est créé ou modifié.
- **Aucune migration** : la chaîne Flyway reste à **V1–V19** (L26 la porte ensuite à V1–V20 via `cc_agent_certificate`, CC-ADR-036). La protection de clé est locale au poste ; le Control Center n'a besoin ni de stocker ni de recevoir de matériel privé.
- **Pas de repli logiciel** : une édition qui ne peut pas utiliser un coffre OS/TPM doit refuser le démarrage, jamais écrire la clé privée en clair.
- Les adaptateurs natifs macOS Keychain et TPM2 restent à implémenter dans chaque édition ; la politique les accepte, mais le client de référence échoue fermé avec un code explicite plutôt que de simuler leur présence.

## Décisions

### D-L25-01 — Politique serveur `OS_KEYSTORE_OR_TPM`

- `RuntimeClientPolicyService` expose une politique immuable version 1 :
  - `keyAlgorithm=ed25519` ;
  - `keyProtection.requirement=OS_KEYSTORE_OR_TPM` ;
  - fournisseurs acceptés `WINDOWS_DPAPI`, `MACOS_KEYCHAIN`, `LINUX_SECRET_SERVICE`, `TPM2` ;
  - `softwareFallbackAllowed=false` ;
  - cache version 1, atomique, fichiers `0600`, répertoire `0700`, aucun secret en clair ;
  - enrôlement : jeton à usage unique, empreinte machine exigée, clé publique seule transmise, jeton par environnement ou fichier.
- La politique est renvoyée dans la réponse d'enrôlement (`clientPolicy`) et par `GET /control/v1/operator/runtime-client/policy` (session opérateur, `OperatorGuard.requireRead`, lecture seule, aucune écriture d'audit). La console **Instances** affiche cette politique.

### D-L25-02 — Coffre OS/TPM du client de référence

- `tools/runtime-client/key-store.mjs` :
  - **Windows** : DPAPI portée `CurrentUser` via PowerShell. Le PEM et le ciphertext sont transmis par **stdin**, jamais par la ligne de commande ni par un fichier en clair. Le blob DPAPI est écrit atomiquement en `0600` ; il ne contient pas de PEM.
  - **Linux** : Secret Service via `secret-tool` (secret par stdin, lookup stdout), sans fichier de clé.
  - **macOS / TPM2** : refus explicite `KEYCHAIN_NATIVE_ADAPTER_REQUIRED` / `TPM_ADAPTER_REQUIRED` ; l'édition doit fournir un adaptateur natif. DPAPI peut être lié au TPM par la politique OS, sans que le client de référence ne prétende sceller directement dans le TPM.
  - Détection : `powershell.exe` sous Windows, `secret-tool` sous Linux ; absence de coffre → `KEY_PROTECTION_UNAVAILABLE`.
- Aucun code de repli vers un fichier PEM, un `.pem`, un `.key` ou une variable d'environnement contenant la clé privée.

### D-L25-03 — Client outillé et UX d'enrôlement

- `tools/runtime-client/cc-runtime-client.mjs` expose `enroll`, `pull`, `status` et `fingerprint` :
  - jeton lu dans `CC_ENROLLMENT_TOKEN` (défaut) ou `--token-file`, jamais dans l'état, le cache ou la sortie ;
  - enrôlement : génération Ed25519 locale, protection de la clé avant l'appel, POST `/control/v1/installations/enroll`, vérification de la politique, refus si un matériel privé apparaît dans la réponse, écriture atomique de `client-state.json` ;
  - état : `installationId`, `instanceId`, client, édition, environnement, clé publique, empreinte SHA-256 SPKI, descripteur de coffre, liaison attendue, chemin de cache ; aucune clé privée ;
  - `pull` : déprotection de clé, requête signée, vérification du bundle, cache atomique, évaluation hors ligne ; refus de révocation → purge du cache ;
  - `status` : lecture du cache et évaluation hors ligne sans clé privée ;
  - codes d'échec stables : `CLI_USAGE`, `TOKEN_MISSING`, `TOKEN_UNREADABLE`, `STATE_EXISTS`, `STATE_MISSING`, `STATE_INVALID`, `KEY_PROTECTION_UNAVAILABLE`, `KEY_PROTECTION_NOT_ACCEPTED`, `KEY_PROTECT_FAILED`, `KEY_BLOB_MISSING`, `KEY_UNPROTECT_FAILED`, `ENROLLMENT_REJECTED`, `NETWORK_ERROR`, `POLICY_INVALID`, `PRIVATE_KEY_LEAK`, `UNEXPECTED`.
- L'UX ne déduit jamais la protection de la seule plateforme : elle vérifie la politique serveur et échoue si le fournisseur n'est pas accepté. Un état existant n'est pas écrasé silencieusement.

### D-L25-04 — Cache et état atomiques

- `tools/runtime-client/atomic-store.mjs` écrit les fichiers via temporaire même répertoire, `fsync`, renommage atomique, mode `0600`, répertoire `0700` (best effort sous Windows où l'ACL OS fait foi).
- Le cache L17 conserve ses garanties : clés publiques uniquement, `lastIssuedAt` persistant, aucune clé privée, purge sur refus de révocation, échec fermé après `offlineCacheUntil`.
- Le client de référence ne stocke ni jeton d'enrôlement ni secret de signature ; le coffre OS ne contient que la clé privée d'installation.

### D-L25-05 — ADR d'impact séparé, non appliqué

- `docs/blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md` présente les changements attendus dans `authority-pro` puis le legacy : coffre natif, UX d'enrôlement, ordre de démarrage, cache, refus et support.
- Ce document est **une proposition** : aucun fichier de `authority-pro` ou du legacy n'est modifié, aucune migration client, aucun endpoint client, aucun ADR dans ces dépôts. Le propriétaire de chaque socle doit ouvrir son propre ADR.
- Le Control Center ne prend aucun accès à la base, aux API internes ou aux données métier des éditions.

### D-L25-06 — Contrats, console et documentation

- OpenAPI passe en `0.25.0-draft` : `EnrollResponse.clientPolicy`, route `GET /operator/runtime-client/policy`, schémas `RuntimeClientPolicy`, `KeyProtectionPolicy`, `RuntimeCachePolicy`, `RuntimeEnrollmentPolicy`.
- `CONTRACTS-CONTROL-V1.md` §3.24, `IDENTITY-AND-AUTHENTICITY-ADAPTERS.md` §7, blueprint architecture/modèle de données/menaces (`T-45`), registre des risques (`R-26`), plan des lots, Gate 6, runbook `docs/runbooks/RUNTIME-CLIENT.md` et `.env.example`.
- Aucune migration ; la chaîne reste V1–V19 (portée à V1–V20 par le lot suivant, CC-ADR-036).

## Conséquences

- Le coffre OS/TPM n'est plus une intention : le client de référence protège réellement la clé sous Windows (DPAPI) et sous Linux (Secret Service), refuse les plateformes sans adaptateur et ne dégrade jamais vers un fichier clair.
- L'enrôlement devient une UX outillée et vérifiable : jeton hors ligne de commande, état privé, empreinte vérifiable par l'opérateur, cache atomique et purge sur révocation.
- R-26 reste partiellement ouvert : l'intégration native dans `authority-pro` et le legacy, les adaptateurs macOS/TPM2 et les preuves dans leurs dépôts respectifs restent à livrer ; le coffre de secrets relève de R-12.

## Preuves (2026-12-28, base jetable `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/runtime-client-protection-e2e.mjs` : **40/40** (exit 0, base `authority_cc_gate6_client_protection`) — migrations V1–V19 sans V20 ; politique anonyme 401 et opérateur en lecture seule sans audit ; enrôlement outillé avec clé DPAPI non PEM, état atomique sans secret, empreinte identique côté opérateur ; rejeu d'état refusé ; jeton invalide sans état ni clé ; statut sans cache, tirage accepté avec `LICENSE_REQUIRED`, cache atomique sans secret ; blob absent/altéré → échec fermé ; révocation → `CC.INSTALLATION_REVOKED` et cache purgé ; `clientPolicy` dans la réponse d'enrôlement ; chemins non-Windows exercés sans coffre réel (détection Secret Service, remise de la clé par stdin, aller-retour, compte inconnu en échec fermé, Keychain/TPM2 refusés) ; ADR/impact/runbook et console vérifiés.
- Backend : `./mvnw -B test` — **233 tests**, 0 échec, 0 erreur, 1 skip (`RuntimeClientPolicyServiceTest`).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.25.0-draft` validé avec PyYAML.
- Non-régression Gate 6 (2026-12-28) : `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46, `audit-anchor-e2e` 55/55, `secret-vault-e2e` 58/58, `backup-pra-e2e` 60/60, `external-supervision-e2e` 60/60 ; `restore-rollback-test` 20/20 (RTO 20 550 ms) ; voir [`GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md).
- Voir aussi [`ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md`](../blueprint/ADR-IMPACT-CLIENT-RUNTIME-PROPOSITION.md), [`runbooks/RUNTIME-CLIENT.md`](../runbooks/RUNTIME-CLIENT.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
