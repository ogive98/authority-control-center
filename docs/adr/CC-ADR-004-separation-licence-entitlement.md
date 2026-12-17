# CC-ADR-004 — Séparation licence (droit contractuel) / entitlement (capacité appliquée)

- Statut : Accepted
- Date : 2026-12-17
- Décideurs : propriétaire du projet
- Domaines concernés : licences, entitlements, contrats runtime

## Contexte
Le pack impose : « la licence = droit contractuel ; l'entitlement = capacité appliquée par le Runtime ; le Control Center ne doit pas inventer un mécanisme d'application local non validé ». Le socle AUTHORITY PRO a l'ADR-0032 approuvé (4+1 portes : installation → activation → entitlement → feature flag → permission, Access toujours décisif) mais **non implémenté** (aucune licence, entitlement, flag ou métering en code). Le périmètre est AUTHORITY PRO uniquement (CC-ADR-009) : aucune compatibilité avec un format existant.

## Décision
1. **Licence** : document signé par le CC décrivant le droit contractuel (client, instance, plan, période, statut, `keyId`, `v`). Émise, révoquée et auditée dans le CC.
2. **Entitlement** : affectation séparée des capacités (modules, quotas, limites) à une installation ou un client, via un contrat dédié.
3. **Application** : le Runtime applique l'entitlement via un contrat validé ; les flags et permissions effectifs restent la décision du Runtime (aligné ADR-0032) ; la licence n'est jamais une permission.
4. Le CC stocke et expose les deux objets séparément, avec des événements distincts (`LicenseStatusChanged`, `EntitlementAssignmentChanged`).

Éléments explicitement exclus : un document unique licence+modules comme seul support ; une application locale non contractuelle.

## Options considérées
1. **Séparer licence et entitlement** — retenue.
2. Conserver un document signé unique — rejetée.

## Conséquences
- Positives : alignement pack + ADR-0032, évolution indépendante des droits et capacités.
- Négatives : deux objets et deux contrats à concevoir ; migration du format legacy.
- Risques : R-04 (transition `AUTH1` → nouveau format signé).
- Coûts opérationnels : gestion de clés et de versions de documents.

## Sécurité et données
Signature asymétrique avec `keyId` ; clé privée hors dépôt ; aucun secret en logs/exports ; audit de chaque émission/révocation/affectation avec raison.

## Compatibilité et migration
Objet neuf, sans reprise d'un format existant (aucune compatibilité legacy — CC-ADR-009). Le contrat d'application côté Runtime AUTHORITY PRO (ADR-0032) est à concevoir avec le socle, via un ADR séparé non appliqué ici.

## Validation
Tests de vérification croisée, révocation, expiration, grâce ; e2e d'émission → pull → application simulée.
