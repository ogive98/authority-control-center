# RUNBOOK — Réponse à incident

- **Objet** : contenir puis traiter un incident de sécurité du Control Center.
- **Principe** : contenir d'abord (révoquer, arrêter), conserver les preuves (audit, journaux, sauvegarde), puis rétablir. Toute action d'opérateur est tracée dans l'audit avec motif obligatoire.
- **Limites connues** : voir §6. Elles sont aussi au registre des risques (R-12).

## 1. Premières mesures, quel que soit l'incident

1. Noter l'heure de détection (UTC) et le motif.
2. Contrôler l'intégrité de l'audit :
   ```bash
   docker compose run --rm backend --verify-audit
   ```
   `AUDIT_CHAIN_OK` : la chaîne est intacte jusqu'à la tête indiquée. `AUDIT_CHAIN_BROKEN` : voir §5.
3. Si l'incident n'est pas circonscrit, arrêter le service : `docker compose stop backend`.
4. Conserver les journaux : `docker compose logs backend > incident-<date>.log`.

## 2. Installation compromise (clé privée d'agent divulguée ou machine hostile)

1. Dans la console : **Instances** → installation concernée → **Révoquer** (motif obligatoire, code TOTP). Par API : `POST /control/v1/operator/installations/{id}/revoke`.
2. Vérifier le refus : une requête signée par cette installation est refusée (`401`).
3. Révoquer aussi le jeton d'enrôlement correspondant s'il est encore valide : **Instances** → jeton → **Révoquer** (`POST /control/v1/operator/instances/{id}/enrollment-tokens/{tokenId}/revoke`).
4. Si la machine doit se reconnecter : émettre un nouveau jeton d'enrôlement et recommencer l'enrôlement (nouvelle paire de clés).
5. Examiner l'audit de l'installation (télémétrie, commandes, résultats) pour mesurer l'impact.

## 3. Licence ou entitlement suspecté frauduleux

1. Révoquer la licence : **Licences** → **Révoquer** (`POST /control/v1/operator/licenses/{id}/revoke`).
2. Révoquer l'entitlement : **Entitlements** → **Révoquer** (`POST /control/v1/operator/entitlements/{id}/revoke`).
3. Suspendre l'instance si nécessaire : **Instances** → statut (`POST /control/v1/operator/instances/{id}/status`).
4. Vérifier que l'agent ne peut plus retirer le document (`state` `REVOKED`).

## 4. Opérateur compromis

Les moyens de révocation sont livrés (CC-ADR-017) : administration des opérateurs (rôle `ADMIN`, code TOTP, motif) dans **Opérateurs** ou par API sous `/control/v1/operator/operators/**`.

