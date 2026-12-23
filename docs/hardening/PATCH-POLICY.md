# POLITIQUE DE CORRECTIFS ET DE DÉPENDANCES — Control Center

- **Date** : 2026-12-22
- **Décision** : [CC-ADR-020](../adr/CC-ADR-020-dependances-performance-gouvernance-correctifs.md)
- **Portée** : dépendances Maven, npm, images Docker, GitHub Actions et PostgreSQL du Control Center. Aucune exécution sur la production : toute vérification se fait sur base jetable et conteneur dédié.

## 1. Cadence

| Moment | Action | Responsable |
|---|---|---|
| Chaque lundi | Dependabot ouvre les PR groupées minor/patch (Maven, npm, Docker backend/frontend, docker-compose, GitHub Actions), limite de 5 PR par écosystème | Dependabot |
| Chaque semaine | Revue des PR Dependabot et des alertes de sécurité ; fusion après preuves locales ci-dessous | Mainteneur |
| Chaque mois | Revue de version des composants structurants (Spring Boot, Angular, Node.js, PostgreSQL, images de base) et des avis `spring.io/security`, `angular.dev`, `nodejs.org`, `postgresql.org/support/security` | Mainteneur |
| Chaque trimestre | Rejeu des exercices de restauration / retour arrière et de charge ([`LOAD-TEST.md`](LOAD-TEST.md), [`RESTORE-AND-ROLLBACK-TEST.md`](RESTORE-AND-ROLLBACK-TEST.md)) | Mainteneur |
| Immédiat | Correctif de sécurité critique ou élevée : branche dédiée, tests complets, fusion et déploiement selon [`../runbooks/RELEASE-ROLLBACK.md`](../runbooks/RELEASE-ROLLBACK.md) | Mainteneur |

## 2. Versions épinglées

- **Backend** : Spring Boot `4.1.4`, Java 21, Maven Wrapper 3.9.16 ; images `maven:3.9.16-eclipse-temurin-21` et `eclipse-temurin:21.0.13.1_2-jre` (le runtime applique les mises à jour de sécurité Ubuntu par `apt-get upgrade` et retire le binaire `pebble` non utilisé). Le stage de build Docker utilise le Maven 3.9.16 de l'image de base (même version que le wrapper) plutôt qu'un re-téléchargement via `./mvnw` dans le conteneur.
- **Frontend** : Angular framework et `@angular/compiler-cli` `22.3.4`, `@angular/cli` et `@angular/build` `22.3.2` (dernière version publiée de ces paquets), TypeScript `~6.0.2` ; images `node:24.24-alpine`, `nginx:1.31.11-alpine` (le runtime applique `apk upgrade --no-cache`). Node.js d'outillage `24.24.0` (`.nvmrc`, `engines.node` `>=24.24.0 <25`, CI).
- **Base** : `postgres:16.16-alpine` dans `docker-compose.yml` et dans le service PostgreSQL de la CI.
- Les tags flottants (`postgres:16-alpine`, `node:24-alpine`, etc.) sont proscrits pour les composants de la pile ; un tag flottant ne doit pas être réintroduit sans décision tracée.

## 3. Contrôles automatiques

