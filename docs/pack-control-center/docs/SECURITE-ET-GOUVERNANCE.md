# Sécurité et gouvernance — Control Center

## 1. Modèle de confiance

Zones :
1. Navigateur administrateur.
2. Control Center.
3. Services de contrôle AUTHORITY PRO.
4. Remote Agent.
5. Runtime cloud/dédié/local.
6. Fournisseurs externes.

Chaque frontière doit authentifier l'appelant, autoriser l'action, valider les données et produire les traces nécessaires.

## 2. Identité et autorisation

- Identité centralisée des opérateurs.
- MFA pour privilèges élevés.
- RBAC pour les rôles.
- ABAC pour contexte et périmètre.
- Permissions fines par action : `read`, `create`, `update`, `approve`, `execute`, `revoke`, `export`.
- Séparation demandeur/approbateur/exécutant.
- Accès temporaire.
- Révocation des sessions et identités techniques.
- Comptes de service à privilèges minimaux.

## 3. Opérations sensibles

Niveaux indicatifs :
- L0 lecture.
- L1 changement réversible à faible impact.
- L2 changement opérationnel avec approbation selon contexte.
- L3 action critique ou destructive nécessitant double contrôle, fenêtre et procédure dédiée.

Exemples critiques : suppression, restauration, rotation de clés, déploiement global, révocation massive, migration destructive.

Chaque opération sensible doit inclure :
- justification ;
- cible et périmètre ;
- préconditions ;
- plan d'impact ;
- approbation ;
- expiration ;
- idempotency key ;
- résultat ;
- audit.

## 4. Remote Agent

- mTLS et identité unique.
- Enrôlement contrôlé.
- Certificats renouvelables et révocables.
- Commandes signées et protégées contre rejeu.
- Allowlist de types de commande.
- Validation locale de la cible et des paramètres.
- Aucun shell arbitraire.
- Limites de CPU, mémoire et fréquence.
- Journaux locaux protégés.
- Mises à jour signées.
- Mode offline sûr.
- Files de commandes avec expiration.
- Rotation des clés et procédure de compromission.

## 5. Secrets

- Stockage dans un secret manager.
- Références opaques dans les configurations.
- Jamais de secret dans logs, métriques, erreurs ou exports.
- Masquage des champs.
- Rotation et révocation.
- Accès temporaire et audité.

## 6. Isolation

- Séparer les données du Control Center des données métier.
- Vérifier le périmètre tenant à chaque opération.
- Prévenir les IDOR/BOLA.
- Vérifier les références d'instance côté serveur.
- Ne pas faire confiance à l'identifiant fourni par le navigateur.
- Les exports doivent appliquer le même contrôle de périmètre.

## 7. Audit

Enregistrer au minimum :
- qui ;
- quoi ;
- quand ;
- sur quelle cible ;
- pourquoi ;
- résultat ;
- approbateur ;
- correlation ID ;
- source d'accès ;
- contexte de politique.

L'audit doit être protégé contre l'altération, avec rétention définie et accès restreint.

## 8. IA et actions

L'IA peut :
- rechercher ;
- résumer ;
- diagnostiquer ;
- proposer une action ;
- préparer un plan.

L'IA ne doit pas contourner :
- les permissions ;
- les politiques ;
- les approbations ;
- les limites de commandes ;
- l'audit.

Le modèle ne décide pas seul d'exécuter une action critique. Les sorties IA sont des entrées non fiables et doivent être validées.

## 9. Réponse aux incidents

Prévoir :
- détection ;
- classification ;
- confinement ;
- révocation d'identité/agent ;
- collecte de preuves ;
- restauration ;
- notification ;
- postmortem ;
- actions préventives.

## 10. Validation sécurité avant production

- Threat model.
- Tests d'autorisation négatifs.
- Tests d'isolation tenant.
- Tests de rejeu.
- Tests de révocation.
- Tests d'injection et validation.
- Scan dépendances et images.
- Vérification des secrets.
- Tests de restauration.
- Revue des opérations critiques.
