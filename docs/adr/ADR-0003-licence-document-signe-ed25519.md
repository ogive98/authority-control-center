# ADR-0003 — Licence par document signé Ed25519 et séparation licence/entitlement

- **Date** : 2026-12-17
- **Statut** : ACCEPTED (propriétaire)
- **Contexte** : AUTHORITY 1.0.15 vérifie des licences `AUTH1` HMAC-SHA256 par instance. L'offre universelle (desktop hybride + en ligne) doit fonctionner hors-ligne avec revalidation en ligne et révocation.

## Décision

1. La licence est un **document signé Ed25519** émis par le CC, portant au minimum : `version`, `licenseId`, `clientId`, `instanceId?`, `plan`, `modules` (droits), `maxUsers`/`maxSites`, `issuedAt`, `expiresAt`, `graceDays`, `keyId`, `signature`.
2. La **clé privée de signature reste dans le CC** ; les instances embarquent uniquement les clés publiques (multi-`keyId` pour la rotation).
3. **Vérification hors-ligne** dans l'instance + **revalidation en ligne** auprès du CC (heartbeat) + **liste de révocation** ; période de grâce bornée, aucune exécution de commande expirée.
4. **Séparation obligatoire** : la licence représente le droit contractuel ; l'entitlement représente la capacité accordée et appliquée par le Runtime. Le CC n'invente pas de mécanisme d'application local non validé.
5. **Transition depuis `AUTH1`** : le pilote Fattorie Covelli (1.0.15) reste sur `AUTH1` jusqu'à migration ; le CC prévoit soit une double émission `AUTH1` + document signé pour la période de transition, soit la mise à jour du pilote vers la vérification Ed25519. Tests sur poste séparé uniquement, jamais sur le poste de production.

## Conséquences

- Le contrat de licence est versionné ; les instances gardent la compatibilité N/N-1 sur le document.
- L'émission et la révocation sont des opérations sensibles (step-up MFA, justification, audit).
- Une table `issued_key`/`license_revocation` côté CC et un endpoint de révocation côté contrat de liaison sont requis.
