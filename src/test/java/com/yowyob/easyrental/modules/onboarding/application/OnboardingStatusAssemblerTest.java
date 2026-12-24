package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.onboarding.application.OnboardingStatusAssembler.Inputs;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.AccountState;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.ProfileReview;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.ReviewField;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Calcul de {@code next_step} et des champs de l'état, y compris quand le Kernel ne répond pas. */
class OnboardingStatusAssemblerTest {

    private static final String PORTAL = "https://dev.yowyob.com";

    private static UserEntity owner() {
        return UserEntity.builder().id(UUID.randomUUID()).email("owner@gmail.com").role("ORGANIZATION")
                .accountType("COMPANY").build();
    }

    private static OnboardingStatusResponse assemble(UserEntity user, OrganizationEntity org, AccountState account,
                                                     ProfileReview review) {
        return OnboardingStatusAssembler.assemble(new Inputs(user, org, account, review, false, false, false, false,
                PORTAL));
    }

    private static OrganizationEntity kernelOrg(String governance) {
        return OrganizationEntity.builder().id(UUID.randomUUID()).name("Rental K2")
                .kernelOrganizationId(UUID.randomUUID()).governanceStatus(governance).build();
    }

    @Test
    void nouveauCompte_telephone() {
        OnboardingStatusResponse status = assemble(owner(), null, new AccountState(false, false, null, null), null);

        assertThat(status.nextStep()).isEqualTo("PHONE");
        assertThat(status.kind()).isEqualTo("ORGANIZATION");
        assertThat(status.phoneVerified()).isFalse();
        assertThat(status.businessActor()).isFalse();
        assertThat(status.organization()).isNull();
        assertThat(status.portalUrl()).isEqualTo(PORTAL);
        assertThat(status.profileMissing()).isEmpty();
    }

    @Test
    void telephoneVerifie_profil() {
        OnboardingStatusResponse status = assemble(owner(), null, new AccountState(true, false, null, null), null);

        assertThat(status.nextStep()).isEqualTo("BUSINESS_PROFILE");
        assertThat(status.phoneVerified()).isTrue();
    }

    @Test
    void profilExistantIncomplet_resteSurLeProfil_etChampsManquants() {
        ProfileReview review = new ProfileReview(List.of(
                new ReviewField("name", "PROVIDED"),
                new ReviewField("niu", "MISSING"),
                new ReviewField("tradeRegistryNumber", "MISSING"),
                new ReviewField("businessAddress", "EMPTY"),
                new ReviewField("contactPhone", "VERIFIED"),
                new ReviewField("mfaEnabled", "MISSING")),
                false, List.of(), "2027-02-16T17:18:09Z", false);

        OnboardingStatusResponse status = assemble(owner(), null, new AccountState(true, false, "a-1", null), review);

        // NIU, RCCM et adresse manquants : Yowyob bloquerait le compte, l'assistant reste sur le profil.
        assertThat(status.nextStep()).isEqualTo("BUSINESS_PROFILE");
        assertThat(status.businessActor()).isTrue();
        assertThat(status.profileMissing()).containsExactly("NIU", "RCCM", "ADRESSE");
        assertThat(status.profileDeadline()).isEqualTo("2027-02-16T17:18:09Z");
    }

    @Test
    void sansChamps_libellesManquantsTraduits() {
        ProfileReview review = new ProfileReview(List.of(), false,
                List.of("NIU", "Registre du commerce (RCCM)", "Adresse", "Double authentification"), null, false);

        assertThat(OnboardingStatusAssembler.profileMissing(review)).containsExactly("NIU", "RCCM", "ADRESSE");
    }

    @Test
    void organisationApprouvee_sansMfa_mfa() {
        OnboardingStatusResponse status = assemble(owner(), kernelOrg("APPROVED"),
                new AccountState(true, false, "a-1", null), null);

        assertThat(status.nextStep()).isEqualTo("MFA");
        assertThat(status.organization().name()).isEqualTo("Rental K2");
        assertThat(status.organization().governanceStatus()).isEqualTo("APPROVED");
    }

    @Test
    void organisationEnAttente_avecMfa_attente() {
        OnboardingStatusResponse status = assemble(owner(), kernelOrg("PENDING_APPROVAL"),
                new AccountState(true, true, "a-1", null), null);

        assertThat(status.nextStep()).isEqualTo("PENDING_APPROVAL");
    }

    @Test
    void toutFait_done() {
        OnboardingStatusResponse status = assemble(owner(), kernelOrg("APPROVED"),
                new AccountState(true, true, "a-1", null), null);

        assertThat(status.nextStep()).isEqualTo("DONE");
    }

    @Test
    void organisationLocaleNonLieeAuKernel_ignoree() {
        OrganizationEntity local = OrganizationEntity.builder().id(UUID.randomUUID()).name("Locale").build();

        OnboardingStatusResponse status = assemble(owner(), local, new AccountState(true, false, "a-1", null), null);

        assertThat(status.nextStep()).isEqualTo("ORGANIZATION");
        assertThat(status.organization()).isNull();
    }

    @Test
    void kernelMuet_deductionDepuisLaBaseLocale() {
        UserEntity user = owner();
        assertThat(assemble(user, null, null, null).nextStep()).isEqualTo("PHONE");

        user.setPhone("+237690000000");
        assertThat(assemble(user, null, null, null).nextStep()).isEqualTo("BUSINESS_PROFILE");

        user.setKernelBusinessActorId(UUID.randomUUID());
        assertThat(assemble(user, null, null, null).nextStep()).isEqualTo("ORGANIZATION");

        // Organisation liée + jeton d'espace (entrée dans l'espace = MFA déjà passé) : terminé.
        OnboardingStatusResponse withSpace = OnboardingStatusAssembler.assemble(new Inputs(user,
                kernelOrg("APPROVED"), null, null, true, false, false, false, PORTAL));
        assertThat(withSpace.nextStep()).isEqualTo("DONE");
        // Sans jeton d'espace : MFA inconnu, on le propose.
        assertThat(assemble(user, kernelOrg("APPROVED"), null, null).nextStep()).isEqualTo("MFA");
    }

    @Test
    void mfaConfirmeRecemment_etCodesEnAttente() {
        UserEntity user = owner();
        OnboardingStatusResponse confirmed = OnboardingStatusAssembler.assemble(new Inputs(user,
                kernelOrg("APPROVED"), new AccountState(true, false, "a-1", null), null, false, true, false, true,
                PORTAL));
        assertThat(confirmed.mfaEnabled()).isTrue();
        assertThat(confirmed.mfaCodePending()).isFalse();
        assertThat(confirmed.nextStep()).isEqualTo("DONE");

        OnboardingStatusResponse pending = OnboardingStatusAssembler.assemble(new Inputs(user, null,
                new AccountState(false, false, null, null), null, false, false, true, false, PORTAL));
        assertThat(pending.phoneCodePending()).isTrue();
    }

    @Test
    void freelance() {
        UserEntity user = owner();
        user.setAccountType("FREELANCE");

        assertThat(assemble(user, null, null, null).kind()).isEqualTo("FREELANCE");
    }
}
