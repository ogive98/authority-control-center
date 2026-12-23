# GATE 6 — Dossier de validation et acceptation (production)

- **Date** : 2026-12-21
- **Objet** : acceptation du Gate 6 « Production acceptée » du pack (`docs/pack-control-center/docs/ROADMAP-ET-CRITERES.md`) après le lot L10 de durcissement ([CC-ADR-016](adr/CC-ADR-016-durcissement-gate-6.md)).
- **Décision** : **Gate 6 accepté le 2026-12-21**, décision **owner-delegated** — le propriétaire a demandé le 2026-12-21 d'enchaîner les quatre suites (acceptation Gate 6, lot identité R-21, L9.2 Marketplace, L9.3 Support) sans intervention de sa part, selon les recommandations consignées. L'acceptation repose sur les **preuves locales** produites sur bases jetables ; elle ne vaut pas validation en production.
- **Périmètre** : Control Center (backend Spring Boot, frontal Angular + nginx, PostgreSQL dédié), toutes éditions AUTHORITY.

## 1. Critères du Gate 6

| Critère (pack) | Preuve | État |
|---|---|---|
| Revue sécurité | [`hardening/SECURITY-REVIEW.md`](hardening/SECURITY-REVIEW.md) : 12 constats F-01…F-12 — 9 corrigés au lot L10 (F-01…F-09), F-10 corrigé par le lot identité L10.1 (CC-ADR-017), 2 acceptés (F-11 jeton de défi MFA, F-12 clés d'environnement) | couvert |
| Tests de charge | [`hardening/LOAD-TEST.md`](hardening/LOAD-TEST.md) : `tools/gate6/load.mjs`, 5 scénarios (santé, connexion, battement signé, retrait de licence, session) à 1, 10 et 50 simultanées, 0 erreur ; cibles de latence respectées à charge nominale (10 simultanées) | couvert |
| Tests de restauration | [`hardening/RESTORE-AND-ROLLBACK-TEST.md`](hardening/RESTORE-AND-ROLLBACK-TEST.md) : `tools/gate6/restore-rollback-test.mjs`, 20 contrôles sur 20 — sauvegarde chiffrée, restauration dans une base vide, rôles réappliqués, audit valide, RTO mesuré 15 s, archive altérée refusée | couvert |
| Runbooks | [`runbooks/`](runbooks/README.md) : sauvegarde/restauration, réponse à incident, release/rollback, rotation des clés | couvert |
| SLO/SLI approuvés | [`hardening/SLO-SLI.md`](hardening/SLO-SLI.md) : cibles approuvées (CC-ADR-016, D-L10-07) — disponibilité 99,5 %/mois, connexion p95 < 2 s, battement p95 < 500 ms, retrait licence p95 < 300 ms, RPO 24 h, RTO 4 h ; résultats de référence 437 ms / 180 ms / 48 ms / 0 erreur / 15 s | couvert |
| Plan de réponse incident | [`runbooks/INCIDENT-RESPONSE.md`](runbooks/INCIDENT-RESPONSE.md) : premières mesures, installation compromise, licence/entitlement frauduleux, opérateur compromis, verrouillage par perte du second administrateur (§4 bis, R-22), chaîne d'audit rompue, limites connues | couvert |
| Rollback et release vérifiés | [`runbooks/RELEASE-ROLLBACK.md`](runbooks/RELEASE-ROLLBACK.md) + exercice de retour arrière : retour arrière par restauration de la sauvegarde pré-mise en production (la version N-1 ne peut plus émettre de licence sur un schéma V8), rôles à privilèges minimaux rejoués après restauration | couvert |
| Sécurité technique (L10) | `tools/gate6/e2e.mjs` : 42 contrôles sur 42 — en-têtes CSP et sécurité, session MFA/CSRF, limitation par IP (`429 CC.RATE_LIMITED`), clé privée chiffrée AES-256-GCM et rotation de la clé maîtresse, audit en ajout seul pour `cc_app` (SQLSTATE 42501), garde-fou de production (`ProductionSafety`), IP réelle derrière proxy | couvert |

## 2. Limites et conditions (non bloquantes pour les preuves locales)

1. **Validation CI distante** : initialement absente (facturation du compte), elle est **acquise le 2026-12-22** : run GitHub Actions `51070967676` (commit `231ff41`), 6/6 jobs verts (`documentation`, `frontend`, `security`, `backend`, `migrations`, `images`), preuve `gh run view`. La CI ne remplace pas les exercices de production ci-dessous.
2. **Preuves non rejouées sur la production** : les exercices ont été exécutés sur un poste de développement avec des bases jetables (conteneur `cc-gate6-pg`). Avant l'ouverture, rejouer en production : une mesure de charge externe à charge nominale, un exercice de restauration sur données réelles, et un contrôle `--verify-audit`.
3. **F-10 / R-21** : la révocation et la rotation d'identité opérateur (désactivation, réinitialisation mot de passe / TOTP, rotation de la paire Ed25519 et de `CC_MFA_ENCRYPTION_KEY`) restaient ouvertes à la date de l'acceptation ; elles ont été **livrées le 2026-12-22** par le lot identité L10.1 ([CC-ADR-017](adr/CC-ADR-017-identite-revocation-rotation.md), migration V9, `tools/gate6/identity-e2e.mjs` 88/88 sur base jetable) et R-21 est clos dans le registre des risques.
4. **Mesure continue des SLO (L12)** : livrée le 2026-12-23 ([CC-ADR-022](adr/CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md), migration V13 `cc_slo_minute`, `tools/gate6/slo-e2e.mjs` 46/46 sur base jetable) — échantillonnage, API `slo/overview`, console SLO, alertes `SLO_ALERT`, manifestes sauvegarde/restauration dans `CC_SLO_STATUS_DIR`. En production : configurer `CC_SLO_STATUS_DIR` côté serveur et scripts, et mettre en place une sonde externe (la mesure interne ne voit que les requêtes reçues). CI distante verte le 2026-12-23, run `51301265877`, 6/6 jobs.
5. **Multi-opérateurs et séparation des tâches (L11)** : livré le 2026-12-23 ([CC-ADR-021](adr/CC-ADR-021-multi-operateurs-separation-taches.md), migration V12, `tools/gate6/approvals-e2e.mjs` 166/166 sur base jetable, non-régression 42/88/66/98, `mvnw test` 147 tests dont 1 conditionnel qualifié séparément ; CI distante verte le 2026-12-23, run `51284709728`, 6/6 jobs). L'ouverture multi-opérateurs en production reste conditionnée à la décision R-12 et aux exercices de production de la §2.
6. **Performance différée G5/G7/G8 (L12)** : `OnPush` sur tous les composants, threads virtuels en option (`CC_VIRTUAL_THREADS=true`, A/B mesuré dans [`hardening/LOAD-TEST.md`](hardening/LOAD-TEST.md) §6, défaut inchangé), `@defer` sur les blocs lourds, ETag conditionnel sur `editions` et `me` (défilement virtuel rejeté).

## 3. Ce que cette acceptation autorise et n'autorise pas

- **Autorise** : la poursuite des lots suivants (lot identité R-21, L9.2 Marketplace, L9.3 Support) sur bases jetables, sans installation ni test sur la production.
- **N'autorise pas** : une mise en production sans rejouer les points de la §2 sur l'hébergement cible.

## 4. Fichiers et références

- [CC-ADR-016](adr/CC-ADR-016-durcissement-gate-6.md), [CC-ADR-021](adr/CC-ADR-021-multi-operateurs-separation-taches.md), [CC-ADR-022](adr/CC-ADR-022-mesure-continue-slo-performance-g5-g7-g8.md), [CC-ADR-023](adr/CC-ADR-023-site-marchand-portail-stripe.md), [`docs/hardening/`](hardening/), [`docs/runbooks/`](runbooks/), [`docs/PLAN-LOTS.md`](PLAN-LOTS.md), [`docs/RISK-REGISTER.md`](RISK-REGISTER.md)
- Outils : `tools/gate6/{e2e,identity-e2e,marketplace-e2e,support-e2e,approvals-e2e,slo-e2e,portal-e2e,load,restore-rollback-test}.mjs`, `tools/backup/cc-backup.sh`, `tools/backup/cc-restore.sh`, `tools/db/roles.sql`
- Lot L11 (CC-ADR-021, V12) : multi-opérateurs et séparation des tâches — double contrôle automatique dès un 2e `ADMIN` actif (demande `202`, approbation par un `ADMIN` distinct du demandeur et de la cible, exécution idempotente par le demandeur, hash canonique de charge), matrice de rôles effective (`audit.read`), gouvernance des rôles, plafond de 5 sessions avec éviction et révocation ciblée, repli `SINGLE_OPERATOR` tracé en mono-opérateur.
- Lot L12 (CC-ADR-022, V13) : mesure continue des SLO et performance différée — `cc_slo_minute`, `GET /control/v1/operator/slo/overview`, console SLO, alertes `SLO_ALERT`, manifestes `CC_SLO_STATUS_DIR`, `OnPush` généralisé, `@defer`, ETag conditionnel `editions`/`me`, threads virtuels en option.
- Lot L13 (CC-ADR-023, V14) : site marchand public et espace client — catalogue public, inscription/connexion portail, Stripe Checkout hébergé et virement manuel, webhooks signés idempotents, provisionnement abonnement/facture/instance/licence, pages `/tarifs`, `/inscription`, `/connexion`, `/portail` (`portal-e2e.mjs` 56/56 sur base jetable ; CI distante verte le 2026-12-23, run `51356263069`). Clés Stripe, endpoint webhook, domaine/TLS, CGV/TVA et mise en production hors périmètre code (propriétaire).
