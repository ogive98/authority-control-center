# REVUE DE SÉCURITÉ — Gate 6 (lot L10)

- **Date** : 2026-12-19
- **Portée** : backend Spring Boot, frontal Angular + nginx, pile Docker Compose, base PostgreSQL du Control Center, chaîne d'audit, secrets et sauvegardes.
- **Méthode** : revue du code et de la configuration du dépôt, tests de bout en bout négatifs et positifs sur une base jetable (`tools/gate6/e2e.mjs`, 42 contrôles), balayage de secrets avec gitleaks. Aucune installation ni exécution sur la production.
- **Décisions** : [CC-ADR-016](../adr/CC-ADR-016-durcissement-gate-6.md).

## 1. Synthèse

| ID | Sévérité | Constat | État |
|---|---|---|---|
| F-01 | Élevée | Clé privée de signature Ed25519 stockée en clair dans `cc_signing_key`, donc présente en clair dans toute sauvegarde. | Corrigé (V8, AES-256-GCM, clé maîtresse `CC_SIGNING_MASTER_KEY`) |
| F-02 | Élevée | L'application se connectait à PostgreSQL avec le superutilisateur du conteneur Compose. | Corrigé (`tools/db/roles.sql`, `cc_app` / `cc_migrator`, garde-fou) |
| F-03 | Élevée | Aucune sauvegarde, restauration ni retour arrière n'avaient été testés. | Corrigé (scripts `tools/backup`, exercice de restauration et de retour arrière) |
| F-04 | Moyenne | L'audit chaîné n'était protégé contre `UPDATE` / `DELETE` que par la non-utilisation de ces ordres par l'application. | Corrigé (privilèges : ajout seul pour `cc_app`) |
| F-05 | Moyenne | Aucune politique de sécurité de contenu ; en-têtes de sécurité absents ou minimaux. | Corrigé (CSP identique applicatif et nginx, `Referrer-Policy`, `Permissions-Policy`, HSTS) |
| F-06 | Moyenne | Derrière le proxy, l'adresse IP enregistrée était celle du proxy : la limitation par e-mail devenait la seule défense. | Corrigé (`CC_FORWARD_HEADERS_STRATEGY=native`, nginx transmet les en-têtes) |
| F-07 | Moyenne | Aucun contrôle automatique n'empêchait de démarrer en production avec un cookie non sécurisé, un superutilisateur ou des valeurs par défaut. | Corrigé (`ProductionSafety`) |
| F-08 | Moyenne | Le coût de hachage BCrypt des connexions anonymes n'était borné que par e-mail. | Corrigé (limitation par IP avant tout hachage) |
| F-09 | Moyenne | La charge n'avait jamais été mesurée. | Corrigé (`tools/gate6/load.mjs`, rapport de charge) |
| F-10 | Moyenne | Aucune voie de révocation ou de réinitialisation d'un opérateur compromis (mot de passe, secret TOTP, sessions autres que la sienne). | Corrigé — lot identité L10.1 (CC-ADR-017, V9) : administration des opérateurs, changement de mot de passe obligatoire, rotation Ed25519 et `CC_MFA_ENCRYPTION_KEY` ; `tools/gate6/identity-e2e.mjs` 88/88 |
| F-11 | Faible | Le jeton de défi MFA est réutilisable pendant sa durée de vie de 5 minutes. | Accepté (voir §3) |
| F-12 | Faible | Clés dans l'environnement, sans coffre à secrets. | Accepté et tracé (R-12) |

## 2. Détail des constats

### F-01 — Clé privée de signature en clair

- **Origine** : `cc_signing_key.private_key_pkcs8` (V1) conservait la clé privée en texte clair ; cette colonne était incluse dans chaque export de base.
- **Risque** : la copie d'une sauvegarde, ou un accès en lecture à la base, suffisait à signer des licences et entitlements arbitraires.
- **Correctif** : migration V8 (expand) ; `SigningKeyCrypto` (AES-256-GCM, aléa de 12 octets par écriture, préfixe de version `v1:`) ; au démarrage, chiffrement des clés en clair et mise à `NULL` du texte clair, rechiffrement après rotation de la clé maîtresse ; échec immédiat si `CC_SIGNING_MASTER_KEY` est absente ou mal formée.
- **Preuve** : `e2e.mjs` — aucune clé en clair et une clé `v1:` en base ; signature Ed25519 d'une licence vérifiée avec la clé publique publiée ; après rotation de la clé maîtresse, la valeur chiffrée change et le document de licence reste identique.

### F-02 — Connexion applicative en superutilisateur

- **Origine** : `docker-compose.yml` utilisait `POSTGRES_USER=cc` à la fois comme administrateur du conteneur et comme compte applicatif.
- **Risque** : une injection SQL dans l'application donnait le contrôle complet du serveur PostgreSQL, y compris la réécriture de l'audit.
- **Correctif** : `tools/db/roles.sql` ; Flyway exécuté par `cc_migrator` ; la pile locale applique les rôles au premier démarrage du volume (`tools/db/compose-init.sh`).
- **Preuve** : `e2e.mjs` et `MigrationQualificationTest` — refus SQLSTATE `42501` pour `UPDATE`, `DELETE`, `TRUNCATE` et `ALTER TABLE` sur l'audit par `cc_app` ; `SELECT` et `INSERT` autorisés ; tables possédées par `cc_migrator`.

### F-03 — Sauvegarde et restauration non prouvées

- **Correctif** : `tools/backup/cc-backup.sh` et `cc-restore.sh` ; runbook [`BACKUP-RESTORE.md`](../runbooks/BACKUP-RESTORE.md).
- **Preuve** : [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md) — archive chiffrée sans donnée en clair, empreinte vérifiée, refus d'une archive altérée, tête d'audit ancrée, restauration et retour arrière validés.

