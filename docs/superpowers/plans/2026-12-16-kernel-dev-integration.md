# Plan — Réintégration Easy Rental sur kernel-core-dev

- **Date** : 2026-12-16
- **Branche** : `feat/kernel-dev-integration` (backend + frontend), créée depuis `backup` (choix du chef de projet)
- **Kernel** : `https://kernel-core-dev.yowyob.com/kernel-api`
- **Référence** : `~/Rental-Web-5GI/kernel-dev/INVENTAIRE-ENDPOINTS.md` et `spec/*.json`

## Règles du chantier

1. **Interrupteur et repli local.** Chaque intégration est derrière un interrupteur `kernel.features.<nom>`. En cas d'échec du Kernel, on garde le repli local existant (`onErrorResume`). L'interrupteur global `kernel.integration.enabled` reste en place.
2. **Données.** On repart d'une base Rental vide et de nouvelles organisations, créées par le flux corrigé.
3. **Secrets.** Aucun secret dans git. Les identifiants vont dans `kernel-core.credentials.env`, ignoré par git. On ne touche pas aux secrets du `docker-compose.yml`.
4. **Fin d'une phase.** Une phase est terminée quand :
   - les tests unitaires passent ;
   - un test réel sur kernel-core-dev est fait ;
   - le commit est fait sur la branche.

   Pas de merge sur `main` sans accord.
5. **Méthode de développement.** Workflow subagent-driven : une tâche = un sous-agent, puis une revue.

---

## Phase 0 — Socle (sans dépendance externe)

| # | Tâche | Fichiers |
|---|---|---|
| 0.1 | Revoir puis fusionner `origin/bugfix/org-register-org-name` dans notre branche. Contenu : profil `prod`, drapeaux hybrides, alias `orgName`/`org_name`, stubs P2 (audit, driver, file) et sync du quota véhicules. Côté frontend : envoi de `org_name`. | 27 fichiers backend, `auth.service.ts` |
| 0.2 | Basculer `kernel.base-url` par défaut vers kernel-core-dev, dans `application.properties` et `application-local.properties`. ⚠️ Le `KERNEL_BASE_URL` du `docker-compose.yml` est une URL, pas un secret, mais je ne le change qu'avec ton accord. | `*.properties` |
| 0.3 | Ajouter `KernelFeatures` dans les propriétés : `auth`, `orgs`, `staff`, `clients`, `vehicles`, `reservations`, `gps`, `payments`, `escrow`, `subscriptions`. Tous à `false` par défaut. | `config/` |
| 0.4 | Ajouter `patch()` au port HTTP Kernel et à l'adapter. | `KernelHttpPort`, `KernelWebClientAdapter` |
| 0.5 | Base locale vide : `docker compose up postgres`, Liquibase passe les migrations 09 à 39, l'application démarre. | — |

## Phase 1 — Jeton applicatif (platform-admin) avec MFA

**Problème.** `KernelAppTokenProvider` enchaîne discover → select-context et prend `contexts[0]`. Sur dev, select-context répond `202 CONFIRM_MFA`, avec un code envoyé par email au détenteur du compte.

| # | Tâche |
|---|---|
| 1.1 | Choisir le contexte `kind=PLATFORM` au lieu de `contexts[0]`. |
| 1.2 | Gérer la réponse 202 : garder le `mfaToken` en mémoire et mettre le provider dans l'état `MFA_REQUIRED`. Tant que cet état dure, les appels admin passent par le repli local. |
| 1.3 | Endpoints admin (rôle ADMIN) sous `/api/admin/kernel/session` : `GET` (état, sans jeton), `POST /request-mfa` (relance discover/select, donc un email), `POST /confirm-mfa {code}` (appelle `POST /api/auth/login/mfa/confirm {mfaToken, code}`). |
| 1.4 | Persister `refreshToken` et `refreshExpiresAt` dans une nouvelle table `kernel_app_session` (migration 40), pour qu'un redémarrage ne redemande pas de MFA. |
| 1.5 | Le rafraîchissement planifié appelle `POST /api/auth/refresh` au lieu de refaire discover/select. Il n'y a un nouveau MFA que si le refresh token expire. |
| 1.6 | Ajouter un écran « Connexion Kernel » dans la console admin : état du jeton, champ pour le code MFA. |