1. **Désactiver le compte** : **Opérateurs** → **Désactiver** (`POST /control/v1/operator/operators/{id}/disable`) — toutes ses sessions sont révoquées immédiatement, toute connexion renvoie `403 CC.OPERATOR_DISABLED`. L'opérateur ne peut pas se désactiver lui-même ; le dernier administrateur actif ne peut pas être désactivé (utiliser d'abord un autre administrateur). Avec au moins deux `ADMIN` actifs, une action dont la cible est un `ADMIN` (ou créant/promouvant un `ADMIN`, ou la rotation de clé) est soumise au double contrôle : réponse `202`, approbation par un `ADMIN` distinct du demandeur et de la cible dans **Approbations** (`/control/v1/operator/approvals/**`, délai 15 min), puis exécution par le demandeur avec la même clé d'idempotence. Si la cible est l'un des deux seuls `ADMIN`, l'API répond `409 CC.APPROVAL_UNAVAILABLE` : voir §4 bis.
2. **Si le mot de passe est suspecté** : **Réinitialiser le mot de passe** (`…/reset-password`) — impose un changement à la prochaine connexion et révoque toutes les sessions. Si le compte reste actif, l'opérateur peut aussi changer son mot de passe depuis la console (`POST /control/v1/operator/auth/password`).
3. **Si le second facteur est suspecté** (application TOTP ou clés de secours copiées) : **Réinitialiser le TOTP** (`…/reset-totp`) — nouveau secret et nouveau lot de 3 clés de secours affichés une seule fois, anciennes clés de secours invalidées, toutes les sessions révoquées.
4. **Révoquer les sessions seules** si seul le poste/session est suspecté : révocation groupée (`…/revoke-sessions`, renvoie le nombre de sessions révoquées) ou ciblée dans **Opérateurs** → **Sessions** (`GET /control/v1/operator/operators/{id}/sessions`, `POST …/sessions/{sessionId}/revoke`, contrôle simple, audit `OPERATOR_SESSION_REVOKED`). Le plafond de 5 sessions actives est appliqué à chaque connexion (éviction de la plus ancienne, audit `OPERATOR_SESSION_EVICTED`).
5. **Révocation des moyens d'action** : révoquer les installations, licences et entitlements modifiés ou suspectés, à partir d'une session légitime.
6. **Clé de signature suspectée** : exécuter la rotation Ed25519 ([`KEY-ROTATION.md`](KEY-ROTATION.md) §6) ; si `CC_MFA_ENCRYPTION_KEY` ou `CC_SIGNING_MASTER_KEY` sont suspectées, exécuter leur rotation (§1 et §2).
7. **Sur suspicion forte** : arrêter le backend (`docker compose stop backend`). Le service est alors indisponible pour tous.
8. **Rétablissement** : restaurer la dernière sauvegarde saine ([`BACKUP-RESTORE.md`](BACKUP-RESTORE.md)) si des données ont été modifiées, puis vérifier `--verify-audit`.
9. Toutes les mesures sont tracées : opérations `OPERATOR_DISABLE`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_REVOKE_SESSIONS`, `SIGNING_KEY_ROTATE` et audits `OPERATOR_DISABLED`, `OPERATOR_PASSWORD_RESET`, `OPERATOR_TOTP_RESET`, `OPERATOR_SESSIONS_REVOKED`, `SIGNING_KEY_ROTATED` (aucun secret en clair).

## 4 bis. Verrouillage par perte du second administrateur (R-22)

Symptôme : une action d'administration ciblant un `ADMIN` (désactivation, réinitialisation, changement de rôle, révocation de sessions) ou la rotation de clé renvoie `409 CC.APPROVAL_UNAVAILABLE` alors qu'il existe exactement deux `ADMIN` actifs et que la cible est l'un d'eux : aucun approbateur distinct n'est éligible. Aucun repli en contrôle simple n'est possible par l'API (fail-closed, [CC-ADR-021](../adr/CC-ADR-021-multi-operateurs-separation-taches.md)).

1. Ne pas modifier la base à la main ni tenter de désactiver le double contrôle.
2. Rétablir un troisième administrateur par la voie break-glass : sur l'hôte, exécuter la CLI de provisionnement (`java -jar <backend>.jar --provision` avec `CC_OPERATOR_EMAIL`, `CC_OPERATOR_PASSWORD`, `CC_OPERATOR_DISPLAY_NAME`, accès direct à la base et aux secrets MFA) pour créer un nouvel `ADMIN` actif ; remettre le secret TOTP et les clés de secours à son titulaire par un canal distinct.
3. Le nouvel `ADMIN` se connecte, change son mot de passe provisoire, puis approuve la demande initiale (ou la remplace) dans **Approbations** ; l'exécution reste à la charge du demandeur avec la même clé d'idempotence.
4. Vérifier l'audit (`--verify-audit`, `APPROVAL_*`, `OPERATOR_PROVISIONED`) et consigner l'usage du break-glass.
5. Ramener ensuite le nombre d'`ADMIN` actifs à la cible d'exploitation sans jamais supprimer le dernier `ADMIN` actif.

## 5. Chaîne d'audit rompue

1. Noter la séquence et la raison donnés par `--verify-audit`.
2. Arrêter le backend.
3. Comparer la tête attendue avec les manifestes de sauvegarde : la sauvegarde la plus récente dont la tête est antérieure à la séquence rompue sert de point de restauration.
4. Conserver une copie de la base avant restauration (sauvegarde chiffrée de l'état altéré).
5. Restaurer selon [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md), vérifier `AUDIT_CHAIN_OK`, puis redémarrer.
6. Une rupture de chaîne après une restauration valide ou sans explication d'exploitation est un incident à part entière : ne pas modifier l'audit à la main.

## 5 bis. Alerte SLO (disponibilité, latence, sauvegarde, restauration)

- **Détection** : console **SLO** (`/slo`) ou journal applicatif `SLO_ALERT <CODE> <sujet> <message>` (sans attendre l'ouverture de la console ; `SLO_ALERTS_CLEARED` à la disparition). Codes et seuils : [`SLO-SLI.md`](../hardening/SLO-SLI.md) §5.
- **Disponibilité** (`SLO_AVAILABILITY_BREACH` / `SLO_AVAILABILITY_BUDGET_LOW`) : vérifier la sonde de santé, la base PostgreSQL et les logs ; un budget d'erreur restant < 25 % impose un gel des changements non correctifs jusqu'au retour dans la cible.
- **Latence** (`SLO_LATENCY_BREACH`) : comparer aux mesures de [`LOAD-TEST.md`](../hardening/LOAD-TEST.md) ; vérifier charge, file d'audit (verrou ordre total), saturation CPU/mémoire ; un p95 conservateur au-dessus de la cible est un signal, pas une mesure exacte.
- **Sonde santé absente** (`SLO_NO_DATA`) : aucune requête d'échantillonnage reçue depuis 10 min — service arrêté, routage proxy ou horloge ; une sonde externe reste la référence pour un arrêt complet.
- **Sauvegarde** (`SLO_BACKUP_MISSING` / `SLO_BACKUP_STALE`) : vérifier l'ordonnanceur et `CC_SLO_STATUS_DIR` ; lancer une sauvegarde immédiate [`BACKUP-RESTORE.md`](BACKUP-RESTORE.md). `BREACH` (CRITICAL) au-delà de 48 h : incident, informer le propriétaire.
- **Restauration** (`SLO_RESTORE_NOT_MEASURED` INFO, `SLO_RESTORE_STALE` > 90 j, `SLO_RESTORE_SLOW` > 4 h) : planifier un exercice de restauration et de retour arrière ([`RESTORE-AND-ROLLBACK-TEST.md`](../hardening/RESTORE-AND-ROLLBACK-TEST.md)).

## 6. Limites livrées

| Besoin | État |
|---|---|
| Révoquer une installation, une licence, un entitlement, un jeton d'enrôlement, un manifeste de release, une commande | livré (console et API) |
| Arrêter le service | livré (`docker compose stop backend`) |
| Désactiver un opérateur, réinitialiser son mot de passe ou son secret TOTP, révoquer ses sessions | livré (CC-ADR-017 ; console **Opérateurs**, API `/control/v1/operator/operators/**`, rôle ADMIN + step-up) |
| Renouveler la paire de clés Ed25519 de signature | livré (CC-ADR-017 ; console **Opérateurs** → **Clés de signature**, API `/control/v1/operator/signing-keys/rotate`) |
| Renouveler `CC_MFA_ENCRYPTION_KEY` | livré (CC-ADR-017 ; [`KEY-ROTATION.md`](KEY-ROTATION.md) §2) |
| Approuver une action d'administration sensible en double contrôle | livré (CC-ADR-021 ; console **Approbations**, API `/control/v1/operator/approvals/**`, ADMIN distinct du demandeur et de la cible, step-up TOTP + motif) |
| Révoquer une session ciblée, plafond de 5 sessions actives | livré (CC-ADR-021 ; console **Opérateurs** → **Sessions**, API `…/operators/{id}/sessions`) |
| Perte du second administrateur (`409 CC.APPROVAL_UNAVAILABLE`) | break-glass : CLI `--provision` sur l'hôte (§4 bis) |
| Consulter la mesure continue des SLO et les alertes | livré (CC-ADR-022 ; console **SLO**, API `/control/v1/operator/slo/overview`, journal `SLO_ALERT`) |

Devant un besoin hors de cette liste, ne pas improviser de modification manuelle de la base : arrêter le service, conserver les preuves et planifier le lot correspondant.
