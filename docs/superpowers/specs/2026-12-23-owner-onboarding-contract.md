# Contrat — inscription d'un propriétaire (agence ou freelance) dans Rental

Date : 23/12/2026. Tâche 2.4 bis du plan `docs/superpowers/plans/2026-12-16-kernel-dev-integration.md`.

## Principe

Le propriétaire crée tout depuis Rental ; le backend enchaîne les appels Kernel. Le jeton Kernel du
propriétaire ne quitte jamais le backend (stocké côté serveur, comme aujourd'hui `KernelSessionStore`).
Le navigateur n'a que le JWT Rental. Le type freelance / organisation ne fait que choisir le plan par
défaut : ce sont les limites du plan qui comptent, pas la déclaration.

JSON en **snake_case** (convention Jackson globale du backend). Erreurs : format habituel
`ErrorResponse` du backend, avec un `message` lisible par l'utilisateur.

## Parcours

Ordre des étapes : Téléphone → Profil professionnel → **Organisation → Double authentification**.
L'organisation est créée avant le MFA : tant que le compte ne possède pas d'organisation, l'entrée
dans son espace Kernel ne demande pas de code (vérifié), ce qui évite un code de plus.

1. **Inscription** (public) — `POST /auth/owner/signup`
   Corps : `{ "first_name", "last_name", "email", "password", "kind": "ORGANIZATION" | "FREELANCE" }`
   Réponse 201 : `{ "username": "prenom.nom", "yowyob_email": "prenom.nom@yowyob.com",
   "status": "EMAIL_VERIFICATION_REQUIRED" }`
   L'écran suivant dit : « Cliquez sur le lien reçu par email, puis connectez-vous avec votre
   identifiant `prenom.nom` ou votre email. » Mot de passe : ≥ 10 caractères, majuscule, minuscule,
   chiffre, symbole (règle du Kernel, à valider côté formulaire).

2. **Connexion** — inchangée : `POST /auth/login` (peut renvoyer `mfa_required` + `mfa_token`, puis
   `POST /auth/login/mfa/confirm`). Le JWT Rental obtenu (rôle ORGANIZATION) donne accès aux routes
   ci-dessous.

3. **État de l'inscription** (authentifié) — `GET /api/owner-onboarding/status`
   Réponse 200 :
   ```json
   {
     "kind": "ORGANIZATION",
     "next_step": "PHONE" | "BUSINESS_PROFILE" | "ORGANIZATION" | "MFA" | "PENDING_APPROVAL" | "DONE",
     "phone_verified": false,
     "business_actor": false,
     "profile_missing": ["NIU", "RCCM", "ADRESSE"],
     "mfa_enabled": false,
     "organization": null,
     "profile_deadline": "2027-02-16T17:18:09Z",
     "portal_url": "https://dev.yowyob.com"
   }
   ```
   `organization` (si elle existe) : `{ "id", "name", "status", "governance_status" }`.
   La console organisation affiche l'assistant tant que `next_step != DONE`, en reprenant à `next_step`.

4. **Téléphone** — `POST /api/owner-onboarding/phone/request` `{ "phone": "+2376XXXXXXXX" }` → 200
   `{ "expires_in_seconds": 300 }` ; puis `POST /api/owner-onboarding/phone/confirm` `{ "code" }` → 200
   (renvoie l'état comme `/status`).

5. **Profil professionnel** — `POST /api/owner-onboarding/business-profile`
   `{ "trade_name", "niu", "rccm", "business_address" }` (seul `trade_name` est obligatoire ; les
   autres peuvent être complétés plus tard, avant `profile_deadline`) → 200 (état).

6. **Organisation** — `POST /api/owner-onboarding/organization` `{ "name" }` → 200 :
   `{ "result": "CREATED" | "PENDING_APPROVAL" | "PORTAL_REQUIRED", "organization": {…} | null,
   "portal_url": "https://dev.yowyob.com" }`.
   - `CREATED` : organisation et siège créés, services souscrits, synchronisée en base → console normale.
   - `PENDING_APPROVAL` : créée mais en attente de validation par l'admin plateforme → écran d'attente.
   - `PORTAL_REQUIRED` : le Kernel refuse la création par l'API → écran expliquant comment la créer sur
     le portail Yowyob (lien `portal_url`, nouvel onglet), puis revenir se connecter.

7. **Double authentification** — `POST /api/owner-onboarding/mfa/request` → 200
   `{ "expires_in_seconds": 300 }` (code envoyé par email) ; `POST /api/owner-onboarding/mfa/confirm`
   `{ "code" }` → 200 (état).

Codes d'erreur métier à afficher tels quels : code SMS ou email invalide / expiré (400), numéro déjà
utilisé (409), trop de demandes (429 — « réessayez dans une minute »).

## Configuration frontend

`NEXT_PUBLIC_YOWYOB_PORTAL_URL` (défaut `https://dev.yowyob.com`) pour le lien de secours ;
le backend renvoie aussi `portal_url`, qui prime.

## Points à vérifier au premier test réel

- Étape 4 (SMS) et étape 7 (création d'organisation par l'API) n'ont pas encore été testées sur le
  Kernel dev. Le message de création d'espace annonce une validation par l'admin plateforme.

## Ajouts et écarts côté backend (implémentation du 23/12)

- `GET /api/owner-onboarding/status` renvoie aussi `phone_code_pending` et `mfa_code_pending` (booléens :
  un code a été envoyé et le défi n'a pas expiré) pour reprendre sur la saisie du code après un rechargement.
- `POST /api/owner-onboarding/organization` accepte un champ facultatif `password`. Le Kernel n'ouvre un
  espace qu'avec discover-contexts (identifiant + mot de passe) : si Rental n'a pas encore de jeton
  d'espace pour le propriétaire, la route répond **428** « Confirmez votre mot de passe Yowyob pour créer
  votre organisation. » ; le front redemande alors le mot de passe et renvoie `{ "name", "password" }`.
- Autres erreurs : 401 si la session Yowyob côté serveur a expiré (se reconnecter) ; 428 sur
  `business-profile` si le téléphone n'est pas vérifié ; 409 sur `organization` si le profil professionnel
  manque ou si l'espace demande un code MFA (se reconnecter) ; 503 si le Kernel ne répond pas ;
  504 sur `signup` si le Kernel n'a pas répondu à temps (le compte a pu être créé : vérifier l'email).
- `profile_missing` utilise les codes `NOM_COMMERCIAL`, `NIU`, `RCCM`, `ADRESSE`, `TELEPHONE`.
- `organization.id` est l'id Rental de l'organisation (id Kernel tant qu'elle n'est pas synchronisée).
