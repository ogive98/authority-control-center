# CC-ADR-001 — Stack du Control Center : Angular + Spring Boot

- Statut : Accepted
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : architecture, outillage, UX technique

## Contexte
Le pack de cadrage cible Angular + Spring Boot pour un modular monolith DDD/hexagonal. Une verticale 1 a été construite en NestJS/Next.js/Prisma pendant la même journée, avant réception du pack ; elle a été testée localement (30 assertions e2e) mais ne correspond pas à la cible. Le socle AUTHORITY PRO est déjà en Spring Boot 4.1.2 / Java 21 / Angular 22.3.2.

## Décision
Le Control Center est développé en **Angular + Spring Boot (Java 21)**, modular monolith, DDD, architecture hexagonale, PostgreSQL administratif dédié, migrations Flyway, tests ArchUnit, contrat OpenAPI versionné. Les versions suivent celles du socle AUTHORITY PRO (cohérence d'outillage). Le projet est une application indépendante ; il n'est ni un module ni un fork d'AUTHORITY PRO.

Éléments explicitement exclus : NestJS/Next.js/Prisma, reprise ou traduction de la verticale TS en tant que code source.

## Options considérées
1. Conserver NestJS/Next.js/Prisma (verticale existante) — rejetée par le propriétaire.
2. **Angular + Spring Boot** — retenue.
3. Stack TS en prototype et Spring uniquement en cible — rejetée.

## Conséquences
- Positives : alignement sur le socle et le pack, un seul écosystème back, outillage de sécurité/qualité identique (gitleaks, Trivy, SBOM, Spotless, JaCoCo).
- Négatives : la verticale TS n'est pas réutilisable ; le délai de première tranche augmente.
- Risques : voir `RISK-REGISTER.md` R-11, R-17.
- Coûts opérationnels : deux projets Java (authority-pro et CC) à outiller séparément ; JDK 21 à provisionner.

## Sécurité et données
Aucun accès direct aux bases métier ; base administrative dédiée au CC.

## Compatibilité et migration
Aucune migration de code. Le dépôt CC est un projet séparé (emplacement/nom à valider en Gate 1).

## Validation
Gate 3 : build reproductible, CI verte, auth/authz serveur, audit, health, déploiement test indépendant.
