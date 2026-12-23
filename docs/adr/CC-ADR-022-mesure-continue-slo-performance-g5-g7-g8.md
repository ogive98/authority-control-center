# CC-ADR-022 — Mesure continue des SLO et performance différée (G5, G7, G8)

- **Statut** : Accepted (owner-delegated, 2026-12-23)
- **Contexte** : lot L12 post-Gate 6, suite de CC-ADR-016 (SLO/SLI approuvés, mesure ponctuelle) et CC-ADR-020 (remédiation performance différée).
- **Décideur** : propriétaire, par mandat « Mesure continue des SLO (tableau de bord/alerte) et performance différée G5/G7/G8 » ; conception et preuves owner-delegated sur bases jetables.

## Contexte

Les cibles SLO/SLI de `docs/hardening/SLO-SLI.md` étaient approuvées (CC-ADR-016, D-L10-07) mais mesurées ponctuellement par les scripts de charge et de restauration. Le lot L12 rend la mesure **continue** : échantillonnage du trafic réel, agrégats persistés, API de lecture, tableau de bord opérateur et alertes journalisées sans attendre l'ouverture de la console. Trois propositions de performance différées au lot L10 sont traitées : G5 (détection de changements angulaire), G7 (threads virtuels Java), G8 (rendu différé, défilement virtuel, ETag conditionnel).

## Décisions

### D-L12-01 — Échantillonnage et stockage additif par minute

