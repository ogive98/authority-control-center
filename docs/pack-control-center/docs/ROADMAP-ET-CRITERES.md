# Roadmap et critères de sortie

Les phases sont des jalons de livraison, pas des promesses de calendrier. Chaque phase est indépendante autant que possible et doit être validée avant d'étendre le périmètre.

| Phase | Périmètre | Livrable de sortie |
|---|---|---|
| 0 | Audit | État réel, écarts, risques et preuves |
| 1 | Blueprint | Architecture, contrats, ADR, menace |
| 2 | UX | Navigation, prototype et design system |
| 3 | Squelette | Angular/Spring, CI, auth, audit de base |
| 4 | Vertical slice | Première fonction complète de bout en bout |
| 5 | Clients/tenants/licences | Référentiel et contrats de cycle de vie |
| 6 | Observabilité/Agent | Télémétrie passive puis opérations limitées |
| 7 | Registry/releases | Gouvernance des composants et déploiements |
| 8 | Commander/AI | Supervision des connexions et capacités IA |
| 9 | Commercial/support | Billing, marketplace et support |
| 10 | Production hardening | Sécurité, charge, reprise, runbooks |

## Gate 0 — Audit accepté
- Toutes les capacités existantes sont référencées avec preuves.
- Les contradictions documentaires sont listées.
- Les inconnues sont explicites.
- Aucun changement de code non autorisé.

## Gate 1 — Architecture acceptée
- Frontières Control Plane/Data Plane approuvées.
- Contrats et propriétaires identifiés.
- Modèle de menace validé.
- Choix technologiques justifiés.
- ADR des décisions structurantes acceptés.

## Gate 2 — UX acceptée
- Parcours prioritaires validés.
- Permissions associées aux actions.
- États d'erreur et mode hors ligne définis.
- Responsive, i18n et RTL couverts.

## Gate 3 — Squelette accepté
- Build reproductible.
- CI verte.
- Authentification et autorisation serveur.
- Audit des actions d'administration.
- Health checks.
- Déploiement test indépendant.

## Gate 4 — Vertical slice acceptée
- Parcours complet frontend/API/domain/persistence.
- Tests unitaires, intégration et E2E pertinents.
- Contrôle d'accès négatif prouvé.
- Audit et corrélation.
- Documentation mise à jour.

## Gate 5 — Opérations distantes acceptées
- Agent enrôlé et révocable.
- Commandes signées et allowlistées.
- Anti-rejeu et expiration.
- Aucun shell arbitraire.
- Test offline/reconnect.
- Journal et résultat vérifiables.

## Gate 6 — Production acceptée
- Revue sécurité.
- Tests de charge.
- Tests de restauration.
- Runbooks.
- SLO/SLI approuvés.
- Plan de réponse incident.
- Rollback et release vérifiés.
