package com.yowyob.easyrental.modules.onboarding.domain.port.out;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import reactor.core.publisher.Mono;

/**
 * Appels Kernel de l'inscription d'un propriétaire. Chaque appel porte explicitement le jeton du
 * propriétaire (jamais de repli sur le jeton applicatif). Les échecs sont des
 * {@link KernelCallException} (code HTTP + code d'erreur Kernel, sans corps de réponse).
 */
public interface OwnerOnboardingKernelPort {

    /** {@code POST /api/auth/sign-up} (public, tenant système). */
    Mono<SignUpResult> signUp(SignUpCommand command);

    /** {@code POST /api/auth/refresh} sur l'espace système. */
    Mono<Session> refreshSystemSession(String refreshToken);

    /** {@code GET /api/users/me}. */
    Mono<AccountState> currentAccount(Session session);

    /** {@code GET /api/profile-review/business-actor/me}. */
    Mono<ProfileReview> businessActorReview(Session session);

    /** {@code GET /api/actors/me} ; vide si le compte n'a pas de profil business actor (404). */
    Mono<Optional<BusinessActorProfile>> myBusinessActor(Session session);

    /** {@code POST /api/auth/phone-verification/request} (canal SMS). */
    Mono<OtpChallenge> requestPhoneVerification(Session session, String phone);

    /** {@code POST /api/auth/phone-verification/confirm}. */
    Mono<Void> confirmPhoneVerification(Session session, String challengeToken, String code);

    /** {@code POST /api/actors/onboarding} ; renvoie l'id du profil créé. */
    Mono<String> createBusinessActor(Session session, Map<String, Object> payload);

    /** {@code PUT /api/actors/me}. */
    Mono<Void> updateBusinessActor(Session session, Map<String, Object> payload);

    /** {@code POST /api/auth/me/spaces} (jeton système). */
    Mono<SpaceCreation> createSpace(Session session, String name);

    /** {@code POST /api/organizations} avec le jeton d'espace et {@code X-Tenant-Id} = espace. */
    Mono<CreatedOrganization> createOrganization(Session spaceSession, Map<String, Object> payload);

    /** {@code POST /api/auth/mfa/enable}. */
    Mono<OtpChallenge> enableMfa(Session session, String channel);

    /** {@code POST /api/auth/mfa/confirm}. */
    Mono<Void> confirmMfa(Session session, String challengeToken, String code);

    // ------------------------------------------------------------------ types

    /**
     * Jeton Kernel du propriétaire. {@code tenantId = null} : espace système (tenant Rental).
     */
    record Session(String accessToken, String refreshToken, String tenantId) {
        public static Session system(String accessToken) {
            return new Session(accessToken, null, null);
        }

        @Override
        public String toString() {
            return "Session[tenantId=" + tenantId + "]";
        }
    }

    /** Corps du sign-up. */
    record SignUpCommand(String firstName, String lastName, String username, String email, String password) {
        @Override
        public String toString() {
            return "SignUpCommand[username=" + username + "]";
        }
    }

    /** Réponse du sign-up ({@code kernelUserId} si le Kernel le renvoie). */
    record SignUpResult(String username, String email, String yowyobEmail, String status, String kernelUserId) {
    }

    /** État du compte ({@code null} = information absente de la réponse). */
    record AccountState(Boolean phoneVerified, Boolean mfaEnabled, String businessActorId, String phoneNumber) {
        @Override
        public String toString() {
            return "AccountState[phoneVerified=" + phoneVerified + ", mfaEnabled=" + mfaEnabled
                    + ", businessActor=" + (businessActorId != null) + "]";
        }
    }

    /** Champ du contrôle de profil. */
    record ReviewField(String key, String status) {
    }

    /** État du profil business actor ({@code profile-review}). */
    record ProfileReview(List<ReviewField> fields, boolean complete, List<String> missingRequired,
                         String deadlineAt, boolean blocked) {
    }

    /** Profil business actor existant (champs utiles à une mise à jour complète). */
    record BusinessActorProfile(String id, String name, String businessId, Boolean isIndividual,
                                String contactPhone, String niu, String tradeRegistryNumber,
                                String businessAddress) {
        @Override
        public String toString() {
            return "BusinessActorProfile[id=" + id + "]";
        }
    }

    /** Défi OTP : le jeton reste côté serveur, jamais renvoyé au navigateur ni journalisé. */
    record OtpChallenge(String challengeToken, long expiresInSeconds) {
        @Override
        public String toString() {
            return "OtpChallenge[expiresInSeconds=" + expiresInSeconds + "]";
        }
    }

    /** Espace créé ; jeton présent seulement si le Kernel en renvoie un (non observé à ce jour). */
    record SpaceCreation(String tenantId, String accessToken, String refreshToken) {
        @Override
        public String toString() {
            return "SpaceCreation[tenantId=" + tenantId + "]";
        }
    }

    /** Organisation créée ({@code raw} = bloc {@code data}, pour la synchronisation locale). */
    record CreatedOrganization(String id, String governanceStatus, JsonNode raw) {
        @Override
        public String toString() {
            return "CreatedOrganization[id=" + id + ", governanceStatus=" + governanceStatus + "]";
        }
    }
}
