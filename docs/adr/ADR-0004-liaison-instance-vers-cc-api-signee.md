# ADR-0004 — Liaison instance → Control Center par API signée sortante

- **Date** : 2026-12-17
- **Statut** : ACCEPTED (propriétaire)
- **Contexte** : le CC est hébergé et doit piloter des instances AUTHORITY desktop hybrides (pas de port entrant) et en ligne, sans accès SQL aux bases métier.

## Décision

1. **Sens unique : l'instance appelle le CC** en HTTPS sortant ; aucun port entrant n'est requis côté client. Le CC ne contacte jamais l'instance.
2. Le contrat minimal exposé par le CC (versionné, `/v1`) comprend : enrôlement par jeton à usage unique (haché, expirant), `heartbeat` signé (identité propre à l'installation, non partagée entre agents), `license/current` (retourne le document signé ou son statut), révocation, et catalogue modules/entitlements en lecture.
3. Chaque requête est **signée** par la clé de l'installation, horodatée, avec nonce/anti-rejeu et idempotency key sur les commandes ; tolérance de dérive d'horloge bornée.
4. **Aucun accès SQL** aux bases AUTHORITY ; **aucun shell distant** ; aucune commande arbitraire. Les opérations à effet sont des objets `operation` avec états explicites (créée, en attente, autorisée, envoyée, reçue, exécutée, réussie, échouée, expirée, annulée).
5. Mode hors-ligne sûr : pas d'exécution de commande expirée, file locale bornée, dernière synchronisation affichée comme stale.
6. L'agent réside dans le socle AUTHORITY (module de liaison) ; son ajout au dépôt `authority` fera l'objet d'une autorisation explicite et d'un lot dédié.

## Conséquences

- Le contrat de la verticale TS (`/api/agent/v1/{license/public-key,enroll,heartbeat,license/current}`) sert de base de spécification, à porter en Spring/Angular côté CC et en NestJS côté instance.
- Tests obligatoires : autorisation négative, rejeu, révocation, scope de l'installation, offline/reconnect.
- Le realm opérateur du CC (MFA, sessions, audit) est distinct des identités métier AUTHORITY.
