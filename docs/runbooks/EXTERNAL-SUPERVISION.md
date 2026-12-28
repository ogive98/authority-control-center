# RUNBOOK — Supervision externe de production

- **Objet** : exécuter une sonde de santé hors processus JVM, déposer des relevés non secrets dans le répertoire de statut lu par le Control Center, recevoir les alertes `DOWN`/`STALE`/`MISSING` et s'appuyer sur un chien de garde externe.
- **Outils** : `tools/supervision/cc-external-probe.sh`, unités `tools/supervision/systemd/cc-external-probe.service` / `cc-external-probe.timer`, exemple `tools/supervision/systemd/probe.env.example` (CC-ADR-034, preuve `tools/gate6/external-supervision-e2e.mjs`).
- **Cibles** : disponibilité 99,5 %/mois et détection d'un arrêt complet du service ([`../hardening/SLO-SLI.md`](../hardening/SLO-SLI.md)) ; risques R-23 et R-25.

## 1. Fonctionnement

La sonde interroge l'URL publique de santé (par défaut `http://127.0.0.1:8081/control/v1/health`) avec un délai maximal, mesure la latence et écrit un manifeste non secret `external-probe-<stamp>-<pid>.json` dans le répertoire de statut. Le backend relit ces manifestes à la demande :

| État | Signification |
|---|---|
| `NOT_CONFIGURED` | répertoire de statut vide ou sonde non requise (aucun relevé) |
| `MISSING` | répertoire configuré et `CC_EXTERNAL_SUPERVISION_REQUIRED=true`, mais aucun relevé valide |
| `UP` | dernier relevé `UP` et âge ≤ `CC_EXTERNAL_PROBE_MAX_AGE` (défaut 5 min) |
| `DOWN` | dernier relevé `DOWN` (connexion impossible, timeout, statut HTTP inattendu) |
| `STALE` | dernier relevé `UP` mais plus vieux que l'âge maximal (sonde ou timer arrêté) |

