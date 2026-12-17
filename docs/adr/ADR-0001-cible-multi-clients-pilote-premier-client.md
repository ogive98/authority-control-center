# ADR-0001 — Cible et périmètre du Control Center AUTHORITY

- **Date** : 2026-12-17
- **Statut** : ACCEPTED (propriétaire)
- **Contexte** : le pilote AUTHORITY 1.0.15 est une livraison mono-société Fattorie Covelli. Après livraison, AUTHORITY devient une offre universelle (desktop hybride + en ligne). Le Control Center (CC) doit gérer licences, clés, modules, installations, etc. comme dans le pack AUTHORITY PRO, sans dépendre du socle.

## Décision

1. Le CC est conçu **multi-clients dès le départ** (clients de la plateforme, installations, licences, clés, modules/entitlements, releases).
2. **Fattorie Covelli est le premier client** enrôlé ; le modèle n'est pas spécifique au pilote.
3. Les domaines cœur du premier périmètre sont : clients, installations/environnements, licences & clés, entitllements/modules, registre de composants (lecture), releases/mises à jour, audit. Les domaines billing, marketplace, support, notifications, IA, capacity planner, Ctrl+K et dependency explorer sont **DEFERRED**.
4. L'administration interne d'une instance (utilisateurs, rôles, sauvegardes, thunder, repair) reste portée par AUTHORITY ; le CC l'observe et la pilote uniquement à travers le contrat de liaison (ADR-0004), jamais en SQL.
5. Aucune modification du socle AUTHORITY n'est appliquée sans autorisation explicite (le module de liaison côté instance fera l'objet d'un lot dédié).

## Conséquences

- Modèle administratif : `platform_customer` (Fattorie Covelli en premier), `managed_instance`, `license_document`, `issued_key`, `module_catalog`/`entitlement_assignment`, `release`, `audit_record`, `operation`.
- Le modèle `Client`/`Tenant` SaaS du pack reste un concept de plateforme ; les « tenants » AUTHORITY sont les sociétés clientes d'une instance.
- Les sources TS existantes (realm `super-admin` extrait, verticale TS gelée) servent de **spécification fonctionnelle de référence**, pas de code à copier.
