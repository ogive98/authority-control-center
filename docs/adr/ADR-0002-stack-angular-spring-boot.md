# ADR-0002 — Stack du Control Center AUTHORITY : Angular + Spring Boot

- **Date** : 2026-12-17
- **Statut** : ACCEPTED (propriétaire)
- **Contexte** : le pack PRO et la décision du 2026-12-17 pour AUTHORITY PRO retiennent Angular + Spring Boot. AUTHORITY (legacy) est en NestJS/Next, mais le CC est une application indépendante.

## Décision

- **Backend** : Java 21 + Spring Boot, modular monolith, DDD + architecture hexagonale, ArchUnit, Flyway, PostgreSQL dédié (`authority_control_center`), OpenAPI versionné, Spring Security (sessions opérateur, MFA), audit chaîné.
- **Frontend** : Angular, architecture par domaines lazy-loaded, design system partagé, FR/EN/IT/AR avec RTL.
- La verticale TS (`Documents\Authority Control Center`, gelée) et le realm `super-admin` extrait (NestJS/Next) ne sont **pas réutilisés en code** : ils restent la référence fonctionnelle et le catalogue des règles métier à porter (auth TOTP/passkeys/clés de secours, licences, audit, modules, etc.).

## Conséquences

- Le coût de portage est accepté : chaque capacité extraite doit être spécifiée puis réimplémentée et testée côté Spring/Angular.
- Les preuves e2e de la verticale TS (contrat agent, chaîne audit, crypto) décrivent le comportement attendu mais ne sont pas des tests réutilisables tels quels.
- Une CI avec jobs documentation, frontend, backend, migrations et sécurité (gitleaks/Trivy/SBOM) est requise dès l'ossature (lot L2).