**Implémenté (non testé en réel).** États du provider : `READY`, `MFA_REQUIRED`, `ERROR`, `DISCONNECTED`, `UNCONFIGURED`, `DISABLED`. Pas d'envoi d'email automatique : discover/select ne part qu'une fois au démarrage (s'il n'y a aucune session persistée valide) ou sur clic de l'admin. Le planificateur (toutes les minutes) n'appelle que `/api/auth/refresh`, 2 min avant l'expiration du jeton. Un refresh refusé (400/401) efface la session et passe en `MFA_REQUIRED` sans redemander de code.

**Test réel.** Il faut un code MFA du détenteur du compte platform-admin. On note la valeur réelle de `refreshExpiresInSeconds` : elle dit tous les combien de temps il faudra refaire un MFA.

## Phase 2 — Connexion des utilisateurs et inscription d'organisation

| # | Tâche |
|---|---|
| 2.1 | **À vérifier d'abord** : les propriétaires d'org ont-ils le MFA à la connexion ? On crée un compte de test avec une adresse email que tu contrôles. |
| 2.2 | Si oui : `login` renvoie `{mfaRequired, mfaToken}`. On crée `POST /api/v1/auth/login/mfa`, et une étape « code reçu par email » dans les `AuthView.tsx` des consoles org, agence et admin. |
| 2.3 | Création d'org : payload `CreateOrganizationRequest`, qui exige `businessActorId`, `code`, `service`, `shortName` et `longName`. `code` = slug + suffixe, `shortName`/`longName` = nom de l'org, `isIndividualBusiness` = freelance, `email`. La valeur de `service` (`RENTAL` ?) est à confirmer par un test réel. |
| 2.4 | Corriger le même payload dans `OrganizationUseCaseImpl` (l.222-227) et `AuthUseCaseImpl` (l.557). |
| 2.5 | Remplacer `contexts[0]` par une sélection explicite pour les utilisateurs aussi. Brancher logout et forgot/reset password sur le Kernel (`/api/auth/logout`, `/forgot-password`, `/reset-password`). |

**Test réel.** Inscription d'une nouvelle org de bout en bout, puis connexion du propriétaire.

## Phase 3 — Staff et clients

| # | Tâche |
|---|---|
| 3.1 | Invitation du staff : `InviteEmployeeRequest` (seul `email` est requis), avec `email`, `firstName`, `lastName`, `roleId`, `agencyId`, `jobTitle`. Fichier : `KernelStaffProvisioningService` (l.65-67). |
| 3.2 | Client = tiers commercial dans l'org de l'agence, créé à sa première location : `POST /api/clients {organizationId, partyType: ACTOR, partyId: actorId Kernel du client, code, name}`. On stocke `kernelThirdPartyId` par couple (client, org), ce qui demande une migration. |
| 3.3 | Revoir `syncClientToKernel` (`AuthUseCaseImpl` l.800) et `skipKernelAuth`. Il faut décider si les clients ont un compte Kernel ou seulement un tiers. |

## Phase 4 — Véhicules, réservations, GPS

| # | Tâche |
|---|---|
| 4.1 | Véhicule = ressource d'agence : `POST /api/organizations/{org}/agencies/{agency}/resources {resourceCode, name, category: VEHICLE, serialNumber}`. Fichier : `VehicleUseCaseImpl` (l.144-151). |
| 4.2 | Location confirmée : `POST /api/resources/{id}/reservations {reserveeType: ACTOR, reserveeId, reason}`. Retour du véhicule ou annulation : release. |
| 4.3 | Positions GPS du véhicule envoyées en `location-observations {latitude, longitude}`. Elles sont échantillonnées, pas envoyées à chaque point. |
| 4.4 | Maintenance : brancher les endpoints de maintenance des ressources si l'écran existe déjà. |

## Phase 5 — Paiements (cœur de l'objectif)

| # | Tâche |
|---|---|
| 5.1 | Paiement d'une location par mobile money : `POST /api/payments/orders`. Champs : `clientId` = clientId de l'app, `serviceCode: PAYMENT`, `idempotencyKey` = id du paiement Rental, `amount`, `currency: XAF`, `provider: MYCOOLPAY`, `method` = MOBILE_MONEY / ORANGE_MONEY / MTN_MOBILE_MONEY, `payerReference` = téléphone, `description`, `callbackUrl`. |
| 5.2 | Suivi du paiement : on stocke `kernelPaymentOrderId` (migration). Un scheduler interroge `GET /api/payments/orders/{id}/refresh` jusqu'à SUCCESS, FAILED ou EXPIRED, puis met à jour la location. |
| 5.3 | Paiement par carte (STRIPE) : à traiter si le provider renvoie une `redirectUrl`. Sinon, plus tard. |
| 5.4 | Frontend client : choix opérateur + téléphone, écran « validez sur votre téléphone », polling du statut. |
| 5.5 | Caution = escrow : hold au départ, release au retour, refund ou decision en cas de litige. Il faut le wallet de l'agence (`/api/payments/wallets/agency/{agencyId}`). |

