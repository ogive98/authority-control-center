# RUNBOOK — Rotation des clés

- **Objet** : renouveler les secrets du Control Center sans perte de service ni de données.
- **Règle** : aucune clé ne s'affiche, ne se copie dans le dépôt ni ne se passe en argument de ligne de commande. Les clés se génèrent avec `openssl rand -base64 32` (32 octets) et se rangent hors du serveur.

## 1. Clé maîtresse de signature `CC_SIGNING_MASTER_KEY`

Elle chiffre la clé privée Ed25519 en base. Sa rotation est testée ([`../hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md) et `tools/gate6/e2e.mjs`).

1. Générer la nouvelle clé : `openssl rand -base64 32`.
2. Dans le fichier d'environnement du backend : porter l'ancienne valeur dans `CC_SIGNING_MASTER_KEY_PREVIOUS`, puis la nouvelle dans `CC_SIGNING_MASTER_KEY`.
3. Redémarrer le backend. Au démarrage, les clés chiffrées avec l'ancienne clé maîtresse sont rechiffrées avec la nouvelle ; le journal indique le nombre de clés protégées.
4. Vérifier qu'une installation retire toujours la même licence (document inchangé), puis vider `CC_SIGNING_MASTER_KEY_PREVIOUS` au démarrage suivant.

Fréquence : annuelle, ou immédiate en cas de soupçon de divulgation. **La perte de la clé maîtresse et de la clé précédente rend la clé privée indéchiffrable** : la clé maîtresse doit être sauvegardée hors du serveur, séparément des sauvegardes de la base.

## 2. Clé de chiffrement MFA `CC_MFA_ENCRYPTION_KEY`

Elle chiffre les secrets TOTP des opérateurs. Sa rotation est livrée (CC-ADR-017, `CC_MFA_ENCRYPTION_KEY_PREVIOUS`) et testée (`tools/gate6/identity-e2e.mjs`).

1. Générer la nouvelle clé : `openssl rand -base64 32` (distincte des autres clés).
2. Dans le fichier d'environnement du backend : porter l'ancienne valeur dans `CC_MFA_ENCRYPTION_KEY_PREVIOUS`, puis la nouvelle dans `CC_MFA_ENCRYPTION_KEY`.
3. Redémarrer le backend. Au démarrage, les secrets TOTP encore chiffrés avec l'ancienne clé sont rechiffrés avec la nouvelle ; le journal indique `MFA secrets re-encrypted with the current key: N` seulement si N > 0. Le déchiffrement essaie la clé courante puis la précédente pendant la transition.
4. Vérifier une connexion MFA (code TOTP valide) puis vider `CC_MFA_ENCRYPTION_KEY_PREVIOUS` au démarrage suivant : tous les secrets sont désormais sous la nouvelle clé.
5. En production, la clé précédente (si renseignée) doit rester distincte de `CC_MFA_CHALLENGE_SECRET` et de `CC_SIGNING_MASTER_KEY` (garde-fou `ProductionSafety`).

Fréquence : annuelle, ou immédiate en cas de soupçon de divulgation. Sans la clé précédente, un secret encore chiffré sous l'ancienne clé devient illisible (connexion MFA refusée pour cet opérateur ; réinitialisation TOTP possible par un administrateur). La clé doit être sauvegardée hors du serveur.

## 3. Secret de défi MFA `CC_MFA_CHALLENGE_SECRET`

Il signe les jetons de défi entre le mot de passe et le code TOTP. Le remplacer invalide les défis en cours (5 minutes au plus). Rotation : générer une nouvelle valeur, remplacer dans l'environnement, redémarrer le backend. Les trois clés doivent rester distinctes (contrôlé en production).

## 4. Phrase secrète de sauvegarde `CC_BACKUP_PASSPHRASE`

1. Générer la nouvelle phrase secrète, la ranger hors du serveur.
2. Produire une nouvelle sauvegarde avec la nouvelle phrase ([`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) §2).
3. Vérifier cette sauvegarde (empreinte, puis restauration de test).
4. Les archives antérieures restent lisibles avec l'ancienne phrase : les conserver avec leurs deux phrases jusqu'à leur suppression planifiée.

## 5. Mot de passe de la base

1. Changer le mot de passe par `psql` en mode interactif, sans le mettre en ligne de commande :
   ```bash
   docker compose exec -it db psql -U "$POSTGRES_USER" -d authority_cc
   ```
   puis `\password cc_app` (saisie masquée).
2. Reporter la valeur dans le fichier `.env` du serveur (`CC_DB_PASSWORD`), redémarrer le backend. La même procédure s'applique à `cc_migrator` (`CC_FLYWAY_PASSWORD`).

## 6. Paire de clés Ed25519 de signature

Rotation livrée (CC-ADR-017) par la console ou l'API, réservée au rôle `ADMIN`, avec code TOTP (step-up), motif obligatoire et clé d'idempotence.

1. Dans la console : **Opérateurs** → **Clés de signature** → **Rotation** (motif + code TOTP). Par API : `POST /control/v1/operator/signing-keys/rotate` (`X-Step-Up-Code`, `Idempotency-Key`, `{"reason":"…"}`).
2. La clé active passe `RETIRED` (date et motif de retrait conservés) et une nouvelle paire Ed25519 est générée et chiffrée en base ; aucune fenêtre sans clé active. La réponse donne `newKeyId` (nouvelle clé) et `previousKeyId` (ancienne).
3. Vérifier : **Clés de signature** (ou `GET /control/v1/operator/signing-keys` / `GET /control/v1/keys/history`) montre une seule clé `ACTIVE` et l'ancienne `RETIRED` ; `GET /control/v1/keys/license` sert la nouvelle clé publique.
4. Les documents émis avant la rotation restent vérifiables avec la clé historique de leur `keyId` (publiée dans `/keys/history`) ; les nouveaux documents (licences, entitlements, commandes, manifestes) sont signés par la nouvelle clé. Les agents et outils de vérification doivent accepter la clé publiée pour le `keyId` du document.
5. En cas de soupçon de compromission de la clé privée elle-même : exécuter la rotation immédiatement (elle rend l'ancienne clé inutilisable pour signer) puis suivre [`INCIDENT-RESPONSE.md`](INCIDENT-RESPONSE.md).

Fréquence : annuelle, ou immédiate en cas de compromission. L'opération est tracée (`SIGNING_KEY_ROTATE`, audit `SIGNING_KEY_ROTATED`, risque L3).

## 7. Récapitulatif

| Secret | Rotation | État |
|---|---|---|
| `CC_SIGNING_MASTER_KEY` | clé précédente acceptée au démarrage | livré, testé |
| `CC_MFA_CHALLENGE_SECRET` | remplacement simple | livré |
| `CC_BACKUP_PASSPHRASE` | nouvelle sauvegarde | livré |
| Mot de passe `cc_app`, `cc_migrator` | `\password` puis `.env` | livré |
| `CC_MFA_ENCRYPTION_KEY` | clé précédente acceptée, rechiffrement au démarrage | livré, testé (CC-ADR-017) |
| Paire Ed25519 de signature | rotation par l'administrateur (L3), historique public des clés | livré, testé (CC-ADR-017) |
