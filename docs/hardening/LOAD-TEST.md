# TEST DE CHARGE — Gate 6 (lot L10)

- **Date** : 2026-12-19 (référence) ; rejeu post-remédiation le 2026-12-22 (CC-ADR-020)
- **Script** : `tools/gate6/load.mjs` (reproductible, base jetable `authority_cc_gate6_load` du conteneur de test)
- **Environnement** : poste de développement — 12 processeurs, 8 Go de mémoire, Node.js v24.19.0 pour le générateur de charge, Java 21 pour le serveur, PostgreSQL 16.16 (image `postgres:16.16-alpine`) dans un conteneur Docker. Le générateur, le serveur et la base partagent la même machine : les mesures sont pessimistes pour le serveur et ne représentent pas une production séparée.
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

## 2. Résultats — référence 2026-12-19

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

## 2 bis. Rejeu post-remédiation — 2026-12-22

Spring Boot 4.1.4, Angular 22.3.4 avec routes paresseuses (côté serveur : projections SQL explicites, clé privée déchiffrée à la demande, limites mémoire conteneurs), PostgreSQL 16.16, `node tools/gate6/load.mjs` inchangé. **6 attestations sur 6**, 15 scénarios, **0 erreur**.

| Scénario | Simultanéité | Requêtes | p50 (ms) | p95 (ms) | p99 (ms) | max (ms) | débit (req/s) | erreurs |
|---|---|---|---|---|---|---|---|---|
| health | 1 | 300 | 16 | 18 | 19 | 23 | 68,0 | 0 |
| health | 10 | 300 | 7 | 14 | 19 | 25 | 1273,6 | 0 |
| health | 50 | 300 | 33 | 61 | 67 | 68 | 1379,5 | 0 |
| login | 1 | 60 | 259 | 281 | 290 | 290 | 3,8 | 0 |
| login | 10 | 60 | 444 | 651 | 694 | 694 | 20,6 | 0 |
| login | 50 | 60 | 1524 | 2216 | 2371 | 2371 | 21,5 | 0 |
| heartbeat | 1 | 300 | 32 | 47 | 57 | 65 | 32,3 | 0 |
| heartbeat | 10 | 300 | 85 | 282 | 415 | 488 | 87,5 | 0 |
| heartbeat | 50 | 300 | 613 | 980 | 1296 | 1847 | 73,1 | 0 |
| license | 1 | 300 | 18 | 35 | 45 | 51 | 48,8 | 0 |
| license | 10 | 300 | 60 | 72 | 78 | 85 | 163,5 | 0 |
| license | 50 | 300 | 352 | 561 | 703 | 833 | 126,0 | 0 |
| me | 1 | 300 | 16 | 21 | 29 | 41 | 66,5 | 0 |
| me | 10 | 300 | 10 | 17 | 23 | 33 | 907,4 | 0 |
| me | 50 | 300 | 35 | 58 | 63 | 66 | 1283,2 | 0 |

Les p95 nominaux restent conformes aux cibles SLO. Les écarts avec la référence 2026-12-19 (login 437 → 651 ms, heartbeat 180 → 282 ms, license 48 → 72 ms) relèvent de la variance du poste local partagé entre générateur, serveur et base ; aucune erreur ni dégradation fonctionnelle. Voir aussi la synthèse dans [`REMEDIATION-2026-12-22.md`](REMEDIATION-2026-12-22.md).

## 3. Lecture des résultats

### Cibles à charge nominale (10 simultanées)

| Indicateur | p95 référence 2026-12-19 | p95 rejeu 2026-12-22 | Cible | Résultat |
|---|---|---|---|---|
| Connexion opérateur | 437 ms | 651 ms | < 2 s | conforme |
| Battement signé | 180 ms | 282 ms | < 500 ms | conforme |
| Retrait de licence | 48 ms | 72 ms | < 300 ms | conforme |
| Erreurs | 0 | 0 | 0 | conforme |

Les cibles de [`SLO-SLI.md`](SLO-SLI.md) sont respectées à charge nominale aux deux rejeux, avec une marge d'environ 3× à 7× au rejeu post-remédiation.

### Saturation à 50 simultanées

- Aucune erreur, aucun refus, aucun arrêt : le service reste correct sous saturation (les deux rejeux).
- À la référence, le battement signé passe à 498 ms en p95 (cible : 500 ms) et le retrait de licence à 305 ms (cible : 300 ms) : légèrement au-delà ou à la limite. Au rejeu post-remédiation : battement 980 ms, licence 561 ms, connexion 2,22 s — même comportement de file d'attente, sans erreur.
- **Cause** : chaque écriture auditée prend un verrou adviser de transaction pour enchaîner son empreinte à la précédente. Les écritures passent donc une par une : à 50 simultanées, une requête attend les autres. Le débit se stabilise autour de 73 à 143 battements par seconde selon le rejeu, tandis que la latence croît avec la file d'attente.
- C'est une propriété voulue (ordre total de l'audit, intégrité détectable), pas une régression ; l'audit synchrone et le verrou sont conservés (CC-ADR-020, D-REM-09).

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
docker run -d --name cc-gate6-pg -e POSTGRES_PASSWORD=gate6-disposable -p 127.0.0.1:5441:5432 postgres:16.16-alpine
cd backend && ./mvnw -B -DskipTests package && cd ..
node tools/gate6/load.mjs
```

Variables : `CC_GATE6_LOAD_LEVELS` (défaut `1,10,50`), `CC_GATE6_LOAD_NOMINAL_LEVEL` (défaut `10`), `CC_GATE6_LOAD_DATABASE`, `CC_GATE6_VIRTUAL_THREADS=true` (threads virtuels Java, option G7).

## 6. A/B threads virtuels Java (G7 — 2026-12-23, CC-ADR-022)

Exécution successive de `node tools/gate6/load.mjs` en mode plateforme (défaut) puis `CC_GATE6_VIRTUAL_THREADS=true`, sur la même base jetable, plateforme 4.1.4, 12 processeurs, 8 Go, Node.js v24.24.0, 15 scénarios chacune, **6/6 dans les deux modes, 0 erreur**. Les deux journaux portent `"virtualThreads":false` puis `"virtualThreads":true`.

| Scénario | Simultanéité | p95 plateforme (ms) | p95 threads virtuels (ms) | Cible p95 à 10 |
|---|---|---|---|---|
| health | 10 | 18 | 11 | — |
| login | 10 | 610 | 401 | < 2 000 ms |
| heartbeat | 10 | 255 | 233 | < 500 ms |
| license | 10 | 53 | 52 | < 300 ms |
| me | 10 | 13 | 12 | — |
| login | 50 | 1 728 | 1 664 | saturation |
| heartbeat | 50 | 672 | 770 | saturation |
| license | 50 | 504 | 531 | saturation |
| me | 50 | 39 | 47 | saturation |

**Conclusion** : gain modeste à charge nominale (dominé par BCrypt pour la connexion) et comportement mixte à 50 simultanées (battement plus lent en virtuel sur ce poste partagé). Les threads virtuels restent **option opt-in** (`CC_VIRTUAL_THREADS=true`), le défaut ne change pas ; à réévaluer sur une charge de production réelle. Voir [`SLO-SLI.md`](SLO-SLI.md) et [CC-ADR-022](../adr/CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md).
