# PHASE 2 — Dossier de validation (Gate 2 UX)

- **Date** : 2026-12-17
- **Objet** : livrables de la phase 2 « UX et Design System » (design system, parcours/écrans, i18n/RTL, prototype statique), présentation obligatoire avant le lot L3.1 (squelette Angular + Spring).
- **Statut** : en attente d'autorisation. **Aucun code d'application créé ou modifié** (le prototype est un fichier HTML/CSS/JS statique de démonstration UX, sans réseau ni build).
- **Périmètre** : AUTHORITY PRO uniquement, sans nom de client pilote (CC-ADR-009 ; Fattorie Covelli hors périmètre).

## 1. Livrables

| Livrable | Contenu |
|---|---|
| [docs/ux/DESIGN-SYSTEM-CC.md](ux/DESIGN-SYSTEM-CC.md) | Tokens graphite/noir + lime + cyan, modes sombre (défaut) et clair, typographie, espacements, composants (boutons, champs, tableaux, badges, KPI, tiroirs, modales, bandeaux offline/stale/error, palette `Ctrl+K`), mouvement, accessibilité WCAG 2.1 AA |
| [docs/ux/PARCOURS-ET-ECRANS.md](ux/PARCOURS-ET-ECRANS.md) | Sitemap pilote, navigation, **matrice écrans × permissions** (`read`/`create`/`revoke` + step-up), wireframes des 8 écrans (login+MFA, overview, clients/tenants, instances, licences, entitlements, audit, opération), états loading/empty/error/offline/stale, tables/filtres/pagination curseur, parcours clés |
| [docs/ux/I18N-RTL.md](ux/I18N-RTL.md) | FR/EN/IT/AR, clés par namespace, ICU pluriels, formats `Intl`, règles RTL (CSS logique, miroir des icônes directionnelles, identifiants/jetons en `dir=ltr`), tests de complétude |
| [docs/ux/prototype/index.html](ux/prototype/index.html) (+ `styles.css`, `app.js`) | Prototype statique navigable : login → MFA → vue d'ensemble, clients, instances, licences (émission et révocation avec raison + TOTP, erreurs affichées), jeton affiché une fois, entitlements lecture seule, audit ; bascule thème sombre/clair, FR/EN/IT/AR avec RTL, simulation hors ligne désactivant les actions sensibles |

## 2. Correspondance avec les critères Gate 2 du pack

| Critère Gate 2 | Où c'est couvert |
|---|---|
| Parcours prioritaires validés | `PARCOURS-ET-ECRANS.md` §4, §7 + prototype |
| Permissions associées aux actions | `PARCOURS-ET-ECRANS.md` §3 |
| États d'erreur et mode hors ligne définis | `PARCOURS-ET-ECRANS.md` §5 + prototype (bandeau hors ligne, codes `CC.*`) |
| Responsive, i18n et RTL couverts | `DESIGN-SYSTEM-CC.md` §3/§7, `I18N-RTL.md`, prototype (sélecteur AR → `dir=rtl`) |

## 3. Points à confirmer au Gate 2

- Identité visuelle graphite/lime/cyan (valeurs de tokens proposées, contraste AA).
- Densité des tables et place du rail latéral (240 px / 64 px < 1280 px).
- Écran Entitlements en lecture seule au pilote (affectation livrée en L5.3) — acceptable ?
- Palette de commandes `Ctrl+K` : navigation + actions autorisées + entités, dès le squelette ou après L4.1 ?
- Nommage des clés i18n et choix technique (ngx-translate comme authority-pro, ou autre) à entériner au lot L3.1.

## 4. Ce qui n'est pas fait (volontairement)

- Aucun projet Angular/Spring créé, aucun `package.json`, aucun build, aucune dépendance ajoutée.
- Aucun écran des domaines différés (registry, releases, commander, billing, marketplace, IA, support).
- Aucun écran agent (contrat machine uniquement).

## 5. Vérifications effectuées

- Syntaxe JS du prototype : `node --check docs/ux/prototype/app.js`.
- Complétude des clés i18n du prototype : les 4 langues (fr/en/it/ar) portent le même jeu de clés, toutes les clés `data-i18n` du HTML existent.
- Aucun accès réseau dans le prototype (fichiers locaux uniquement).

## 6. Prochaine étape proposée

Validation du **Gate 2** → sur autorisation explicite, **lot L3.1** : création du squelette dans ce dépôt (`backend/` Spring Boot 4.1.x Java 21 + `frontend/` Angular 22 + CI 5 jobs + Flyway), puis L3.2 auth opérateur (mot de passe argon2id + TOTP + clés de secours + step-up + CLI d'amorçage), L3.3 audit corrélé/health/opérations, L3.4 déploiement test Compose → Gate 3.

## 7. Fichiers créés/modifiés dans cette phase

- Créés : `docs/ux/DESIGN-SYSTEM-CC.md`, `docs/ux/PARCOURS-ET-ECRANS.md`, `docs/ux/I18N-RTL.md`, `docs/ux/prototype/index.html`, `docs/ux/prototype/styles.css`, `docs/ux/prototype/app.js`, `docs/PHASE-2-VALIDATION.md`.
- Réconciliation : `ADR-0001…0005` et `AUDIT-CONTROL-CENTER-AUTHORITY.md` (produits hors session, scope legacy/Fattorie Covelli) déplacés dans `docs/archive/scope-legacy-authority/` ; `docs/adr/README.md` rétabli ; CC-ADR-005…008 passés à `Accepted`, CC-ADR-009 réaffirmé ; `docs/PHASE-1-VALIDATION.md`, `docs/RISK-REGISTER.md`, `docs/CAPABILITY-INVENTORY.md` nettoyés des références au client pilote.
- Aucun fichier `authority-pro`, aucune migration, aucun commit.
