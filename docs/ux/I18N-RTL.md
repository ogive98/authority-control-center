# INTERNATIONALISATION ET RTL — Control Center

- **Date** : 2026-12-17 — Phase 2 (UX), Gate 2
- **Langues** : français (défaut), anglais, italien, arabe. **RTL** : arabe.
- **Principe** : aucune chaîne en dur dans les composants ; clés de traduction versionnées avec le code ; le backend renvoie des **codes stables** (`CC.*`), le frontend traduit.

## 1. Clés de traduction

- Format JSON plat par domaine : `frontend/src/i18n/{fr,en,it,ar}.json`, structuré par namespace :
  `nav.*`, `overview.*`, `customers.*`, `instances.*`, `licenses.*`, `entitlements.*`, `audit.*`, `operations.*`, `auth.*`, `errors.CC_*`, `common.*`, `a11y.*`.
- Exemple : `errors.CC_STEP_UP_REQUIRED` = « Code de confirmation invalide ou expiré. » / « Invalid or expired confirmation code. » / « Codice di conferma non valido o scaduto. » / «رمز التأكيد غير صالح أو منتهي الصلاحية.»
- Interpolation nommée uniquement : `{count}`, `{name}`, jamais de concaténation.
- Pluriels : ICU MessageFormat (`{count, plural, one {# licence} other {# licences}}`), y compris pour l'arabe (catégories `zero/one/two/few/many/other`).
- Langue de secours : `en` si clé absente ; test CI « aucune clé manquante / aucune clé orpheline » entre les 4 fichiers.
- Langue initiale : préférence utilisateur mémorisée > `navigator.language` > `fr`. Changement immédiat sans rechargement.

## 2. Formats

- **Dates/heures** : stockage et API en ISO 8601 UTC ; affichage via `Intl.DateTimeFormat(locale, …)` avec fuseau local et indicateur UTC dans l'audit ; format relatif (« il y a 3 min ») via `Intl.RelativeTimeFormat`.
- **Nombres** : `Intl.NumberFormat` (séparateurs locaux) ; identifiants, jetons, signatures et hashes toujours en police mono, sélectionnables, jamais formatés.
- **Heure de l'interface** : horloge serveur affichée pour l'audit (« heure serveur ») afin d'éviter toute ambiguïté de décalage.
- **Unités** : tailles en octets formatées localement.

## 3. RTL (arabe)

- `dir="rtl"` et `lang="ar"` sur `<html>` ; bascule automatique avec la langue active.
- **CSS logique obligatoire** : `margin-inline-start/end`, `padding-inline-start/end`, `inset-inline-start/end`, `border-inline-start` ; aucun `left/right` directionnel dans les composants.
- Miroir des icônes directionnelles (flèches, chevrons, retour) via une règle `[dir="rtl"] .icon-directional { transform: scaleX(-1); }` ; les icônes neutres (clé, badge, alerte) ne sont pas miroitées.
- Tableaux : l'ordre des colonnes reste logique (identité d'abord) ; en-têtes et contenu alignés `start`.
- Graphiques : axe temporel conservé ou inversé selon convention documentée ; libellés dans la langue active, chiffres occidentaux par défaut (option chiffres arabes-indiens évaluée plus tard, non bloquante).
- Jetons, signatures, codes TOTP et identifiants : toujours `dir="ltr"` local (`<bdi>` ou `unicode-bidi: isolate`) pour éviter l'inversion.
- Layout : rail latéral à droite en RTL, tiroirs ouverts depuis la droite logique (`inset-inline-end: 0`).

## 4. Messages d'erreur et accessibilité

- Chaque code `CC.*` du contrat possède une traduction dans les 4 langues (table de correspondance `errors.CC_*` — testée).
- Les messages d'erreur de validation par champ viennent d'identifiants de contrainte (`validation.required`, `validation.reason.minLength`), jamais d'une phrase serveur.
- `<html lang>` et `aria-label` traduits ; lecteurs d'écran : annonces `polite` pour toasts, `assertive` pour erreurs bloquantes.
- Pseudo-localisation (option de test) pour détecter les débordements de texte sur les libellés longs (italien, allemand plus tard).

## 5. Couverture de test (phase 3+)

- Test de complétude des fichiers de traduction (4 langues, clés identiques).
- Tests de fumée RTL : `dir=rtl` sur connexion, tableau des licences, modale de confirmation.
- Contrôle de non-régression : aucun littéral affiché hors constantes (`ngx-translate` ou équivalent, ADR à confirmer au lot L3.1).
