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

Elle chiffre les secrets TOTP des opérateurs. **Aucun mécanisme de rotation n'est livré** : la remplacer invalide les secrets TOTP enregistrés, sans procédure de ré-enrôlement livrée (R-21). Ne pas la modifier sans le lot d'identité qui apportera cette procédure. La protéger par une sauvegarde hors serveur.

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

**Non livrée.** Une seule paire est générée, à la première utilisation ; aucun outil ne la renouvelle ni ne publie une nouvelle clé. En cas de soupçon de compromission de la clé privée elle-même : arrêter le backend et appliquer [`INCIDENT-RESPONSE.md`](INCIDENT-RESPONSE.md) ; la rotation de cette paire fait partie du lot d'identité à planifier (R-21).

## 7. Récapitulatif

| Secret | Rotation | État |
|---|---|---|
| `CC_SIGNING_MASTER_KEY` | clé précédente acceptée au démarrage | livré, testé |
| `CC_MFA_CHALLENGE_SECRET` | remplacement simple | livré |
| `CC_BACKUP_PASSPHRASE` | nouvelle sauvegarde | livré |
| Mot de passe `cc_app`, `cc_migrator` | `\password` puis `.env` | livré |
| `CC_MFA_ENCRYPTION_KEY` | invalide les secrets TOTP | non livré (R-21) |
| Paire Ed25519 de signature | — | non livré (R-21) |