| Contrôle | Où | Blocage |
|---|---|---|
| gitleaks (historique Git et arborescence) | job `security` | échec du job |
| Trivy système de fichiers (`vuln`, HIGH/CRITICAL corrigeables) | job `security` | `exit-code: '1'`, `ignore-unfixed: true`, `.github/security/trivyignore` |
| Trivy images backend et frontend (HIGH/CRITICAL corrigeables) | job `images` | `exit-code: '1'`, `ignore-unfixed: true`, même `trivyignore` |
| SBOM CycloneDX | job `security` | artefact `sbom-cyclonedx`, rétention 90 jours |
| Dependabot | `.github/dependabot.yml` | PR hebdomadaires groupées ; les montées majeures et les montées mineures structurantes (Spring Boot, Maven Wrapper, Java/Temurin, Node, PostgreSQL, TypeScript, Maven d'image) sont ignorées par Dependabot et relevées à la revue mensuelle |
| Tests backend, build frontend, qualification des migrations | jobs `backend`, `frontend`, `migrations` | échec du job |

La CI distante GitHub Actions a été exécutée et validée le 2026-12-22 : run `51070967676` sur le commit `231ff41`, 6/6 jobs verts (`documentation`, `frontend`, `security`, `backend`, `migrations`, `images`), preuve `gh run view`. Toute évolution ultérieure doit être constatée verte par `gh run view` avant revendication ; les commandes locales équivalentes sont dans le §5.

## 4. Critères de fusion d'une PR de dépendance

1. Le changement de version est isolé et justifié (avis de sécurité ou note de version amont).
2. Preuves locales vertes : tests backend, build frontend, `node tools/check-docs.mjs`, `docker compose config -q`.
3. Pour toute modification de dépendance backend d'exécution ou de socle : suites E2E sur base jetable (`tools/gate6/e2e.mjs`, `identity-e2e.mjs`, `marketplace-e2e.mjs`, `support-e2e.mjs`) et qualification des migrations (`MigrationQualificationTest`) sur PostgreSQL épinglé. Une dépendance de test (`scope test`, par exemple ArchUnit) est couverte par les tests backend et la CI verte.
4. Pour toute modification d'image ou de configuration de build : `docker build` des deux images et scans Trivy locaux (ou rejeu du job `images` une fois la CI rétablie).
5. Pour Spring Boot, Angular, PostgreSQL ou Node.js : rejeu du test de restauration / retour arrière et du test de charge avant fusion d'une montée mineure structurante.
6. Aucun secret dans le diff ; pas de modification des migrations V1–V11 déjà livrées ; pas de test sur la production.

## 5. Commandes de preuve locales

```bash
# Backend
cd backend && ./mvnw -B test && ./mvnw -B -DskipTests package && cd ..

# Frontend (Node.js 24.24.0 requis par engines ; un Node plus ancien produit EBADENGINE)
cd frontend && npm ci --no-audit --no-fund && npm run build && cd ..

# Documentation et configuration
node tools/check-docs.mjs
docker compose config -q

# Base jetable PostgreSQL 16.16 (port 5441, jamais la production)
docker run -d --name cc-gate6-pg -e POSTGRES_PASSWORD=gate6-disposable -p 127.0.0.1:5441:5432 postgres:16.16-alpine
node tools/gate6/e2e.mjs
node tools/gate6/identity-e2e.mjs
node tools/gate6/marketplace-e2e.mjs
node tools/gate6/support-e2e.mjs
node tools/gate6/restore-rollback-test.mjs
node tools/gate6/load.mjs

# Images et scans (équivalent local du job images)
docker build -t authority-control-center-backend:ci ./backend
docker build -t authority-control-center-frontend:ci ./frontend
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v "$PWD/.github/security/trivyignore:/.trivyignore:ro" \
  aquasec/trivy image --severity CRITICAL,HIGH --ignore-unfixed --exit-code 1 --ignorefile /.trivyignore authority-control-center-backend:ci
docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v "$PWD/.github/security/trivyignore:/.trivyignore:ro" \
  aquasec/trivy image --severity CRITICAL,HIGH --ignore-unfixed --exit-code 1 --ignorefile /.trivyignore authority-control-center-frontend:ci
```

La qualification des migrations se rejoue avec une base jetable par `CC_CI_DB_URL`, `CC_CI_DB_USER=cc_migrator`, `CC_CI_DB_PASSWORD` et `CC_CI_APP_DB_PASSWORD` (voir `.github/workflows/ci.yml`, job `migrations`).

## 6. Cas particuliers

- **Angular CLI/build** : ne pas forcer une version publiée uniquement pour le framework ; aligner `@angular/cli`/`@angular/build` sur la dernière version disponible et `@angular/compiler-cli` sur le framework.
- **PostgreSQL** : les correctifs mineurs de la branche 16 sont appliqués sans changement de schéma applicatif ; après toute montée d'image, rejouer les migrations V1–V11 et `MigrationQualificationTest` sur une base neuve.
- **Node.js** : utilisé uniquement pour le build et l'outillage ; ne pas ajouter de runtime Node en production. Mettre à jour `.nvmrc`, `engines.node`, les deux images `node:*` et les jobs CI simultanément.
- **Secrets** : jamais dans `.env` versionné, ni dans un fichier suivi, ni dans un log ; gitleaks reste bloquant. Les valeurs de test des scripts `tools/gate6/` sont jetables et exclues de gitleaks (`.gitleaks.toml`).
- **Coffre à secrets** : toujours ouvert (R-12) ; les secrets restent en variables d'environnement et la décision de coffre à références opaques est différée avant l'ouverture multi-opérateurs.
- **Montées hors périmètre Dependabot** : les PR `#1` (PostgreSQL 19), `#2` (Node 26), `#3` (Maven/JDK 27), `#4` (Temurin 24), `#6` (Spring Boot 4.2.1, Maven 3.10.3), `#7` (TypeScript 7, incompatible avec `@angular/build` 22.3.2 qui exige TypeScript `>=6.0 <6.1`) et `#8` (image Maven `3.9-eclipse-temurin-26`, tag flottant et JDK 26 hors socle) ont été refusées le 2026-12-23 : hors socle ou montée structurante sans rejeu complet de la restauration et de la charge. ArchUnit 1.5.1, initialement compris dans `#6`, a été repris seul dans la PR `#9` et fusionné le 2026-12-23 après tests locaux (`132` tests, `0` échec) et CI verte. Les autres montées correspondantes restent soumises à la revue mensuelle et à une décision tracée ; l'image Maven `3.9.16-eclipse-temurin-21` est ignorée par Dependabot en raison du suffixe de JDK épinglé.
