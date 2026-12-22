# CC-ADR-017 — Identité : révocation, réinitialisation et rotation (dette R-21, suite de F-10)

- **Statut** : Accepted (2026-12-22)
- **Portée** : lot L10.1 — clôture de la dette R-21 : administration des opérateurs par un administrateur (création, désactivation/réactivation, réinitialisation mot de passe / TOTP, révocation des sessions), changement de mot de passe par l'opérateur avec drapeau de changement obligatoire, rotation de la paire de clés Ed25519 de signature avec historique public, rotation de `CC_MFA_ENCRYPTION_KEY` avec rechiffrement au démarrage des secrets TOTP.
- **Traçabilité** : suite de [CC-ADR-016](CC-ADR-016-durcissement-gate-6.md) (constat F-10, risque R-21). Le propriétaire a demandé le 2026-12-21 d'enchaîner les quatre suites — acceptation Gate 6, lot identité R-21, L9.2 Marketplace, L9.3 Support — sans intervention de sa part ; les choix de conception ci-dessous sont **owner-delegated** (consignés comme `design-only`, datés 2026-12-22, aucune acceptation ADR distincte revendiquée).
- **Contexte** : la revue de sécurité Gate 6 a laissé F-10 ouvert : aucun moyen de désactiver un opérateur compromis, de réinitialiser son mot de passe ou son secret TOTP, de révoquer ses sessions, ni de renouveler la paire Ed25519 de signature ou la clé de chiffrement MFA. Ce lot ferme ces écarts par une migration additive `V9__identity_revocation_rotation.sql` (les migrations V1–V8 restent inchangées) et des ajouts de contrat `/control/v1` (v0.8.0-draft).

## Décisions

### D-L10.1-01 — Migration V9 additive