Alertes SLO associées : `SLO_EXTERNAL_PROBE_MISSING` (WARN), `SLO_EXTERNAL_PROBE_DOWN` (CRITICAL, avec code d'erreur ou statut HTTP), `SLO_EXTERNAL_PROBE_STALE` (WARN). Jauges Prometheus : `cc_slo_external_probe_up`, `cc_slo_external_availability_percent`, `cc_slo_external_probe_age_seconds`. API opérateur en lecture seule : `GET /control/v1/operator/external-supervision/status` (console **SLO**, carte « Supervision externe »).

## 2. Installation par systemd

Préparer le répertoire de statut (le même que `CC_SLO_STATUS_DIR` côté backend) et l'environnement :

```bash
sudo install -d -m 0700 -o authority-cc -g authority-cc /var/lib/authority-cc/ops-status
sudo install -d -m 0750 /etc/authority-cc
sudo cp tools/supervision/systemd/probe.env.example /etc/authority-cc/external-probe.env
sudo chown root:authority-cc /etc/authority-cc/external-probe.env
sudo chmod 0640 /etc/authority-cc/external-probe.env
```

Éditer `/etc/authority-cc/external-probe.env` :

- `CC_EXTERNAL_STATUS_DIR=/var/lib/authority-cc/ops-status` (ou le répertoire partagé avec `CC_SLO_STATUS_DIR`) ;
- `CC_EXTERNAL_PROBE_URL=https://<domaine-public>/control/v1/health` (HTTPS public de préférence ; jamais de secret dans la requête) ;
- `CC_EXTERNAL_PROBE_ID=<identifiant-de-sonde>` (par exemple `prod-eu-1`) ;
- `CC_EXTERNAL_PROBE_TIMEOUT_SECONDS=5`, `CC_EXTERNAL_PROBE_EXPECTED_STATUS=200`, `CC_EXTERNAL_PROBE_KEEP_COUNT=2880` ;
- optionnel : `CC_EXTERNAL_HEARTBEAT_URL=https://<service-de-chien-de-garde>/ping/<identifiant>` (pingé uniquement quand la sonde est `UP`).

Installer et activer le timer :

```bash
sudo cp tools/supervision/systemd/cc-external-probe.service tools/supervision/systemd/cc-external-probe.timer /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now cc-external-probe.timer
systemctl list-timers cc-external-probe.timer
sudo systemctl start cc-external-probe.service
journalctl -u cc-external-probe.service -n 20 --no-pager
```

Côté backend, configurer le même répertoire et les paramètres de lecture :

```text
CC_SLO_STATUS_DIR=/var/lib/authority-cc/ops-status
CC_EXTERNAL_PROBE_MAX_AGE=PT5M
CC_EXTERNAL_SUPERVISION_REQUIRED=true
```

`CC_EXTERNAL_SUPERVISION_REQUIRED=true` fait apparaître `MISSING` et l'alerte WARN quand aucun relevé n'existe (installation neuve ou sonde arrêtée) ; à `false` (défaut), l'absence de relevé reste `NOT_CONFIGURED` sans alerte.

## 3. Essai manuel et codes de sortie

```bash
sudo -u authority-cc env $(grep -v '^#' /etc/authority-cc/external-probe.env | xargs) \
  /opt/authority-control-center/tools/supervision/cc-external-probe.sh
```

| Code | Sortie | Signification |
|---|---|---|
| `0` | `EXTERNAL_PROBE_UP probe=… target=… status=200 latencyMs=… heartbeat=… manifest=…` | sonde exécutée et cible conforme |
| `0` | `EXTERNAL_PROBE_DOWN probe=… target=… status=… error=… heartbeat=SKIPPED manifest=…` | sonde exécutée, cible indisponible (`TIMEOUT`, `CONNECTION_FAILED`, `CURL_FAILED`, `HTTP_STATUS`) |
| `2` | `EXTERNAL_PROBE_FAILED code=… exit=2` | configuration ou écriture en échec (`STATUS_DIR_MISSING`, `PROBE_ID_INVALID`, `TIMEOUT_INVALID`, `EXPECTED_STATUS_INVALID`, `KEEP_COUNT_INVALID`, `INVALID_TARGET`, `INVALID_HEARTBEAT_URL`, `STATUS_DIR_UNWRITABLE`, `MANIFEST_WRITE_FAILED`) |

Le manifeste écrit contient : `runId`, `probeId`, `checkedAt`, `finishedAt`, `status` (`UP|DOWN`), `httpStatus`, `latencyMs`, `errorCode`, `target` (sans identifiants, requête ni fragment), `heartbeatStatus` (`OK|FAILED|SKIPPED|DISABLED`). Il ne contient jamais l'URL complète avec requête, ni l'URL du chien de garde. Les manifestes mal formés ou de statut inconnu sont ignorés par le backend.

Vérifier le dernier relevé et l'API :

```bash
ls -l /var/lib/authority-cc/ops-status/external-probe-*.json | tail -5
cat "$(ls -t /var/lib/authority-cc/ops-status/external-probe-*.json | head -1)"
curl -fsS --cookie "$SESSION" https://<domaine-public>/control/v1/operator/external-supervision/status
```

## 4. Chien de garde et hôte distinct

- Le chien de garde (`CC_EXTERNAL_HEARTBEAT_URL`) doit être un service de surveillance externe (dead-man switch) : il alerte lorsqu'il ne reçoit plus de ping. La sonde ne le pingue **que** si la cible est `UP` ; un passage `DOWN` arrête les pings et déclenche l'alerte externe.
- La sonde exécutée sur le même hôte que le backend ne détecte pas une interruption complète de l'hôte (panne, coupure réseau, arrêt de la machine) : pour couvrir ce cas, déployer le script sur un **hôte distinct** ou un service de sonde externe, ou s'appuyer sur une supervision réseau externe (Prometheus blackbox, givre réseau, sonde HTTPS tierce). Le choix et le coût de cette supervision restent à la charge du propriétaire.
- Le chien de garde externe doit être hébergé hors de l'hôte supervisé, avec une alerte vers un canal indépendant (e-mail, chat, astreinte).
- Le timer `cc-external-probe.timer` a `Persistent=false` : après un arrêt de l'hôte, le relevé suivant arrivera au prochain minuteur ; l'état `STALE` puis `MISSING` couvre l'intervalle.

## 5. Conduite en cas d'alerte

| Signal | Vérifier | Action |
|---|---|---|
| `SLO_EXTERNAL_PROBE_DOWN` (CRITICAL) | `journalctl -u cc-external-probe.service`, URL publique depuis un poste externe, état du backend/proxy/TLS, pare-feu | rétablir le service ; exporter le relevé `errorCode` ; si `HTTP_STATUS` vérifier proxy/TLS ; si `CONNECTION_FAILED`/`TIMEOUT` vérifier DNS/réseau/pare-feu ; une fois `UP`, l'alerte disparaît au relevé suivant |
| `SLO_EXTERNAL_PROBE_STALE` (WARN) | `systemctl status cc-external-probe.timer`, dernier fichier manifeste, horloge de l'hôte | réactiver le timer, corriger l'horloge ou les droits du répertoire ; vérifier aussi que le chien de garde externe n'a pas déjà alerté |
| `SLO_EXTERNAL_PROBE_MISSING` (WARN) | `CC_EXTERNAL_STATUS_DIR` vs `CC_SLO_STATUS_DIR`, existence du répertoire et des droits `authority-cc`, `CC_EXTERNAL_SUPERVISION_REQUIRED` | installer ou relancer la sonde ; vérifier l'écriture d'un manifeste |
| Chien de garde externe en alerte | hôte de la sonde, timer systemd, réseau sortant | traiter comme un incident de supervision ; la sonde n'a pas pu joindre la cible ou ne s'exécute plus |

## 6. Sécurité et limites

- La sonde n'écrit que dans `CC_EXTERNAL_STATUS_DIR` (`ReadWritePaths`), avec `UMask=0077`, fichier temporaire en mode `0600` puis renommage atomique ; elle n'accède ni à la base ni aux secrets du Control Center.
- Ne jamais placer de jeton ou de secret dans `CC_EXTERNAL_PROBE_URL` : la requête n'est pas conservée, mais l'URL elle-même peut apparaître dans la configuration de l'hôte. Utiliser l'endpoint public `/control/v1/health` sans authentification.
- L'URL du chien de garde peut contenir un identifiant secret propre au service externe : elle n'est jamais journalisée ni écrite dans un manifeste, mais reste lisible dans `/etc/authority-cc/external-probe.env` (protéger ce fichier en `0640` ou `0600`).
- La sonde ne remplace pas une supervision Prometheus/Grafana ni une supervision réseau externe : elle fournit un signal out-of-process et des relevés exploitables par l'API SLO, la console et les jauges.
- Les relevés sont des fichiers locaux non signés : un accès en écriture au répertoire de statut permettrait de fabriquer un relevé ; limiter les droits du répertoire à `authority-cc` et au backend, et considérer le répertoire comme une donnée d'exploitation (sauvegarde/archivage non requis).