**Test réel.** ⚠️ Avant tout test, il faut savoir si MYCOOLPAY est en mode sandbox sur dev. Sinon ce sont de vrais débits : on teste avec un montant minimal sur ton numéro.

## Phase 6 — Abonnements et facturation

| # | Tâche |
|---|---|
| 6.1 | Paiement d'un abonnement d'org : payment order `serviceCode: BILLING`. Fichier : `SubscriptionPaymentUseCaseImpl`, qui n'est aujourd'hui qu'un stub. |
| 6.2 | Vérifier si `/api/plans` (plans du Kernel) peut porter nos plans Rental, ou s'ils restent locaux. |
| 6.3 | Optionnel : factures via `/api/factures`. |

## Phase 7 — Finalisation

1. Recette complète sur dev, workflow par workflow : inscription org → agence → staff → véhicule → client → location → paiement → caution → retour.
2. Mise à jour de la doc (`docs/API-R*.md`) et de `.env.prod.example`.
3. Pack de mise en production pour Savio : variables, URL de callback, service RENTAL.

---

## Ce qui dépend de toi

| Quand | Quoi |
|---|---|
| Phase 0 | Feu vert pour fusionner la branche bugfix et changer l'URL Kernel du docker-compose. |
| Phase 1 | Un code MFA du détenteur de platform-admin, au moment du test. |
| Phase 2 | Une adresse email de test que tu contrôles. |
| Phase 5 | Mode de MYCOOLPAY sur dev (sandbox ou réel) et un numéro pour tester. |

## À voir avec Savio (après les intégrations)

- Ajouter le service **NOTIFICATION** à l'application `prod-platform-backend` (aujourd'hui en 403).
- Confirmer la valeur de `service` pour les orgs Rental, et la durée de vie du refresh token.
- Redéployer rental.yowyob.com, branché sur le Kernel dev.

---

# Révision du 23/12 — après les tests réels sur le Kernel dev

**Ce qui a changé.** Un propriétaire crée son espace, son organisation et ses agences sur `dev.yowyob.com`
(siège créé d'office, organisation approuvée d'office). Rental ne crée plus d'organisation : il **récupère**
celles du propriétaire. Les services ERP (HRM, CRM, RESOURCE…) s'achètent sur KSM (`ksm-dev.yowyob.com`).
Comptes : `platform-rental` (compte de service, rôle `RENTAL_ORG_GOVERNANCE`), ClientApplication
`easy-rental-backend-32cb9f5a` en attente de validation (PAYMENT, NOTIFICATION, RENTAL inclus).

## Phase 2 bis — Connexion du propriétaire et synchronisation

| # | Tâche |
|---|---|
| 2.0 | **Test d'abord** : la souscription `POST /api/organizations/{id}/services` passe-t-elle encore par l'API, ou exige-t-elle KSM (payant) ? Décide des phases 3-4. Compte de test `+k2`. |
| 2.1 | Connexion : accepter le Gmail ou le nom d'utilisateur Kernel ; étape « code MFA » dans les consoles org et agence (le backend renvoie déjà `mfaRequired`). |
| 2.2 | Après connexion : `discover-contexts` → contexte de l'espace (SHARED_SPACE) → `select-context` (MFA possible) → jeton de l'espace. |
| 2.3 | Synchronisation : `GET /api/organizations/my` + `GET /api/organizations/{id}/agencies` → création ou mise à jour des organisations et agences locales (lien par `kernel_organization_id`, migration pour l'agence si besoin). |
| 2.4 | Inscription organisation dans Rental : remplacée par un renvoi vers `dev.yowyob.com`. Suppression de l'attribution d'OWNER et de la création d'organisation par l'API. |
| 2.5 | Console admin : liste et gouvernance des organisations via `platform-rental` (désormais autorisé). |

**Test réel.** Connexion de `fleetmanreseau.k2` dans la console org → Rental Test K2 et ses agences apparaissent.

Les phases 3 à 7 restent valables ; la phase 5 (paiements) attend la validation de la ClientApplication.
