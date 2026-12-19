# TEST DE CHARGE — Gate 6 (lot L10)

- **Date** : 2026-12-19
- **Script** : `tools/gate6/load.mjs` (reproductible, base jetable `authority_cc_gate6_load` du conteneur de test)
- **Environnement** : poste de développement — 12 processeurs, 8 Go de mémoire, Node.js v24.19.0 pour le générateur de charge, Java 21 pour le serveur, PostgreSQL 16 dans un conteneur Docker. Le générateur, le serveur et la base partagent la même machine : les mesures sont pessimistes pour le serveur et ne représentent pas une production séparée.
- **Méthode** : cinq scénarios, chacun à 1, 10 puis 50 requêtes simultanées, après une requête de préchauffage. Les durées sont mesurées côté client. Aucune erreur n'est tolérée.
- **Limitation relevée pour le test** : `CC_AUTH_RATE_LIMIT` est porté à 1 000 000 pour le serveur de test, sinon la limitation par IP (10 requêtes / 60 s) bloquerait le scénario de connexion. Elle est testée à part dans `tools/gate6/e2e.mjs`.

## 1. Scénarios

| Scénario | Requête | Requêtes par niveau | Remarque |
|---|---|---|---|
| `health` | `GET /control/v1/health` | 300 | sans session |
| `login` | `POST /control/v1/operator/auth/login`, mot de passe correct | 60 | hachage BCrypt (coût 12) à chaque requête |
| `heartbeat` | `POST /control/v1/installations/heartbeat`, signature Ed25519 valide | 300 | écriture (télémétrie et audit) |
| `license` | `GET /control/v1/installations/current/license`, signature Ed25519 valide | 300 | lecture et audit |
| `me` | `GET /control/v1/operator/me`, session ouverte | 300 | lecture authentifiée |

## 2. Résultats

| Scénario | Simultanéité | Requêtes | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | débit (req/s) | erreurs |
|---|---|---|---|---|---|---|---|---|
| health | 1 | 300 | 16 | 19 | 19 | 21 | 65,1 | 0 |
| health | 10 | 300 | 5 | 9 | 12 | 12 | 1731,0 | 0 |
| health | 50 | 300 | 27 | 56 | 60 | 60 | 1589,3 | 0 |
| login | 1 | 60 | 248 | 257 | 364 | 364 | 4,0 | 0 |
| login | 10 | 60 | 332 | 437 | 504 | 504 | 27,7 | 0 |
| login | 50 | 60 | 1076 | 1690 | 1715 | 1715 | 29,5 | 0 |
| heartbeat | 1 | 300 | 17 | 31 | 36 | 39 | 53,9 | 0 |
| heartbeat | 10 | 300 | 53 | 180 | 249 | 412 | 136,6 | 0 |
| heartbeat | 50 | 300 | 322 | 498 | 611 | 658 | 143,6 | 0 |
| license | 1 | 300 | 16 | 21 | 27 | 30 | 62,2 | 0 |
| license | 10 | 300 | 40 | 48 | 52 | 53 | 243,4 | 0 |
| license | 50 | 300 | 212 | 305 | 369 | 422 | 228,6 | 0 |
| me | 1 | 300 | 16 | 19 | 20 | 21 | 64,0 | 0 |
| me | 10 | 300 | 6 | 18 | 20 | 20 | 1320,0 | 0 |
| me | 50 | 300 | 21 | 29 | 33 | 38 | 2194,9 | 0 |

## 3. Lecture des résultats

### Cibles à charge nominale (10 simultanées)

| Indicateur | p95 mesuré | Cible | Résultat |
|---|---|---|---|
| Connexion opérateur | 437 ms | < 2 s | conforme |
| Battement signé | 180 ms | < 500 ms | conforme |
| Retrait de licence | 48 ms | < 300 ms | conforme |
| Erreurs | 0 | 0 | conforme |

Les cibles de [`SLO-SLI.md`](SLO-SLI.md) sont respectées à charge nominale, avec une marge de 2 à 6 selon l'indicateur.

### Saturation à 50 simultanées

- Aucune erreur, aucun refus, aucun arrêt : le service reste correct sous saturation.
- Le battement signé passe à 498 ms en p95 (cible : 500 ms) et le retrait de licence à 305 ms (cible : 300 ms) : légèrement au-delà ou à la limite. La connexion opérateur reste conforme (1,69 s).
- **Cause** : chaque écriture auditée prend un verrou adviser de transaction pour enchaîner son empreinte à la précédente. Les écritures passent donc une par une : à 50 simultanées, une requête attend les autres. Le débit se stabilise autour de 140 battements par seconde, tandis que la latence croît avec la file d'attente.
- C'est une propriété voulue (ordre total de l'audit, intégrité détectable), pas une régression.

### Lecture seule

Les lectures non auditées (`health`, `me`) ne passent pas par le verrou : plus de 1 300 requêtes par seconde à 10 simultanées, p95 inférieur à 20 ms.

### Connexion opérateur

Le coût est dominé par le hachage du mot de passe : environ 250 ms par requête seule, 4 par seconde en séquentiel. À 50 simultanées les processeurs sont saturés (p50 1,08 s). La limitation par IP (10 requêtes / 60 s) borne en production le nombre de hachages simultanés demandés par une même adresse.

## 4. Capacité estimée

- Battements signés : environ 140 par seconde en régime saturé sur ce poste. Avec un battement toutes les 5 minutes, cela représente environ 42 000 installations ; à 10 simultanées, charge nominale respectée.
- Connexions opérateur : environ 28 par seconde à 10 simultanées ; le nombre d'opérateurs reste très inférieur.

Ces valeurs servent de référence pour la production : la première mesure en production devra être refaite depuis l'extérieur du serveur, à charge nominale, pour les confirmer.

## 5. Reproduction

```bash
# Conteneur de test jetable requis (port 5441) — aucune exécution sur la production
docker run -d --name cc-gate6-pg -e POSTGRES_PASSWORD=gate6-disposable -p 127.0.0.1:5441:5432 postgres:16-alpine
cd backend && ./mvnw -B -DskipTests package && cd ..
node tools/gate6/load.mjs
```

Variables : `CC_GATE6_LOAD_LEVELS` (défaut `1,10,50`), `CC_GATE6_LOAD_NOMINAL_LEVEL` (défaut `10`), `CC_GATE6_LOAD_DATABASE`.