- `cc_operator` : `disabled_at`, `disabled_reason`, `password_changed_at`, `must_change_password BOOLEAN NOT NULL DEFAULT FALSE` (défaut sûr pour les lignes existantes).
- `cc_signing_key` : `retired_at`, `retired_reason` (une clé retirée reste conservée pour l'historique public ; jamais supprimée).
- Aucune contrainte ne limite le nombre de clés retirées ; l'unicité d'une seule clé `ACTIVE` reste portée par l'existant.

### D-L10.1-02 — Changement de mot de passe obligatoire

- Un opérateur créé ou dont le mot de passe est réinitialisé reçoit `mustChangePassword = true`. Le drapeau est renvoyé dans `OperatorView` (`/me`, session, récupération).
- `OperatorGuard` refuse `403 CC.PASSWORD_CHANGE_REQUIRED` sur toute route opérateur dès que le drapeau est actif, sauf `GET /operator/me`, `POST /operator/auth/password` et `POST /operator/auth/logout`. Le principal est rechargé à chaque requête : la levée du drapeau par le changement de mot de passe s'applique immédiatement à la session en cours.
- `POST /control/v1/operator/auth/password` (`currentPassword`, `newPassword`, CSRF obligatoire) : mot de passe actuel faux → `401 CC.INVALID_CREDENTIALS` (audit `OPERATOR_PASSWORD_CHANGE_FAILED`) ; nouveau mot de passe hors 12..200 caractères ou identique à l'actuel → `400 CC.VALIDATION_FAILED` ; succès → `204`, `must_change_password` remis à faux, `password_changed_at` mis à jour, **les autres sessions** de l'opérateur sont révoquées, la session courante est conservée (choix : l'opérateur qui vient de saisir son nouveau mot de passe n'a pas à se reconnecter) ; audit `OPERATOR_PASSWORD_CHANGED`.
- Console Angular : `authGuard` redirige vers `/change-password` tant que le drapeau est actif ; après connexion MFA/récupération, redirection vers `/change-password` si nécessaire ; bandeau dans la coque et lien permanent « Changer le mot de passe ».

### D-L10.1-03 — Administration des opérateurs (rôle ADMIN)

- Toutes les routes `/control/v1/operator/operators/**` exigent le rôle `ADMIN` (`403 CC.FORBIDDEN` sinon). Chaque mutation suit le modèle d'opération administrative : CSRF → `Idempotency-Key` (`400 CC.IDEMPOTENCY_REQUIRED`) → rejeu avant step-up (même résultat, `200`) → step-up TOTP (`403 CC.STEP_UP_REQUIRED`) → motif 8..500 caractères → action → opération `L2` et audit corrélé. Références d'idempotence : `operator:<uuid>` (rejeu → vue courante), `operator-sessions:<uuid>:<count>` (rejeu → même décompte).
- `GET /operators` : liste des opérateurs (rôles triés, statut `ACTIVE|DISABLED`, drapeau de changement obligatoire, dates de création / changement de mot de passe / désactivation avec motif, nombre de sessions actives).
- `POST /operators` (`operator_create`, L2): e-mail normalisé minuscule et validé, `displayName` 1..120, rôles ⊆ {`OPERATOR`, `ADMIN`, `AUDITOR`}, mot de passe temporaire 12..200, `mustChangePassword = true` ; génère un secret TOTP (chiffré AES-256-GCM) et un lot de 3 clés de secours **affichés une seule fois**. E-mail déjà pris → `409 CC.CONFLICT`. Le rejeu retourne la vue **sans** secret, URI ni clés.
- `POST /operators/{id}/disable` : interdit sur soi-même (`409`), déjà désactivé (`409`), dernier administrateur actif (`409`) ; pose `disabled_at`/`disabled_reason`, révoque **toutes** les sessions. Une connexion sur un compte désactivé → `403 CC.OPERATOR_DISABLED` (échec audité).
- `POST /operators/{id}/enable` : déjà actif → `409`. Les sessions restent révoquées : l'opérateur se reconnecte.
- `POST /operators/{id}/reset-password` (`newPassword` 12..200, motif) : pose le nouveau mot de passe, remet `mustChangePassword = true`, révoque toutes les sessions.
- `POST /operators/{id}/reset-totp` (motif) : nouveau secret TOTP et nouveau lot de 3 clés de secours affichés une seule fois, **consomme** toutes les clés de secours non utilisées, révoque toutes les sessions ; le rejeu ne réaffiche pas les secrets.
- `POST /operators/{id}/revoke-sessions` (motif) : révoque toutes les sessions de l'opérateur actif ou non et renvoie le décompte.
- Audits : `OPERATOR_CREATED`, `OPERATOR_DISABLED`, `OPERATOR_ENABLED`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_SESSIONS_REVOKED` (métadonnées : identifiant d'opération, e-mail, décomptes ; aucun secret).
- Console Angular : page `/operateurs` réservée au rôle `ADMIN` (création, actions avec motif + code TOTP, affichage unique des secrets, historique et rotation des clés de signature). Aucun secret n'est journalisé ni ré-affiché.

### D-L10.1-04 — Rotation de la paire Ed25519 de signature

- `SigningKeyService.rotate(reason)` (synchronisé, transactionnel) : la clé `ACTIVE` passe `RETIRED` avec `retired_at` et `retired_reason`, une nouvelle paire Ed25519 est générée et chiffrée en base (même protection que D-L10-01 de CC-ADR-016), `keyId` = `lic-` + 16 premiers caractères hex du SHA-256 de la clé publique. Aucune fenêtre sans clé active.
- `GET /control/v1/operator/signing-keys` (ADMIN) : historique complet (`keyId`, algorithme, clé publique, statut `ACTIVE|RETIRED`, dates de création et de retrait). `POST /control/v1/operator/signing-keys/rotate` (ADMIN, pas de CSRF manquant, step-up, motif, `Idempotency-Key`) : opération `SIGNING_KEY_ROTATE`, cible `SIGNING_KEY`, risque `L3`, référence `signing-key:<nouveauKeyId>`, audit `SIGNING_KEY_ROTATED` (identifiant d'opération, nouvel et ancien `keyId`). Rejeu → même vue (`previousKeyId` nul), aucune nouvelle rotation ; clé réutilisée pour une autre opération → `409`.
- Public : `GET /control/v1/keys/license` et `/keys/release` servent la clé `ACTIVE` ; `GET /control/v1/keys/history` (sans authentification) publie toutes les clés avec leur statut et leur date de retrait, pour que les agents et outils vérifient les documents signés avant rotation. Les documents existants (licences, entitlements, commandes, manifestes) restent valables et vérifiables avec la clé historique correspondant à leur `keyId` ; les nouveaux documents sont signés par la nouvelle clé. Les clés publiques n'étant pas des secrets, leur publication est sans risque.

### D-L10.1-05 — Rotation de `CC_MFA_ENCRYPTION_KEY`

- `MfaCrypto` accepte une clé précédente facultative (`CC_MFA_ENCRYPTION_KEY_PREVIOUS`) : le déchiffrement essaie la clé courante puis la précédente ; `needsReEncrypt` signale un secret encore chiffré sous l'ancienne clé (préfixe `v1:` et échec du déchiffrement courant).
- Au démarrage (`MfaSecretProtection`, ordre `Integer.MIN_VALUE + 3`, hors profil `verify-audit`), `MfaSecretRotationService.reEncryptStoredSecrets()` rechiffre en une transaction tous les secrets TOTP concernés et le journal indique le nombre de secrets rechiffrés seulement s'il est non nul. Sans clé précédente valide, un secret illisible fait échouer la connexion MFA de l'opérateur concerné (`401`) sans altérer les autres comptes.
- `ProductionSafety` exige, en production, que `CC_MFA_ENCRYPTION_KEY_PREVIOUS` (si renseignée et différente de la clé courante) reste distincte de `CC_MFA_CHALLENGE_SECRET` et de `CC_SIGNING_MASTER_KEY`.
- Procédure : porter l'ancienne valeur dans `CC_MFA_ENCRYPTION_KEY_PREVIOUS`, la nouvelle dans `CC_MFA_ENCRYPTION_KEY`, redémarrer, vérifier le journal et une connexion MFA, puis vider la clé précédente ([`docs/runbooks/KEY-ROTATION.md`](../runbooks/KEY-ROTATION.md) §2).

### D-L10.1-06 — Limites conservées

- La limitation par IP des `POST /control/v1/operator/auth/` (10 requêtes / 60 s par défaut) s'applique aussi au changement de mot de passe (`/auth/password`).
- La session courante n'est pas révoquée par le changement de mot de passe ni par la création d'une opération d'administration (choix explicite, D-L10.1-02) ; la révocation d'un opérateur par un autre administrateur révoque bien toutes ses sessions, y compris la session qui aurait servi à l'attaquant.
- Pas de provisioning fédéré (OIDC) ni de politique de complexité au-delà de la longueur 12..200 : hors périmètre, tracé dans le registre des risques (R-05, R-16).

## Preuves (base jetable uniquement)

- Suite `tools/gate6/identity-e2e.mjs` : **88 contrôles sur 88** sur base dédiée `authority_cc_gate6_identity` (conteneur `cc-gate6-pg`, port 5441, jamais la production) — migration V1–V9, création/inactivation/réactivation/réinitialisations/révocation, rejeux d'idempotence, conflits, changements de mot de passe (mauvais courant, court, identique, valide), verrouillage `mustChangePassword` sur les routes opérateur, TOTP et clés de secours remplacés, rotation Ed25519 et historique public, rotation de la clé MFA avec vérification des hachés avant/après et redémarrages, traçabilité audit/opérations.
- Suite Gate 6 `tools/gate6/e2e.mjs` rejouée : **42 contrôles sur 42** (migration V1–V9, rôles, en-têtes, limitation, garde-fou).
- Backend : `./mvnw test` (31 classes, 0 échec ; dont `MfaCryptoTest` clé précédente et `MigrationQualificationTest` colonnes V9) ; `./mvnw package` OK. Frontend : `npm run build` OK. Documentation : `node tools/check-docs.mjs` OK.
- **La CI GitHub Actions n'est pas revendiquée** (facturation du compte, jobs bloqués avant démarrage) : preuves locales uniquement.

## Conséquences

- F-10 est corrigé et R-21 est clos (registre des risques, revue de sécurité, runbooks mis à jour).
- Les runbooks [`KEY-ROTATION.md`](../runbooks/KEY-ROTATION.md) et [`INCIDENT-RESPONSE.md`](../runbooks/INCIDENT-RESPONSE.md) décrivent les procédures désormais livrées, sans mesure d'attente.
- La rotation de la paire Ed25519 ne re-signe pas les documents existants : les vérificateurs doivent accepter la clé publiée pour le `keyId` du document (historique public `/keys/history`).

## Références

- [`docs/contracts/CONTRACTS-CONTROL-V1.md`](../contracts/CONTRACTS-CONTROL-V1.md), [`docs/contracts/control-v1.openapi.yaml`](../contracts/control-v1.openapi.yaml)
- [`docs/runbooks/KEY-ROTATION.md`](../runbooks/KEY-ROTATION.md), [`docs/runbooks/INCIDENT-RESPONSE.md`](../runbooks/INCIDENT-RESPONSE.md)
- [`docs/hardening/SECURITY-REVIEW.md`](../hardening/SECURITY-REVIEW.md), [`docs/RISK-REGISTER.md`](../RISK-REGISTER.md)
- [`docs/adr/CC-ADR-016-durcissement-gate-6.md`](CC-ADR-016-durcissement-gate-6.md)
