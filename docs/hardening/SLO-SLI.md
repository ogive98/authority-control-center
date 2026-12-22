# SLO / SLI — Control Center (Gate 6)

- **Date d'approbation** : 2026-12-19 (cibles proposées, approuvées par le propriétaire — CC-ADR-016, D-L10-07)
- **Périmètre** : service Control Center en production (API `/control/v1`, console opérateur), pour toutes les éditions AUTHORITY.
- **Statut** : cibles retenues ; la mesure en continu (tableau de bord, alerte) n'est pas encore en place. Les mesures de ce lot sont ponctuelles ([`LOAD-TEST.md`](LOAD-TEST.md), [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md)).

## 1. Indicateurs (SLI)

| SLI | Définition | Mesure actuelle |
|---|---|---|
| Disponibilité | Part du temps où `GET /control/v1/health` répond `200` | Contrôle de santé de l'hôte ou du proxy |
| Latence de connexion opérateur | Durée de `POST /control/v1/operator/auth/login` (mot de passe correct) | `tools/gate6/load.mjs`, scénario `login` |
| Latence de battement signé | Durée de `POST /control/v1/installations/heartbeat` (signature Ed25519 valide) | `tools/gate6/load.mjs`, scénario `heartbeat` |
| Latence de retrait de licence | Durée de `GET /control/v1/installations/current/license` (signature Ed25519 valide) | `tools/gate6/load.mjs`, scénario `license` |
| Fraîcheur de sauvegarde | Âge de la dernière sauvegarde dont l'empreinte est vérifiée | Journal de `tools/backup/cc-backup.sh` |
| Durée de restauration | Temps entre le début d'une restauration et un service qui authentifie et sert une licence identique | `tools/gate6/restore-rollback-test.mjs` |

## 2. Objectifs (SLO)

| Service | Indicateur | Cible |
|---|---|---|
| API Control Center | Disponibilité mensuelle | ≥ 99,5 % du mois (environ 3 h 39 min d'indisponibilité autorisée) |
| Connexion opérateur | p95 | < 2 s |
| Battement signé (agent) | p95 | < 500 ms |
| Retrait de licence (agent) | p95 | < 300 ms |
| Sauvegarde | Fréquence | quotidienne (perte de données maximale : 24 h) |
| Restauration | Délai | < 4 h |

### Conditions de mesure des latences

- Les cibles de latence s'appliquent à la **charge nominale : 10 requêtes simultanées au plus par type de requête**, mesurées côté client, réseau local, base PostgreSQL dédiée.
- La chaîne d'audit impose un ordre total aux écritures auditées (verrou adviser de transaction). Au-delà de la charge nominale, les requêtes attendent leur tour : la latence augmente sans erreur. Voir [`LOAD-TEST.md`](LOAD-TEST.md).
- La connexion opérateur inclut le hachage du mot de passe (BCrypt, coût 12) ; c'est le scénario le plus coûteux du service.

## 3. Budgets d'erreur et conduite à tenir

| SLO | Budget sur 28 jours | En cas de dépassement |
|---|---|---|
| Disponibilité 99,5 % | 3 h 21 min | Incident ; analyse dans [`../runbooks/INCIDENT-RESPONSE.md`](../runbooks/INCIDENT-RESPONSE.md) |
| Latences | 5 % des requêtes au-delà de la cible, sur un test de charge nominal | Reprise du test de charge ; si la cible reste dépassée à charge nominale, incident de performance |
| Sauvegarde quotidienne | 1 sauvegarde manquante | Sauvegarde immédiate, puis vérification de l'ordonnanceur |
| Restauration | Aucun exercice de plus de 90 jours | Nouvel exercice de restauration et de retour arrière |

## 4. Résultats de référence (2026-12-19) et rejeu post-remédiation (2026-12-22)

Mesures sur le poste de développement (12 processeurs, 8 Go de mémoire, générateur de charge, serveur et base sur la même machine) — [`LOAD-TEST.md`](LOAD-TEST.md) :

| Indicateur | Référence 2026-12-19 (10 simultanées) | Rejeu 2026-12-22 (10 simultanées) | Cible |
|---|---|---|---|
| Connexion opérateur p95 | 437 ms | 651 ms | < 2 s |
| Battement signé p95 | 180 ms | 282 ms | < 500 ms |
| Retrait de licence p95 | 48 ms | 72 ms | < 300 ms |
| Erreurs | 0 | 0 | 0 |
| Restauration et retour arrière | 15 s | 18 s | < 4 h |

Les deux rejeux respectent les cibles ; la variance entre rejeux est liée au poste local partagé. Le rejeu 2026-12-22 est postérieur à la remédiation CC-ADR-020 (Spring Boot 4.1.4, Angular paresseux 22.3.4, PostgreSQL 16.16, projections SQL explicites, limites mémoire). Voir [`REMEDIATION-2026-12-22.md`](REMEDIATION-2026-12-22.md) et [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md).

La première mesure en production devra être refaite depuis l'extérieur, à charge nominale, pour confirmer ces valeurs.
