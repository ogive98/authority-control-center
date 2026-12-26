# RUNBOOK — Mise en production et retour arrière

- **Objet** : publier une nouvelle version du Control Center en production et revenir en arrière si besoin.
- **Règle** : le retour arrière se fait par restauration de la sauvegarde prise avant la mise en production ; la version précédente peut relire les documents stockés mais peut échouer à émettre sur une base migrée selon les clés/schémas, et n'exploite pas les nouveautés du schéma courant ([`../hardening/RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md)).

## 1. Avant la mise en production

1. Sauvegarder la base ([`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) §2) et noter le fichier produit.
2. Conserver l'image de la version en cours : relever son identifiant avec `docker compose images backend`, puis
   ```bash
   docker tag <identifiant de l'image> authority-cc-backend:precedent
   ```
3. Noter le commit livré (le script d'exercice utilise ce commit comme version précédente).

## 2. Mettre en production

```bash
git pull --ff-only
docker compose build backend frontend
docker compose up -d backend frontend
```

Les migrations Flyway s'exécutent au démarrage par le rôle `cc_migrator`. En production (`CC_ENV=production`), un démarrage avec une configuration dangereuse est refusé avant tout service, notamment si le rôle applicatif peut modifier l'audit.

## 3. Contrôles après mise en production

| Contrôle | Commande ou action | Attendu |
|---|---|---|
| Santé | `curl -fsS http://127.0.0.1:8081/control/v1/health` | `200` |
| En-têtes de sécurité | `curl -sI http://127.0.0.1:8088/` | `Content-Security-Policy`, `Strict-Transport-Security` |
| Journal de démarrage | `docker compose logs backend` | aucune ligne `ERROR`, refus de configuration absent |
| Connexion opérateur | console : mot de passe puis code TOTP | session ouverte |
| Licence agent | le journal d'une installation, ou une requête signée de test | document de licence servi |
| Chaîne d'audit | `docker compose run --rm backend --verify-audit` | `AUDIT_CHAIN_OK` |
| Clé de signature | `docker compose exec -T db sh -c 'psql -U "$POSTGRES_USER" -d authority_cc -At -c "select count(*) from cc_signing_key where private_key_pkcs8 is not null"'` | `0` |

Un contrôle en échec : passer au §4.

## 4. Retour arrière

1. Arrêter le service : `docker compose stop backend`.
2. Restaurer la sauvegarde d'avant mise en production dans une base vide, selon [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md) §4 (création de la base, restauration, rôles, `AUDIT_CHAIN_OK`).
3. Pointer `CC_DB_URL` sur la base restaurée dans le fichier `.env`.
4. Redémarrer l'image conservée :
   ```bash
   docker compose up -d backend
   ```
   Pour utiliser l'image de la version précédente, lui donner le nom attendu par la pile (`docker tag authority-cc-backend:precedent <image de la pile>`) avant le `up`, puis reconstruire lors de la correction suivante.
5. Reprendre les contrôles du §3.

Durée mesurée aux exercices des 2026-12-19 et 2026-12-22 : 15 secondes puis 18 secondes hors téléchargement d'image (cible : 4 h).

## 5. À ne pas faire

- Ne pas redémarrer l'ancienne version sur la base migrée pour « voir » : elle peut relire les licences existantes sans exploiter le schéma courant (et échoue à émettre sur les montées qui chiffrent la clé privée) ; le retour arrière passe par la restauration.
- Utiliser pour la sauvegarde la chaîne planifiée L23 (`tools/backup/cc-backup-scheduled.sh` ou `tools/backup/cc-backup.sh`) et vérifier l'état du PRA (`GET /control/v1/operator/pra/status`).
- Ne pas supprimer la base migrée avant que la base restaurée n'ait passé les contrôles.
- Ne pas modifier les migrations livrées pour revenir en arrière.