### F-04 — Protection de l'audit

- **Correctif** : `REVOKE UPDATE, DELETE, TRUNCATE ON cc_audit_event` pour `cc_app`. Le rôle propriétaire, ou un superutilisateur, reste capable de modifier l'audit : la chaîne de hachage rend toute modification détectable par `--verify-audit`, qui doit être exécuté après restauration et lors des contrôles périodiques.
- **Résidu** : pas de stockage WORM ; l'intégrité est détectable, pas empêchée — accepté (voir « risques acceptés / différés » du registre des risques).

### F-05 — En-têtes de sécurité

- **Correctif** : CSP stricte (aucune ressource externe, scripts et connexions limités à l'origine, `frame-ancestors 'none'`, `base-uri 'none'`), `style-src 'unsafe-inline'` nécessaire aux styles injectés par Angular ; `Referrer-Policy: no-referrer` ; `Permissions-Policy` sans caméra, micro ni géolocalisation ; nginx : `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, HSTS.
- **Preuve** : `e2e.mjs` — en-têtes vérifiés sur la réponse de santé.

### F-06 — Adresse IP réelle

- **Correctif** : `server.forward-headers-strategy: native` (valve Tomcat) et transmission de `X-Forwarded-Proto` par nginx. À laisser à `none` en accès direct, sinon un client pourrait forgeur son adresse.
- **Preuve** : `e2e.mjs` — session enregistrée avec l'adresse transmise par le proxy.

### F-07 — Garde-fou de production

- **Correctif** : `ProductionSafety`, exécuté avant toute autre action au démarrage dès que `CC_ENV=production`.
- **Preuve** : `e2e.mjs` — refus d'un cookie non sécurisé, refus d'un superutilisateur, démarrage accepté avec une configuration saine.

### F-08 — Limitation par IP

- **Correctif** : `AuthRequestThrottleFilter` (10 requêtes / 60 s / IP par défaut, mémoire du processus, avertissement dans le journal). La limitation par e-mail est conservée.
- **Preuve** : `e2e.mjs` — 429 avec `Retry-After` et code `CC.RATE_LIMITED`.

### F-09 — Charge

- Voir [`LOAD-TEST.md`](LOAD-TEST.md).

### F-10 — Révocation d'un opérateur

- **Constat** : aucun point d'API ne permettait de désactiver un opérateur, de réinitialiser son mot de passe ou son secret TOTP, ou de révoquer ses autres sessions ; la seule défense était la révocation des installations, licences et entitlements et l'expiration des sessions (15 minutes).
- **Correctif** (lot identité L10.1, [CC-ADR-017](../adr/CC-ADR-017-identite-revocation-rotation.md), migration V9) : administration des opérateurs par le rôle `ADMIN` (création, désactivation/réactivation, réinitialisation mot de passe / TOTP, révocation des sessions) avec step-up, motif, idempotence et audit ; changement de mot de passe par l'opérateur avec drapeau `mustChangePassword` bloquant (`403 CC.PASSWORD_CHANGE_REQUIRED`) ; rotation de la paire Ed25519 de signature avec historique public `/keys/history` ; rotation de `CC_MFA_ENCRYPTION_KEY` (clé précédente, rechiffrement au démarrage).
- **Preuve** : `tools/gate6/identity-e2e.mjs` — 88 contrôles sur 88 sur base jetable ; `tools/gate6/e2e.mjs` rejoué — 42 sur 42. CI distante verte le 2026-12-22 (run `51070967676`).

## 3. Points acceptés

- **Jeton de défi MFA réutilisable (F-11)** : après le mot de passe, un jeton de défi peut être présenté plusieurs fois dans les 5 minutes qui suivent, avec un code erroné à chaque fois. Le nombre de codes acceptés est borné par la fenêtre TOTP (±1 pas, soit 3 codes) et les échecs MFA sont limités à 5 par e-mail / 15 minutes. Un jeton à usage unique n'apporterait qu'un gain marginal.
- **Clés dans l'environnement (F-12)** : sans coffre disponible, les clés sont fournies par l'environnement du service ; le fichier `.env` est ignoré par Git, les journaux n'affichent aucune valeur secrète, et les trois clés doivent être distinctes (contrôlé en production).
- **Ordre total de l'audit** : le verrou adviser de la chaîne sérialise les écritures auditées. C'est une propriété voulue (intégrité), qui se traduit par une file d'attente en cas de saturation.

## 4. Balayage de secrets

- Outil : gitleaks (image Docker), rapports expurgés. Historique Git (6 commits) : 2 détections, toutes deux faux positifs (une valeur d'exemple de `.env.example` et le vecteur d'essai RFC 6238 d'un test). Arborescence : 20 détections, toutes dans des fichiers non suivis (`.env`, `archive/`) ou dans les deux mêmes faux positifs ; aucun fichier `.env` ni `archive/` n'est suivi par Git.
- Limite : balayage par motifs ; les secrets réels présents sur le poste (fichiers `.env` locaux) n'ont été ni affichés ni copiés.

## 5. Vérification distante

- La CI GitHub Actions est **verte le 2026-12-22** : run `51070967676` (commit `231ff41`), 6/6 jobs (`documentation`, `frontend`, `security`, `backend`, `migrations`, `images`), preuve `gh run view` ; les échecs antérieurs liés à la facturation du compte puis les quatre causes du premier passage (run `51058790343`) sont corrigés et consignés dans [`REMEDIATION-2026-12-22.md`](REMEDIATION-2026-12-22.md) §6. Les preuves fonctionnelles du lot restent les suites locales sur base jetable.
