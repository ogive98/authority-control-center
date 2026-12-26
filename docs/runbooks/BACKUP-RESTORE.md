# RUNBOOK — Sauvegarde et restauration

- **Objet** : sauvegarder la base du Control Center sous forme chiffrée et vérifiable, et la restaurer.
- **Outils** : `tools/backup/cc-backup.sh`, `tools/backup/cc-restore.sh` (testés : [`../hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md)).
- **Cibles** : sauvegarde quotidienne (perte maximale 24 h), restauration en moins de 4 h ([`SLO-SLI.md`](../hardening/SLO-SLI.md)).

## 1. Ce que contient une sauvegarde

Une archive `<nom>.pgpa` (tar chiffré GnuPG AES-256) contenant le dump PostgreSQL (format custom), le numéro et l'empreinte du dernier événement d'audit, et la version de schéma. À côté : `<nom>.pgpa.sha256` (empreinte SHA-256 de l'archive) et `<nom>.pgpa.json` (manifeste).

**La phrase secrète et la clé `CC_SIGNING_MASTER_KEY` ne sont pas dans l'archive.** Une sauvegarde sans phrase secrète est illisible ; une sauvegarde sans clé maîtresse ne permet pas de signer de nouvelles licences (voir [`KEY-ROTATION.md`](KEY-ROTATION.md)).

## 2. Sauvegarde quotidienne

```bash
cd /chemin/du/projet
read -rs CC_BACKUP_PASSPHRASE; export CC_BACKUP_PASSPHRASE
export CC_BACKUP_DIR=/var/backups/authority-cc
export CC_DB_NAME=authority_cc
export CC_PG_CONTAINER="$(docker compose ps -q db)"
export CC_PG_PASSWORD=…   # mot de passe du superutilisateur du conteneur, voir le .env
tools/backup/cc-backup.sh
unset CC_BACKUP_PASSPHRASE
```

Sortie attendue : `BACKUP_OK file=…`, puis la version de schéma, la tête d'audit et l'empreinte. Conserver :

- l'archive et son empreinte sur un support distant du serveur ;
- le manifeste avec l'archive ;
- la phrase secrète et les clés dans le coffre ou le gestionnaire de mots de passe, séparément de l'archive.

Ordonnancement : une entrée `cron` ou un timer `systemd` quotidien appelle un script qui exécute les commandes ci-dessus, la phrase secrète étant lue depuis un fichier accessible seulement à l'utilisateur du service (droits `0600`).

## 3. Vérifier une sauvegarde

```bash
cd /var/backups/authority-cc
sha256sum -c <nom>.pgpa.sha256
cat <nom>.pgpa.json
```

L'empreinte doit être identique et le manifeste doit indiquer la version de schéma attendue (chaîne Flyway **V1–V18** ; V18 = `cc_signing_key.overlap_until`, CC-ADR-029 ; le lot L20 de rétention n'ajoute aucune migration). Une vérification complète consiste à restaurer l'archive dans une base de test vide (§4) puis à exécuter `--verify-audit`.

## 4. Restaurer

La restauration se fait toujours dans une **base vide** : le script refuse une base qui contient déjà des tables. La base d'origine n'est ni modifiée ni supprimée.

```bash
cd /chemin/du/projet
docker compose stop backend

# 1. Base vide, propriétaire cc_migrator
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d postgres -v ON_ERROR_STOP=1' <<'SQL'
CREATE DATABASE authority_cc_restored OWNER cc_migrator;
SQL

# 2. Restauration (vérification d'empreinte, déchiffrement, contrôle de la tête d'audit)
read -rs CC_BACKUP_PASSPHRASE; export CC_BACKUP_PASSPHRASE
read -rs CC_PG_RESTORE_PASSWORD; export CC_PG_RESTORE_PASSWORD   # mot de passe de cc_migrator
export CC_PG_CONTAINER="$(docker compose ps -q db)"
export CC_PG_RESTORE_USER=cc_migrator
tools/backup/cc-restore.sh /var/backups/authority-cc/<nom>.pgpa authority_cc_restored
unset CC_BACKUP_PASSPHRASE CC_PG_RESTORE_PASSWORD

# 3. Réappliquer les rôles à privilèges minimaux (l'archive ne contient pas les privilèges)
docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d authority_cc_restored -v ON_ERROR_STOP=1' < tools/db/roles.sql

# 4. Vérifier la chaîne d'audit de la base restaurée (le serveur ne démarre pas)
docker compose run --rm -e CC_DB_URL=jdbc:postgresql://db:5432/authority_cc_restored backend --verify-audit
```

Sorties attendues : `CHECKSUM_OK`, `AUDIT_HEAD_ANCHORED`, puis `AUDIT_CHAIN_OK events=…`. En cas d'échec, ne pas basculer : conserver les sorties pour l'analyse.

### Basculer le service sur la base restaurée

Dans le fichier `.env`, remplacer le nom de base dans `CC_DB_URL` par `authority_cc_restored`, puis :

```bash
docker compose up -d backend
curl -fsS http://127.0.0.1:8081/control/v1/health
```

Contrôles après bascule : santé, connexion d'un opérateur avec code TOTP, retrait de licence par une installation. L'ancienne base reste disponible pour analyse ; sa suppression est une décision séparée.

## 5. Perte de données et durée

- Données perdues : tout ce qui a été écrit après la sauvegarde restaurée (24 h au plus avec la sauvegarde quotidienne).
- Durée mesurée aux exercices des 2026-12-19 et 2026-12-22 : 15 secondes puis 18 secondes sur une base de quelques dizaines de lignes. Refaire l'exercice sur les données de production pour confirmer la cible de 4 h.

## 6. Rétention d'exploitation et archivage du journal d'audit (L20, CC-ADR-030)

- **La purge de rétention ne touche jamais le journal d'audit ni les opérations** : une sauvegarde reste complète pour les traces d'audit/opérations et les documents signés. Seules les données périssables déjà mortes (tentatives de connexion, sessions closes, codes/jetons OIDC morts, livraisons d'alertes) sont purgées au-delà de la rétention ; leur absence dans une sauvegarde postérieure est attendue et sans impact sur la vérification d'intégrité.
- **Archivage du journal d'audit** : exporter périodiquement le journal via `GET /control/v1/operator/audit/export` (permission `audit.read`, séquence croissante, champs du chaînage `prevHash`/`hash`, plafond `CC_AUDIT_EXPORT_MAX_ROWS` + `X-Report-Truncated`) et conserver les exports CSV hors plateforme, séparément des sauvegardes. Chaque export est audité (`AUDIT_EXPORTED`).
- **Vérification hors ligne de l'intégrité** : recalculer l'empreinte SHA-256 de chaque ligne exportée (jointure `prevHash|id|occurredAt|actorType|actorId|action|targetType|targetId|metadataCanonique|correlationId`, GENESIS = 64 zéros), contrôler la contiguïté des séquences et le chaînage depuis GENESIS ; re-canoniser les métadonnées jsonb (clés triées) avant recalcul. Compléter par `--verify-audit` sur la base restaurée (§3–§4).
- **Après restauration** : la purge planifiée reprend selon `CC_RETENTION_PURGE_INTERVAL_MS` ; les données périssables antérieures à la rétention seront purgées aux passages suivants (par lots), sans bruit d'audit tant qu'aucune ligne n'est supprimée.
