# CC-ADR-005 — Identité opérateur du Control Center : autonome, sans fédération IAM

- Statut : Accepted (Gate 1 validé le 2026-12-17)
- Date : 2026-12-17
- Décideurs : propriétaire + sécurité
- Domaines concernés : identité, accès, audit

## Contexte
Le pack propose OIDC/OAuth2 + MFA + RBAC/ABAC + 10 profils, et DEC-009 envisage de réutiliser/fédérer l'identité existante. Or l'audit constate : le socle AUTHORITY PRO n'a ni MFA/TOTP, ni OIDC, ni API HTTP d'administration (ADR-0019–0021), ni rôle plateforme ; l'identité y est orientée tenants. Le super-admin legacy a été retiré de l'ERP (commit `5a85efe`). Le pilote est mono-opérateur.

## Décision
- Le CC possède son propre magasin d'opérateurs dans sa base administrative dédiée.
- Authentification locale : mot de passe (hachage fort) + MFA TOTP + clés de secours à usage unique + step-up TOTP pour les actions sensibles ; sessions révocables, plafonnées, TTL court.
- **Pas de fédération** avec l'identité des tenants AUTHORITY PRO au pilote ; aucun accès aux données clients ; pas d'impersonation.
- Le modèle de données prévoit dès le squelette rôles, permissions, politiques et séparation demandeur/approbateur/exécutant, sans activer tous les profils au pilote.
- Amorçage de l'opérateur par CLI gardée (patron `LocalOperatorProvisioner`), pas de compte par défaut.
- OIDC évalué ultérieurement (hors pilote).

## Options considérées
1. **IAM opérateur autonome** — proposée.
2. Fédérer l'identité AUTHORITY PRO — impossible sans MFA/rôles plateforme et contraire à ADR-0003/0019.
3. OIDC externe dès le pilote — surdimensionné, coût et dépendance.

## Conséquences
- Positives : indépendance, périmètre maîtrisé, pas de second IAM contradictoire sur les données client.
- Négatives : deux systèmes d'identité distincts (opérateurs CC ≠ utilisateurs ERP) à assumer explicitement.
- Risques : R-05 (mono-opérateur), R-12 (secrets).
- Coûts opérationnels : gestion des clés de secours et des révocations.

## Sécurité et données
Secrets TOTP chiffrés au repos, clés de secours hachées (argon2id), codes à usage unique avec rotation ; audit de toutes les connexions/échecs/récupérations.

## Compatibilité et migration
Aucune donnée d'identité importée du legacy ou d'AUTHORITY PRO.

## Validation
Tests : MFA obligatoire, step-up, révocation de session, clés de secours, refus d'accès négatif, aucune donnée client accessible.
