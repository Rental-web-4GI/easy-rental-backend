package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.onboarding.domain.OnboardingStep;
import com.yowyob.easyrental.modules.onboarding.domain.OnboardingStepResolver;
import com.yowyob.easyrental.modules.onboarding.domain.OwnerKind;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.AccountState;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.ProfileReview;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.ReviewField;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationSummary;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Construit l'état de l'inscription à partir de ce que le Kernel a répondu (chaque source peut
 * manquer si l'appel a échoué) et de la base locale. Fonction pure : en l'absence d'information
 * Kernel, l'état le plus probable est déduit des traces locales.
 */
final class OnboardingStatusAssembler {

    /** Clés {@code profile-review} → codes renvoyés dans {@code profile_missing}. */
    static final Map<String, String> PROFILE_FIELDS = Map.of(
            "name", "NOM_COMMERCIAL",
            "niu", "NIU",
            "tradeRegistryNumber", "RCCM",
            "businessAddress", "ADRESSE",
            "contactPhone", "TELEPHONE");
    private static final List<String> MISSING_STATUSES = List.of(
            "MISSING", "EMPTY", "ABSENT", "NOT_PROVIDED", "REQUIRED", "REJECTED", "INVALID");

    private OnboardingStatusAssembler() {
    }

    /**
     * Données d'entrée ({@code null} = inconnu).
     *
     * @param user                utilisateur local
     * @param organization        organisation locale du propriétaire
     * @param account             {@code GET /api/users/me}
     * @param review              {@code GET /api/profile-review/business-actor/me}
     * @param spaceSession        le propriétaire a un jeton d'espace (entré dans son espace)
     * @param mfaConfirmedLocally MFA confirmé il y a peu par l'assistant
     * @param phoneCodePending    défi SMS en cours
     * @param mfaCodePending      défi MFA en cours
     * @param portalUrl           portail Yowyob
     */
    record Inputs(UserEntity user, OrganizationEntity organization, AccountState account, ProfileReview review,
                  boolean spaceSession, boolean mfaConfirmedLocally, boolean phoneCodePending,
                  boolean mfaCodePending, String portalUrl) {
    }

    static OnboardingStatusResponse assemble(Inputs in) {
        UserEntity user = in.user();
        OrganizationEntity org = in.organization();
        boolean hasOrganization = org != null && org.getKernelOrganizationId() != null;
        AccountState account = in.account();

        boolean businessActor = hasOrganization
                || user.getKernelBusinessActorId() != null
                || (account != null && account.businessActorId() != null)
                || ((account == null || account.businessActorId() == null) && reviewHasName(in.review()));

        Boolean kernelPhone = account != null ? account.phoneVerified() : null;
        boolean phoneVerified = hasText(user.getPhone())
                || (kernelPhone != null ? kernelPhone : businessActor);

        Boolean kernelMfa = account != null ? account.mfaEnabled() : null;
        boolean mfaEnabled = in.mfaConfirmedLocally()
                || (kernelMfa != null
                    ? kernelMfa
                    : reviewFieldFilled(in.review(), "mfaEnabled") || (hasOrganization && in.spaceSession()));

        // Profil créé mais incomplet selon Yowyob (NIU, RCCM, adresse…) : l'assistant revient à l'étape
        // « Profil » au lieu de se terminer, sinon le compte serait bloqué à l'échéance.
        List<String> missing = profileMissing(in.review());
        boolean profileComplete = businessActor && missing.isEmpty();

        OnboardingStep next = OnboardingStepResolver.resolve(phoneVerified, profileComplete, mfaEnabled,
                hasOrganization, hasOrganization ? org.getGovernanceStatus() : null);

        return new OnboardingStatusResponse(
                OwnerKind.fromAccountType(user.getAccountType()).name(),
                next.name(),
                phoneVerified,
                businessActor,
                missing,
                mfaEnabled,
                hasOrganization ? summary(org) : null,
                in.review() != null ? in.review().deadlineAt() : null,
                in.portalUrl(),
                in.phoneCodePending() && !phoneVerified,
                in.mfaCodePending() && !mfaEnabled);
    }

    static OnboardingOrganizationSummary summary(OrganizationEntity org) {
        return new OnboardingOrganizationSummary(org.getId(), org.getName(), org.getStatus(),
                org.getGovernanceStatus());
    }

    /** Champs du profil encore à fournir (hors MFA, qui a sa propre étape). */
    static List<String> profileMissing(ProfileReview review) {
        if (review == null) {
            return List.of();
        }
        Set<String> missing = new LinkedHashSet<>();
        if (review.fields() != null && !review.fields().isEmpty()) {
            for (ReviewField field : review.fields()) {
                String code = PROFILE_FIELDS.get(field.key());
                if (code != null && isMissingStatus(field.status())) {
                    missing.add(code);
                }
            }
        } else if (review.missingRequired() != null) {
            for (String label : review.missingRequired()) {
                String code = codeForLabel(label);
                if (code != null) {
                    missing.add(code);
                }
            }
        }
        return List.copyOf(missing);
    }

    /** Libellé lisible de {@code missingRequired} → code (repli quand {@code fields} est absent). */
    static String codeForLabel(String label) {
        if (label == null) {
            return null;
        }
        String l = label.toLowerCase(Locale.ROOT);
        if (l.contains("mfa") || l.contains("authentification")) {
            return null;
        }
        if (l.contains("niu")) {
            return "NIU";
        }
        if (l.contains("rccm") || l.contains("registre") || l.contains("trade")) {
            return "RCCM";
        }
        if (l.contains("adresse") || l.contains("address")) {
            return "ADRESSE";
        }
        if (l.contains("phone") || l.contains("téléphone") || l.contains("telephone")) {
            return "TELEPHONE";
        }
        if (l.contains("nom") || l.contains("name") || l.contains("raison")) {
            return "NOM_COMMERCIAL";
        }
        return null;
    }

    static boolean isMissingStatus(String status) {
        if (status == null || status.isBlank()) {
            return true;
        }
        String upper = status.toUpperCase(Locale.ROOT);
        return MISSING_STATUSES.stream().anyMatch(upper::contains);
    }

    private static boolean reviewHasName(ProfileReview review) {
        return reviewFieldFilled(review, "name");
    }

    private static boolean reviewFieldFilled(ProfileReview review, String key) {
        if (review == null || review.fields() == null) {
            return false;
        }
        return review.fields().stream()
                .anyMatch(field -> key.equals(field.key()) && !isMissingStatus(field.status()));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