- Filtre servlet `SloSamplingFilter` (après la chaîne de sécurité), limité aux 4 SLI : `health` (`GET /control/v1/health`), `login` (`POST /control/v1/operator/auth/login`), `heartbeat` (`POST /control/v1/installations/heartbeat`), `license` (`GET /control/v1/installations/current/license`). Les autres routes ne sont pas échantillonnées.
- Comptage : 2xx = succès (latence, max), 5xx et 429 = erreur (comptée sans latence), autres 4xx ignorés (un échec de mot de passe ou un refus de signature n'est pas une indisponibilité du service).
- Accumulation en mémoire par minute dans `SloRecorder` (histogramme à 9 bornes `{50, 100, 200, 300, 500, 1000, 2000, 5000, 10000}` ms + `le_inf`, `max_ms`), vidée par `SloFlushScheduler` (défaut 30 s, `CC_SLO_FLUSH_INTERVAL_MS`) vers `cc_slo_minute` (V13) en **upsert additif** (`ON CONFLICT (bucket_start, endpoint) DO UPDATE`, compteurs sommés, `max_ms` = greatest). La minute en cours est vidée sans perte : les vagues suivantes ajoutent leurs incréments. Échec de vidage : les échantillons restent en mémoire et sont rejoués au tick suivant (pas de perte silencieuse). Vidage final à l'arrêt (`@PreDestroy`).
- Rétention : purge des lignes de plus de 35 jours (`CC_SLO_RETENTION_DAYS`) à chaque vidage.
- Percentiles **conservateurs** : plus petite borne supérieure de bucket couvrant le rang visé (ex. p95 = 50 ms si toutes les mesures ≤ 50 ms ; borne `le_inf` = `max_ms`). Un p95 conservateur ne sous-estime jamais la latence réelle.

### D-L12-02 — API de lecture et tableau de bord

- `GET /control/v1/operator/slo/overview?window=1h|24h|7d|28d` (défaut `24h`, fenêtre inconnue → `400 CC.VALIDATION_FAILED`), session opérateur avec permission `read`. Réponse `SloOverview` : fenêtre et pas (`1m`, `10m`, `1h`, `6h`), cibles, disponibilité (échantillons, erreurs, %, budget d'erreur restant), latences par endpoint (p50/p95/p99/max, requêtes, erreurs, statut), série par pas (agrégats base + mémoire, sans double compte), statuts sauvegarde et restauration, alertes.
- Statuts : `OK`, `WARN`, `BREACH`, `MISSING`, `NOT_CONFIGURED`, `NO_DATA`. Disponibilité : `BREACH` si < cible, `WARN` si budget restant < 25 %. Latence : `BREACH` si p95 > cible, `WARN` si > 80 % de la cible.
- Console : route paresseuse `/slo` (page `SloPage`), cartes KPI, liste d'alertes, séries en barres par pas et détail des latences (chargés par `@defer (on viewport)`), sélecteur de fenêtre et actualisation.

### D-L12-03 — Alertes et statuts d'exploitation

- Codes d'alerte : `SLO_NO_DATA` (aucun échantillon santé depuis `PT10M`), `SLO_AVAILABILITY_BREACH` (CRITICAL), `SLO_AVAILABILITY_BUDGET_LOW`, `SLO_LATENCY_BREACH`, `SLO_BACKUP_MISSING`, `SLO_BACKUP_STALE` (WARN > max 24 h, CRITICAL > 48 h), `SLO_RESTORE_NOT_MEASURED` (INFO), `SLO_RESTORE_STALE` (> 90 jours), `SLO_RESTORE_SLOW` (> 4 h).
- `SloAlertMonitor` évalue périodiquement (`CC_SLO_EVALUATE_INTERVAL_MS`, défaut 60 s) et journalise `SLO_ALERT <CODE> <sujet> <message>` à chaque changement (ERROR si CRITICAL, WARN sinon), sans attendre l'ouverture de la console ; la disparition complète est journalisée `SLO_ALERTS_CLEARED`. Déduplication par signature des alertes.
- Les manifestes d'exploitation sont des **fichiers JSON non secrets** lus dans `CC_SLO_STATUS_DIR` (optionnel, non configuré = statut `NOT_CONFIGURED`, aucune alerte) : `cc-backup-*.json` écrit par `tools/backup/cc-backup.sh` (`createdAt` au format `yyyyMMdd'T'HHmmss'Z'`, `schemaVersion`, `file`) et `restore-*.json` écrit par `tools/backup/cc-restore.sh` (`completedAt`, `durationSeconds`, `database`, `file`). Lecture bornée (200 fichiers, 64 Ko par fichier), fichiers malformés ignorés, le plus récent valide fait foi. Aucune écriture du Control Center dans ce répertoire.

### D-L12-04 — G5 : détection `OnPush` partout

Tous les composants Angular (21) déclarent `ChangeDetectionStrategy.OnPush`. L'application est zoneless et pilotée par signaux ; aucun composant ne dépend d'une détection implicite. Aucune régression fonctionnelle attendue.

### D-L12-05 — G7 : threads virtuels Java en option, pas par défaut

`spring.threads.virtual.enabled` est piloté par `CC_VIRTUAL_THREADS` (défaut `false`) ; `tools/gate6/load.mjs` accepte `CC_GATE6_VIRTUAL_THREADS=true` et trace le mode dans son JSON final. A/B exécuté le 2026-12-23 sur base jetable (12 processeurs, 8 Go, générateur/serveur/base sur la même machine), 6/6 dans les deux modes, 0 erreur :

| p95 (10 simultanées) | Plateforme | Threads virtuels | Cible |
|---|---|---|---|
| Connexion opérateur | 610 ms | 401 ms | < 2 s |
| Battement signé | 255 ms | 233 ms | < 500 ms |
| Retrait de licence | 53 ms | 52 ms | < 300 ms |
| Lecture `/me` | 13 ms | 12 ms | — |

Gain modeste et dans la variance du poste (à 50 simultanées, battement p95 672 ms en plateforme contre 770 ms en virtuel) ; le coût BCrypt domine la connexion. **Décision : option opt-in** (`CC_VIRTUAL_THREADS=true`), valeur par défaut inchangée ; réévaluation sur une charge de production réelle.

### D-L12-06 — G8 : `@defer` ciblé et ETag conditionnel, défilement virtuel rejeté

- Blocs lourds sous la ligne de flottaison chargés par `@defer (on viewport)` avec placeholder (page SLO : séries et tableau de détail ; page Supervision : activité des commandes 7 jours et historique des opérations).
- ETag conditionnel (`ShallowEtagHeaderFilter`) limité à deux lectures stables : `GET /control/v1/operator/editions` et `GET /control/v1/operator/me` → `304 Not Modified` sur `If-None-Match`. Les réponses dynamiques (SLO, supervision, listes) n'émettent pas d'ETag.
- Défilement virtuel **rejeté** : les listes sont paginées par curseur avec `limit` plafonné (25/50/100) ; un défilement virtuel imposerait des fenêtres non bornées sans besoin démontré.

## Conséquences

- La mesure continue est active sur le trafic réel pour les 4 SLI ; le tableau de bord et le journal d'alertes ne nécessitent aucun outil externe.
- La disponibilité mesurée est celle de la **sonde de santé reçue par le service** ; un arrêt complet du processus (aucune requête reçue) est détecté par `SLO_NO_DATA`, pas compté comme des échecs externes. Une supervision externe reste recommandée en production (voir `RISK-REGISTER.md`, R-23).
- Un déploiement multi-instances partage `cc_slo_minute` par upsert additif ; les compteurs restent cohérents (somme), les percentiles sont agrégés par bucket (pas d'exactitude inter-instances).
- Les manifestes de sauvegarde/restauration ne sont produits que si `CC_SLO_STATUS_DIR` est configuré côté script **et** côté serveur ; sans cela, statut `NOT_CONFIGURED` sans alerte.
- Aucune nouvelle dépendance ; migration V13 additive (`cc_slo_minute`), réversible par restauration de sauvegarde préalable.

## Preuves (2026-12-23, bases jetables)

- `tools/gate6/slo-e2e.mjs` : **46/46** — échantillonnage, agrégats V13, API 4 fenêtres, 400 fenêtre inconnue, alertes latence forcées par cibles 1 ms, journal `SLO_ALERT`, manifestes sauvegarde/restauration (OK, BREACH, CRITICAL), cumul additif sans double compte, purge de rétention 35 jours, ETag 200→304 sur `editions` et `me`, absence d'ETag sur l'overview SLO.
- Tests unitaires SLO (math, recorder, lecteur de manifestes) et ArchitectureTest verts ; `MigrationQualificationTest` (V13) qualifié sur base jetable.
- Charge A/B threads virtuels : `tools/gate6/load.mjs` 6/6 dans les deux modes, 0 erreur (tableau D-L12-05).
- `frontend` : `npm run build` vert, page SLO en chunk paresseux.
