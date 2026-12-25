# CC-ADR-027 — Intégration cliente du démarrage runtime : enrôlement lié, rotation de clé d'installation et client de référence (L17)

- **Statut** : Accepted (owner-delegated, 2026-12-25)
- **Contexte** : le lot L16 (CC-ADR-026) a livré le contrat serveur `GET /control/v1/installations/current/bootstrap` et la politique cliente obligatoire (`IDENTITY-AND-AUTHENTICITY-ADAPTERS.md` §7). Le chaînon manquant est l'intégration cliente réelle : lier le bundle à l'installation, gérer le cycle de vie de la clé d'installation et disposer d'un vérificateur exécutable avant de décliner le client dans chaque édition.
- **Décideur** : propriétaire (périmètre « suite logique puis implémentation nécessaire dans legacy et pro ») ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- Le dépôt d'édition `C:\Users\admin\Documents\authority-pro` a été inspecté : c'est un socle sans domaine licence/installation exploitable (ADR-0032 « licensing NOT IMPLEMENTED », base principale gelée en V1, aucun déploiement, gouvernance documentaire stricte). Le legacy AUTHORITY n'est pas un dépôt Git versionné.
- Conformément à la mission L17 (§4), la tranche est donc livrée **dans le Control Center** comme complément d'intégration cliente, sans inventer de fonctionnalité ERP ni modifier `authority-pro` ou le legacy dans ce lot. L'implémentation embarquée dans chaque édition (coffre OS de la clé privée, client runtime, écran d'enrôlement) reste une étape ultérieure dédiée par dépôt, guidée par le client de référence livré ici.
- Aucune migration Flyway : la chaîne reste **V1–V16** (pas de V17). Toutes les données existent déjà (`cc_installation.public_key`, `cc_operation`, `cc_audit_event`).

## Décisions

### D-L17-01 — Réponse d'enrôlement liée à l'édition et à l'environnement

- `POST /control/v1/installations/enroll` retourne désormais `{ installationId, instanceId, client: { id, name }, edition, environment }`. `edition` et `environment` proviennent de l'instance activée par l'enrôlement et permettent au client de construire la liaison locale exigée par §7 (étape 3) sans appel supplémentaire.
- La réponse ne contient toujours aucun secret (ni clé privée, ni jeton, ni secret de signature). Le jeton `CCENR-…` reste à usage unique : tout rejeu → `403 CC.ENROLLMENT_TOKEN_INVALID`.

### D-L17-02 — Empreinte de clé d'installation visible par l'opérateur

- `InstallationView` expose `keyFingerprint` = SHA-256 hex (minuscules) de la clé publique SPKI décodée (`Ed25519Keys.fingerprint`), en plus de `machineFingerprint`. La console **Instances** affiche `clé <fingerprint tronqué>…`.
- Cette empreinte est calculable côté client à partir de sa propre clé publique ; elle permet à l'opérateur de vérifier la clé enrôlée et de suivre une rotation sans exposer de matériel privé.

### D-L17-03 — Rotation de la clé d'installation par l'opérateur

- Nouvel endpoint : `POST /control/v1/operator/installations/{id}/rotate-key` (session opérateur + CSRF + `X-Step-Up-Code` + `Idempotency-Key` obligatoire), corps `{ publicKey (≤ 512), reason (8..500) }`, réponse `200 InstallationView`.
- Contrôles : `400 CC.IDEMPOTENCY_REQUIRED` sans clé d'idempotence ; `403 CC.STEP_UP_REQUIRED` sans code valide ; `404 CC.NOT_FOUND` installation inconnue ; `409 CC.CONFLICT` si l'installation n'est pas `ACTIVE`, si la clé publique est déjà la clé courante (même empreinte) ou si l'état change concurremment ; `400 CC.VALIDATION_FAILED` si la clé n'est pas une clé Ed25519 SPKI valide.
- Effet : mise à jour de `cc_installation.public_key` (installation `ACTIVE` uniquement), opération `INSTALLATION_KEY_ROTATE` (cible `INSTALLATION`, risque `L2`, motif, clé d'idempotence, référence `installation:<id>`) et audit `OPERATOR`/`INSTALLATION_KEY_ROTATED` avec `operationId`, `instanceId`, `keyFingerprint`, `previousKeyFingerprint`.
- Rejeu idempotent : même clé `Idempotency-Key` et même type d'opération → même `InstallationView`, aucun doublon d'opération ni d'audit ; clé déjà utilisée pour un autre type d'opération → `409 CC.CONFLICT`.
- Effet immédiat côté agent : toute requête signée par l'ancienne clé est refusée (`403 CC.SIGNATURE_INVALID`) ; le client utilise la nouvelle clé pour son prochain bootstrap et réécrit son cache après vérification complète. La rotation ne change ni l'`installationId`, ni la liaison instance/client/édition/environnement ; elle ne touche pas la clé de signature du Control Center.
- La console **Instances** ajoute l'action « Rotation clé » (clé publique SPKI + motif + code de step-up) et rafraîchit le détail (empreinte).

### D-L17-04 — Client runtime de référence exécutable

- `tools/gate6/runtime-client.mjs` formalise et exécute la politique §7, sans aucune dépendance et sans jamais écrire de secret :
  - `verifyBootstrap` : clé de confiance via `/keys/history` (`keyId` connu, `signing` corrélé à l'ancre, statut `ACTIVE|RETIRED` toléré pour les bundles émis avant rotation), format d'enveloppe v1 `ed25519`, signature Ed25519 sur JSON canonique, `bundleVersion=1`, `issuer=authority-control-center`, liaison `installationId/instanceId/customerId/edition/environment` (attendue et cohérente avec la réponse), fraîcheur `now ≤ offlineCacheUntil`, anti-rejeu `issuedAt` strictement croissant, cohérence état/document, signature des documents et égalité SHA-256 canonique avec `licenseDocumentHash`/`entitlementDocumentHash`, liaison interne des documents (client/édition pour la licence ; affectation/client/instance pour l'entitlement).
  - Codes de refus stables : `BUNDLE_MISSING`, `BUNDLE_FORMAT_INVALID`, `BUNDLE_KEY_UNKNOWN`, `BUNDLE_SIGNING_KEY_MISMATCH`, `BUNDLE_SIGNATURE_INVALID`, `BUNDLE_BINDING_MISMATCH`, `BUNDLE_TIMESTAMP_INVALID`, `BUNDLE_STALE`, `BUNDLE_REPLAYED`, `BUNDLE_DOCUMENT_INCONSISTENT`, `LICENSE_KEY_UNKNOWN`, `LICENSE_SIGNATURE_INVALID`, `LICENSE_HASH_MISMATCH`, `LICENSE_BINDING_MISMATCH`, `ENTITLEMENT_KEY_UNKNOWN`, `ENTITLEMENT_SIGNATURE_INVALID`, `ENTITLEMENT_HASH_MISMATCH`, `ENTITLEMENT_BINDING_MISMATCH`.
  - Cache local versionné (`cacheVersion=1`), écrit **atomiquement** (fichier temporaire + `rename`), comprenant `acceptedAt`, `expected`, `trustedKeys` (clés publiques uniquement), `lastIssuedAt`, réponse vérifiée ; aucune clé privée ni secret. Le `lastIssuedAt` persistant assure l'anti-rejeu entre redémarrages.
  - `refresh()` : requête signée `METHOD\npath\nversion\ntimestampMs\nsha256hex(rawBody)` ; en cas de refus `403 CC.INSTALLATION_REVOKED|CC.INSTALLATION_UNKNOWN|CC.INSTANCE_INACTIVE|CC.CUSTOMER_INACTIVE`, le cache est **purgé** ; une erreur réseau donne `NETWORK_ERROR` sans purge ; historique de clés indisponible → `KEY_HISTORY_UNAVAILABLE` (échec fermé, pas d'acceptation sans ancre).
  - `evaluateOffline(now)` : revérifie le cache (signatures, liaison, fraîcheur) puis applique la politique de droits : cache expiré → `CACHE_EXPIRED` ; licence absente → `LICENSE_REQUIRED` ; licence révoquée → `LICENSE_REVOKED` ; licence expirée au-delà de `graceDays` → `LICENSE_EXPIRED` ; dans la grâce → `licenseState=GRACE` et accès maintenu ; entitlement non `ACTIVE` → `ENTITLEMENT_INACTIVE` ; non encore effectif → `ENTITLEMENT_NOT_EFFECTIVE` ; expiré → `ENTITLEMENT_EXPIRED` ; sinon `usable=true` avec `licenseState`, `modules` et `limits`.
- L'identité machine reste distincte de l'identité utilisateur : OIDC Authorization Code + PKCE S256 et MFA TOTP (CC-ADR-024) ne sont ni remplacés ni contournés.

### D-L17-05 — Contrats, console et absence de migration

- OpenAPI passe en `0.17.0-draft` : `EnrollResponse` enrichi (`edition`, `environment`), `Installation` enrichi (`keyFingerprint`), nouvelle route `/operator/installations/{id}/rotate-key` et schéma `RotateInstallationKeyRequest`.
- `CONTRACTS-CONTROL-V1.md` (§2, §3.15, nouveau §3.16) et `IDENTITY-AND-AUTHENTICITY-ADAPTERS.md` §7 sont mis à jour (réponse d'enrôlement, rotation de clé, codes du client de référence).
- Aucune migration V17 ; Flyway reste V1–V16.

### D-L17-06 — Responsabilités et hors périmètre

- **Control Center (livré L17)** : réponse d'enrôlement liée, `keyFingerprint`, rotation de clé opérateur (API + console), client runtime de référence, contrats et preuves Gate 6.
- **Éditions AUTHORITY (étapes suivantes, `authority-pro` puis legacy)** : intégration du client dans le démarrage réel, protection OS/TPM de la clé privée, stockage sécurisé du jeton d'enrôlement, UX d'enrôlement et de refus, déclinaison des messages et de la politique de restriction.
- **Propriétaire / exploitation** : domaine/TLS, sauvegarde des clés de signature, coffre de secrets (R-12), clients OIDC réels, supervision externe, politique de conservation des audits.

## Conséquences

- Le contrat L16 devient directement consommable : le client peut lier le bundle dès l'enrôlement et un vérificateur exécutable fixe les comportements attendus (rejets, anti-rejeu, cache, hors ligne, purge) avant déclinaison dans les éditions.
- Une clé d'installation compromise peut être remplacée par l'opérateur avec traçabilité complète (step-up, motif, idempotence, audit) et effet immédiat côté agent ; l'empreinte de clé rend la rotation vérifiable dans la console.
- Risque résiduel : tant que les éditions n'embarquent pas le client et le coffre OS, la protection réelle de la clé privée et le démarrage automatique de bout en bout dans un produit restent à prouver dans leurs dépôts respectifs (R-26).

## Preuves (2026-12-25, bases jetables `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/runtime-client-e2e.mjs` : **45/45** sur `authority_cc_gate6_client` — migrations V1–V16 sans V17 ; enrôlement retournant `installationId/instanceId/client/edition/environment`, fingerprint SHA-256 SPKI dans la vue opérateur, rejeu de jeton refusé, aucune clé privée ; bootstrap initial accepté par le client de référence, cache atomique sans secret, fenêtres 15 min/24 h, hors ligne sans droit `LICENSE_REQUIRED` ; `issuedAt` strictement croissant, rejets `BUNDLE_SIGNATURE_INVALID`, `BUNDLE_KEY_UNKNOWN`, `BUNDLE_SIGNING_KEY_MISMATCH`, `BUNDLE_BINDING_MISMATCH`, `BUNDLE_STALE`, `BUNDLE_REPLAYED` ; licence et entitlement `ACTIVE` (signatures, hashs, modules `[core, portal]`, limite `users=100`), rejets `LICENSE_HASH_MISMATCH`, `LICENSE_SIGNATURE_INVALID`, `ENTITLEMENT_SIGNATURE_INVALID`, `LICENSE_KEY_UNKNOWN` ; `NETWORK_ERROR` sans purge ; échec fermé `CACHE_EXPIRED`, `LICENSE_EXPIRED`, `ENTITLEMENT_EXPIRED`, accès maintenu en `GRACE` ; rotation opérateur (`400 CC.IDEMPOTENCY_REQUIRED`, `400 CC.VALIDATION_FAILED`, `409 CC.CONFLICT`, `404 CC.NOT_FOUND`, `403 CC.STEP_UP_REQUIRED`, succès, audit `INSTALLATION_KEY_ROTATED`, opération `INSTALLATION_KEY_ROTATE` L2, rejeu idempotent sans doublon, ancienne clé `403 CC.SIGNATURE_INVALID`, nouvelle clé acceptée, révocation → `CC.INSTALLATION_REVOKED` et cache purgé, `NO_CACHE`, rotation d'une installation révoquée `409`, audit `INSTALLATION_REVOKED`, chaîne d'audit valide `--verify-audit`).
- Non-régression Gate 6 rejouée : `bootstrap-e2e.mjs` **38/38**, `e2e.mjs` **42/42**, `identity-e2e.mjs` **88/88**, `portal-e2e.mjs` **56/56**.
- Backend : `./mvnw -B test` — **179 tests**, 0 échec, 0 erreur, 1 skip (dont `Ed25519KeysTest.fingerprintIsStableSha256OfSpkiAndRejectsInvalidKey`).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.17.0-draft` validé avec PyYAML.
- Voir aussi [`GATE-6-VALIDATION.md`](../GATE-6-VALIDATION.md) et [`PLAN-LOTS.md`](../PLAN-LOTS.md).
