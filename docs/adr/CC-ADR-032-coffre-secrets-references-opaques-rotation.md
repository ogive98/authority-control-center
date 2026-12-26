# CC-ADR-032 — Coffre de secrets : références opaques, statut et rotation en ligne (L22)

- **Statut** : Accepted (owner-delegated, 2026-12-26)
- **Contexte** : les secrets de chiffrement (clé MFA, secret de challenge, clé maîtresse de signature) sont lus depuis des variables d'environnement et peuvent, en développement, être fournis en clair. Aucun statut opérateur ne montre leur provenance ou leur empreinte, aucune rotation en ligne n'existe sans redéploiement, et rien n'empêche une valeur littérale en production. Le registre des risques R-12 suit ce manque de coffre.
- **Décideur** : propriétaire (« go jusqua l29 siy'en a » du 2026-12-26) ; conception, implémentation et preuves owner-delegated sur bases jetables.

## Contexte et choix de périmètre

- La tranche est livrée dans le Control Center (backend, console, contrat, preuves Gate 6, runbook), sans modifier `authority-pro` ni le legacy.
- **Aucune migration** : la chaîne Flyway reste à **V1–V19**. Le coffre s'appuie sur les références d'environnement, des fichiers et la table `cc_operation` existante pour l'idempotence.
- **Pas de secret manager externe intégré** : le coffre résout des références opaques `file:`/`env:` et écrit atomiquement les fichiers tournés ; le stockage WORM/HSM et la gestion des sauvegardes restent à la charge du propriétaire.

## Décisions

### D-L22-01 — Références de secrets opaques

- `SecretReference` résout chaque secret configuré :
  - `file:<chemin>` : contenu du fichier lu en UTF-8 et **trim** ; fichier absent, illisible ou vide → erreur de configuration ; seul fournisseur **inscriptible**.
  - `env:<VARIABLE>` : valeur de la variable d'environnement **trim** ; variable absente ou vide → erreur de configuration ; lecture seule.
  - toute autre valeur : **littérale** (développement), lecture seule et non opaque.
- `opaque()` est vrai pour `file:` et `env:` ; `writable()` est vrai uniquement pour `file:`.
- `fingerprint()` = SHA-256 hexadécimal de la **valeur résolue**, tronqué à 16 caractères ; jamais la valeur ni le chemin. Un fichier renommé conserve la même empreinte.
- Configuration couverte : `CC_MFA_ENCRYPTION_KEY`, `CC_MFA_ENCRYPTION_KEY_PREVIOUS`, `CC_MFA_CHALLENGE_SECRET`, `CC_SIGNING_MASTER_KEY`, `CC_SIGNING_MASTER_KEY_PREVIOUS`. Les clés précédentes restent acceptées pour déchiffrer les données existantes.

### D-L22-02 — Garde-fou de production sur les références opaques

- `cc.secret-vault.require-opaque` / `CC_SECRET_REQUIRE_OPAQUE` (défaut `false`) : lorsque l'option est active en production (`ProductionSafety`), chaque secret requis (`CC_MFA_ENCRYPTION_KEY`, `CC_MFA_CHALLENGE_SECRET`, `CC_SIGNING_MASTER_KEY`) ainsi que `CC_MFA_ENCRYPTION_KEY_PREVIOUS` lorsqu'elle est renseignée doivent être des références `file:` ou `env:` ; une valeur littérale ou une référence illisible ajoute une violation au contrôle de démarrage.
- La comparaison de distinctité des clés se fait sur les **valeurs résolues** (et non sur les chaînes de référence) pour empêcher deux références de pointer vers le même secret.
- Le comportement historique (littéraux tolérés quand l'option est désactivée) est conservé pour le développement et les tests existants.

### D-L22-03 — Statut du coffre en lecture seule (ADMIN)

- `GET /control/v1/operator/secret-vault/status` (session opérateur, rôle **ADMIN**) → `{ generatedAt, requireOpaque, secrets[]{ name, provider, opaque, present, writable, fingerprint?, previousConfigured } }`.
- Secrets exposés dans l'ordre : `mfa-encryption-key`, `mfa-challenge-secret`, `signing-master-key`. `provider` ∈ `FILE|ENV|LITERAL` ; `present` faux si la référence est illisible ; `fingerprint` absent/null si non présent ; `previousConfigured` indique la présence d'une clé précédente pour MFA et signature.
- Aucune valeur, aucun chemin, aucune variable d'environnement n'est renvoyé. Lecture seule, **aucune écriture d'audit**.

### D-L22-04 — Rotation en ligne ADMIN, audité et idempotente

- `POST /control/v1/operator/secret-vault/secrets/{name}/rotate` (session opérateur, rôle **ADMIN**, CSRF, `X-Step-Up-Code`, `Idempotency-Key` obligatoires, corps `{ reason }` de 8 à 500 caractères).
- Garde-fous : anonyme `401 CC.SESSION_REQUIRED` ; non ADMIN `403 CC.FORBIDDEN` ; `Idempotency-Key` absent `400 CC.IDEMPOTENCY_REQUIRED` ; step-up invalide `403 CC.STEP_UP_REQUIRED` ; motif invalide `400 CC.VALIDATION_FAILED` ; secret inconnu `404 CC.NOT_FOUND` ; fournisseur non inscriptible (littéral, `env:`) `409 CC.SECRET_PROVIDER_READONLY`.
- Le flux génère 32 octets aléatoires (Base64), réécrit **atomiquement** le fichier référencé (fichier temporaire dans le même répertoire, permissions POSIX `rw-------` en meilleur effort, `ATOMIC_MOVE` avec repli `REPLACE_EXISTING`). Les anciens octets sont conservés en mémoire et **restaurés** si une étape applicative aval échoue ; l'opération et l'audit sont enregistrés dans la même transaction, annulée avec restauration du fichier en cas d'exception aval.
- **Effet par secret** :
  - `mfa-encryption-key` : `MfaSecretRotationService.rotateToNewKey` rechiffre tous les secrets TOTP opérateur avec la nouvelle clé puis bascule le trousseau en mémoire (`MfaCrypto.rotate`) ; l'ancienne clé reste acceptée en déchiffrement jusqu'au rechiffrement complet.
  - `mfa-challenge-secret` : `ChallengeTokenService.rotate` remplace la clé immédiatement ; tout jeton de challenge en cours devient invalide (`401 CC.MFA_CHALLENGE_INVALID`).
  - `signing-master-key` : `SigningKeyService.reencryptWithNewMasterKey` rechiffre toutes les clés privées de signature stockées, puis bascule le trousseau (`SigningKeyCrypto.rotate`) ; les clés publiques publiées et `keyId` restent inchangés.
- **Traçabilité** : opération **L2 simple contrôle** `SECRET_ROTATE`, `targetType=SECRET`, `targetId=<name>`, `resultReference = "secret-rotation:<name>:<beforeFingerprint>:<afterFingerprint>"` ; audit `OPERATOR SECRET_ROTATED` (`targetType=SECRET`, métadonnées `secret`, `provider=FILE`, `fingerprintBefore`, `fingerprintAfter`, `operationId`) sans aucune valeur.
- **Rejeu idempotent** : même `Idempotency-Key` pour la même opération et le même secret → même vue de rotation avec `replayed=true`, sans nouvelle écriture ni nouvel audit ; clé utilisée pour une autre opération ou un autre secret → `409 CC.CONFLICT`.

### D-L22-05 — Console opérateur

- Page **Opérateurs** : carte « Coffre de secrets et rotation » — politique `requireOpaque`, tableau des secrets (nom, fournisseur, opaque, présence, rotation fichier, empreinte, clé précédente configurée), formulaire ADMIN de rotation (choix parmi les secrets `writable`, motif ≥ 8 caractères, code TOTP à 6 chiffres, clé d'idempotence générée). Les secrets non inscriptibles restent visibles en lecture seule.

### D-L22-06 — Contrats, documentations et responsabilités

- OpenAPI passe en `0.22.0-draft` : routes `/operator/secret-vault/status` (GET), `/operator/secret-vault/secrets/{name}/rotate` (POST), schémas `SecretVaultStatus`, `SecretVaultSecretView`, `SecretRotationView`, `SecretRotateRequest`.
- `CONTRACTS-CONTROL-V1.md` (nouveau §3.21), blueprint architecture/modèle de données/menaces (`T-42`), registre des risques (`R-12`), plan des lots, Gate 6 et runbook `docs/runbooks/SECRET-VAULT.md`.
- **Hors périmètre / propriétaire** : coffre externe WORM/HSM (Vault/KMS), protection OS des fichiers de secrets, sauvegarde/restauration des fichiers de secrets et de `CC_MFA_ENCRYPTION_KEY_PREVIOUS`/`CC_SIGNING_MASTER_KEY_PREVIOUS`, rotation planifiée automatique, séparation de clés par édition.

## Conséquences

- Les secrets peuvent être fournis par références opaques sans être exposés dans la configuration, les logs, les réponses ou l'audit ; un garde-fou de production refuse les valeurs littérales lorsqu'il est activé.
- Les trois secrets critiques se tournent à chaud depuis la console ou l'API, avec step-up, idempotence, audit par empreintes et restauration du fichier en cas d'échec.
- Les données chiffrées existantes (TOTP, clés privées) restent lisibles pendant la bascule ; les jetons de challenge sont immédiatement invalidés par leur rotation.
- La chaîne Flyway reste à V1–V19 ; les suites Gate 6 existantes restent alignées.

## Preuves (2026-12-26, bases jetables `cc-gate6-pg`, port 5441)

- Nouvelle suite `tools/gate6/secret-vault-e2e.mjs` : **58/58** sur `authority_cc_gate6_secrets` — démarrage avec références `file:` (migrations V1–V19, aucun V20) ; garde-fous statut/rotation (`401`/`403`/`400 CC.IDEMPOTENCY_REQUIRED`/`403 CC.STEP_UP_REQUIRED`/`400 CC.VALIDATION_FAILED`/`404 CC.NOT_FOUND`) ; statut ADMIN sans valeur/chemin et sans audit ; rotation MFA (fichier Base64 32 octets, empreinte, audit `SECRET_ROTATED` sans secret, ligne `cc_operation`, anciennes sessions et nouvelles connexions) ; rotation challenge (jeton MFA en cours rejeté `CC.MFA_CHALLENGE_INVALID`, nouveau jeton valide) ; rotation clé maîtresse de signature (clés publiques historique et licence inchangées, chiffrés modifiés sans clair, ancre scellée signée par la clé inchangée) ; rejeu idempotent et conflit `409 CC.CONFLICT` ; garde-fou production `CC_SECRET_REQUIRE_OPAQUE=true` refusant les littéraux et acceptant les références `file:` ; fournisseurs `env:`/littéraux en lecture seule `409 CC.SECRET_PROVIDER_READONLY` sans mutation de fichier ni audit ; redémarrage avec les mêmes références (empreintes et signature inchangées) ; exactement 3 rotations auditées sans secret ; `--verify-audit` `AUDIT_CHAIN_OK` ; aucun secret dans les sorties backend.
- Backend : `./mvnw -B test` — **221 tests**, 0 échec, 0 erreur, 1 skip (dont `SecretReferenceTest`, rotations en mémoire `MfaCryptoTest`/`SigningKeyCryptoTest`/`ChallengeTokenServiceTest`).
- Frontend : `npm run build` vert ; documentation : `node tools/check-docs.mjs` vert ; OpenAPI `0.22.0-draft` validé avec PyYAML.
- `e2e` 42/42, `identity-e2e` 88/88, `approvals-e2e` 166/166, `key-rotation-report-e2e` 42/42, `fleet-diagnostics-e2e` 47/47, `bootstrap-e2e` 38/38, `runtime-client-e2e` 45/45, `observability-e2e` 91/91, `support-e2e` 98/98, `slo-e2e` 46/46, `marketplace-e2e` 66/66, `oidc-e2e` 67/67, `portal-e2e` 56/56, `retention-audit-export-e2e` 46/46
- Voir aussi [`PLAN-LOTS.md`](../PLAN-LOTS.md) et [`runbooks/SECRET-VAULT.md`](../runbooks/SECRET-VAULT.md).
