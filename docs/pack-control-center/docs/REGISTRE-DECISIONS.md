# Registre des décisions à valider

Ce document liste les décisions ouvertes. Une ligne n'est considérée comme décidée que lorsqu'un ADR est approuvé.

| ID | Sujet | Proposition initiale | Validation requise |
|---|---|---|---|
| DEC-001 | Déploiement | Application indépendante du Control Center | Owner + architecture |
| DEC-002 | Backend | Spring Boot modular monolith | Architecture |
| DEC-003 | Frontend | Angular | Architecture/UX |
| DEC-004 | Base | PostgreSQL administratif dédié | Architecture/ops |
| DEC-005 | Communication Runtime | API de contrôle versionnées | Équipe Core |
| DEC-006 | Remote Agent | Connexion sortante mTLS | Sécurité/ops |
| DEC-007 | Événements | Outbox/Inbox si besoin prouvé | Architecture |
| DEC-008 | Observabilité | OpenTelemetry et stack métriques/logs | Ops |
| DEC-009 | Identité | Réutiliser/fédérer les capacités existantes après audit | Sécurité/Core |
| DEC-010 | Commander | Moteur séparé, gouverné par Control Center | Product/architecture |
| DEC-011 | Microservices | Ne pas les imposer initialement | Architecture |
| DEC-012 | Compatibilité | Politique N/N-1 par contrat | Architecture/release |
| DEC-013 | AI Gateway | Couche d'abstraction à évaluer | Product/AI |
| DEC-014 | Billing | Domaine séparé du métier ERP | Product/finance |

## Questions à résoudre après audit
- Le dépôt AUTHORITY PRO possède-t-il déjà des contrats d'administration ?
- Quel mécanisme d'identité peut être fédéré sans créer un second IAM contradictoire ?
- Quelles données d'instance sont disponibles aujourd'hui ?
- Quels événements peuvent être consommés de façon fiable ?
- Quelle technologie de broker est déjà présente ou justifiée ?
- Quels composants de monitoring existent ?
- Quel modèle de licence existe pour Desktop et les éditions locales ?
- Quel est le statut réel de Commander et des autres Builders/Engines ?
- Quelles opérations Runtime peuvent être exposées sans compromettre les frontières ?
