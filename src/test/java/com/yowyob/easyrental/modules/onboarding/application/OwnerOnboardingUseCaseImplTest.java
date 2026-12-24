package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.application.OnboardingChallengeStore.Purpose;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.AccountState;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.OtpChallenge;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest;
import com.yowyob.easyrental.modules.onboarding.dto.ChallengeResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.onboarding.dto.PhoneVerificationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.VerificationCodeRequest;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Étapes téléphone, profil professionnel, MFA et calcul de l'état (Kernel simulé par mock). */
@ExtendWith(MockitoExtension.class)
class OwnerOnboardingUseCaseImplTest {

    private static final String EMAIL = "jean@gmail.com";
    private static final String SPACE_TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    @Mock
    private OwnerOnboardingKernelPort kernelPort;
    @Mock
    private OwnerOrganizationOnboardingService organizationService;
    @Mock
    private KernelOwnerOrganizationSyncService syncService;
    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private OrganizationRepositoryPort organizationRepository;

    private KernelSessionStore store;
    private OnboardingChallengeStore challenges;
    private KernelClientProperties properties;
    private OwnerOnboardingUseCaseImpl useCase;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        store = new KernelSessionStore();
        challenges = new OnboardingChallengeStore();
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        useCase = new OwnerOnboardingUseCaseImpl(kernelPort, new OwnerKernelSessions(store, kernelPort), challenges,
                organizationService, syncService, userRepository, organizationRepository, properties);
        user = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).role("ORGANIZATION").accountType("COMPANY")
                .kernelPrincipal("jean.dupont").build();
        store.storeSession(EMAIL, "system-token", "system-refresh", null);
        lenient().when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(user));
        lenient().when(userRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        lenient().when(organizationRepository.findByOwnerId(any())).thenReturn(Mono.empty());
        lenient().when(kernelPort.businessActorReview(any())).thenReturn(Mono.error(
                new KernelCallException("PROFILE_REVIEW", 404, null)));
    }

    private <T> Mono<T> asOwner(Mono<T> mono) {
        return mono.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                new UsernamePasswordAuthenticationToken(EMAIL, null, List.of())));
    }

    // ---------------------------------------------------------------- téléphone

    @Test
    void telephone_demandeGardeLeDefiCoteServeur() {
        when(kernelPort.requestPhoneVerification(any(), eq("+237690000045")))
                .thenReturn(Mono.just(new OtpChallenge("chal-1", 300)));

        ChallengeResponse response = asOwner(useCase.requestPhoneCode(
                new PhoneVerificationRequest("+237 6 90 00 00 45"))).block();

        assertThat(response.expiresInSeconds()).isEqualTo(300);
        assertThat(challenges.get(EMAIL, Purpose.PHONE)).hasValueSatisfying(c -> {
            assertThat(c.token()).isEqualTo("chal-1");
            assertThat(c.phone()).isEqualTo("+237690000045");
        });
        ArgumentCaptor<Session> session = ArgumentCaptor.forClass(Session.class);
        verify(kernelPort).requestPhoneVerification(session.capture(), eq("+237690000045"));
        assertThat(session.getValue().accessToken()).isEqualTo("system-token");
        assertThat(session.getValue().tenantId()).isNull();
    }

    @Test
    void telephone_numeroInvalide_400SansAppel() {
        // « 690000000 » est désormais accepté (complété en +237) : on teste un fixe et un numéro étranger,
        // refusés car le code part par SMS sur un mobile camerounais.
        StepVerifier.create(asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("222123456"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST
                        && ex.getMessage().contains("fixes"))
                .verify();
        StepVerifier.create(asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("+33612345678"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST)
                .verify();
        verify(kernelPort, never()).requestPhoneVerification(any(), any());
    }

    @Test
    void telephone_numeroLocal_completeEnE164() {
        when(kernelPort.requestPhoneVerification(any(), eq("+237690000045")))
                .thenReturn(Mono.just(new OtpChallenge("chal-2", 300)));

        asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("690 00 00 45"))).block();

        verify(kernelPort).requestPhoneVerification(any(), eq("+237690000045"));
    }

    @Test
    void telephone_numeroDejaUtilise_409_tropDeDemandes_429() {
        when(kernelPort.requestPhoneVerification(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("PHONE_REQUEST", 409, "PHONE_ALREADY_USED")))
                .thenReturn(Mono.error(new KernelCallException("PHONE_REQUEST", 429, null)));

        StepVerifier.create(asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("+237690000045"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT
                        && h.getMessage().contains("déjà utilisé"))
                .verify();
        StepVerifier.create(asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("+237690000045"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.TOO_MANY_REQUESTS && h.getMessage().contains("minute"))
                .verify();
    }

    @Test
    void telephone_confirmationMemoriseLeNumeroEtRenvoieLEtat() {
        challenges.put(EMAIL, Purpose.PHONE, "chal-1", "+237690000045", 300);
        when(kernelPort.confirmPhoneVerification(any(), eq("chal-1"), eq("123456"))).thenReturn(Mono.empty());
        when(kernelPort.currentAccount(any())).thenReturn(Mono.just(new AccountState(true, false, null, null)));

        OnboardingStatusResponse status = asOwner(useCase.confirmPhone(new VerificationCodeRequest(" 123 456 ")))
                .block();

        assertThat(status.nextStep()).isEqualTo("BUSINESS_PROFILE");
        assertThat(status.phoneVerified()).isTrue();
        assertThat(status.phoneCodePending()).isFalse();
        assertThat(user.getPhone()).isEqualTo("+237690000045");
        assertThat(challenges.isPending(EMAIL, Purpose.PHONE)).isFalse();
    }

    @Test
    void telephone_codeFaux_400EtDefiConserve() {
        challenges.put(EMAIL, Purpose.PHONE, "chal-1", "+237690000045", 300);
        when(kernelPort.confirmPhoneVerification(any(), any(), any()))
                .thenReturn(Mono.error(new KernelCallException("PHONE_CONFIRM", 400, "OTP_INVALID")));

        StepVerifier.create(asOwner(useCase.confirmPhone(new VerificationCodeRequest("000000"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.BAD_REQUEST
                        && h.getMessage().contains("Code invalide"))
                .verify();
        assertThat(challenges.isPending(EMAIL, Purpose.PHONE)).isTrue();
        verify(userRepository, never()).save(any());
    }

    @Test
    void telephone_sansDefi_codeExpire() {
        StepVerifier.create(asOwner(useCase.confirmPhone(new VerificationCodeRequest("123456"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getMessage().contains("expiré"))
                .verify();
    }

    @Test
    void sansSessionKernel_401() {
        store.evict(EMAIL);

        StepVerifier.create(asOwner(useCase.requestPhoneCode(new PhoneVerificationRequest("+237690000045"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.UNAUTHORIZED)
                .verify();
    }

    @Test
    void jetonSystemeExpire_renouveleParLeRefreshToken() {
        // Simule l'expiration du jeton système : on ne garde que le refresh token.
        KernelSessionStore expired = new KernelSessionStore() {
            @Override
            public Optional<String> resolveSystemToken(String email) {
                return Optional.empty();
            }
        };
        expired.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        expired.storeSystemSession(EMAIL, "old", "system-refresh");
        OwnerKernelSessions sessions = new OwnerKernelSessions(expired, kernelPort);
        when(kernelPort.refreshSystemSession("system-refresh"))
                .thenReturn(Mono.just(new Session("fresh-system", "r2", null)));

        Optional<Session> system = sessions.system(EMAIL).block();

        assertThat(system).hasValueSatisfying(s -> assertThat(s.accessToken()).isEqualTo("fresh-system"));
        assertThat(expired.resolve(EMAIL)).contains("space-token");
    }

    // ---------------------------------------------------------------- profil professionnel

    @Test
    void profil_creationDansLeTenantSysteme() {
        user.setPhone("+237690000045");
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.empty()));
        when(kernelPort.createBusinessActor(any(), any())).thenReturn(Mono.just(
                "7c9e6679-7425-40de-944b-e07fc1f90ae7"));
        when(kernelPort.currentAccount(any())).thenReturn(Mono.just(new AccountState(true, false,
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", null)));

        OnboardingStatusResponse status = asOwner(useCase.saveBusinessProfile(
                new BusinessProfileRequest("Rental K2", "M000123456789A", "RC/DLA/2020/B/1234",
                        " Rue Njo-Njo, Douala "))).block();

        assertThat(status.nextStep()).isEqualTo("ORGANIZATION");
        assertThat(user.getKernelBusinessActorId()).hasToString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<Session> session = ArgumentCaptor.forClass(Session.class);
        verify(kernelPort).createBusinessActor(session.capture(), payload.capture());
        assertThat(session.getValue().tenantId()).isNull();
        assertThat(payload.getValue())
                .containsEntry("name", "Rental K2")
                .containsEntry("role", "OWNER")
                .containsEntry("type", "BUSINESS")
                .containsEntry("isIndividual", false)
                .containsEntry("isActive", true)
                .containsEntry("contactPhone", "+237690000045")
                .containsEntry("niu", "M000123456789A")
                .containsEntry("tradeRegistryNumber", "RC/DLA/2020/B/1234")
                .containsEntry("businessAddress", "Rue Njo-Njo, Douala");
        assertThat((String) payload.getValue().get("businessId")).startsWith("ER-");
        verify(kernelPort, never()).updateBusinessActor(any(), any());
    }

    @Test
    void profil_existant_miseAJourAvecLesChampsExistants() {
        user.setAccountType("FREELANCE");
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.of(new BusinessActorProfile(
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", "Ancien", "ER-OLD", true, "+237690000045", "M0123",
                null, "Douala")))) ;
        when(kernelPort.updateBusinessActor(any(), any())).thenReturn(Mono.empty());
        when(kernelPort.currentAccount(any())).thenReturn(Mono.just(new AccountState(true, false, "x", null)));

        asOwner(useCase.saveBusinessProfile(new BusinessProfileRequest("Nouveau", "M000999888777B", "RC/DLA/2026",
                "Akwa, Douala")))
                .block();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(kernelPort).updateBusinessActor(any(), payload.capture());
        assertThat(payload.getValue())
                .containsEntry("name", "Nouveau")
                .containsEntry("businessId", "ER-OLD")
                .containsEntry("niu", "M000999888777B")
                .containsEntry("tradeRegistryNumber", "RC/DLA/2026")
                .containsEntry("businessAddress", "Akwa, Douala")
                .containsEntry("contactPhone", "+237690000045")
                .containsEntry("isIndividual", true);
        verify(kernelPort, never()).createBusinessActor(any(), any());
        assertThat(user.getKernelBusinessActorId()).isNotNull();
    }

    @Test
    void profil_telephoneNonVerifie_428() {
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.empty()));
        when(kernelPort.currentAccount(any())).thenReturn(Mono.just(new AccountState(false, false, null, null)));
        when(kernelPort.createBusinessActor(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("BUSINESS_ACTOR_CREATE", 428, null)));

        StepVerifier.create(asOwner(useCase.saveBusinessProfile(new BusinessProfileRequest("Rental", "M000123456789A",
                        "RC/DLA/2020/B/1234", "Rue Njo-Njo, Douala"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.PRECONDITION_REQUIRED && h.getMessage().contains("téléphone"))
                .verify();
    }

    @Test
    void profil_jamaisAvecUnJetonDEspace() {
        store.evict(EMAIL);
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);

        StepVerifier.create(asOwner(useCase.saveBusinessProfile(new BusinessProfileRequest("Rental", "M000123456789A",
                        "RC/DLA/2020/B/1234", "Rue Njo-Njo, Douala"))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.UNAUTHORIZED)
                .verify();
        verify(kernelPort, never()).createBusinessActor(any(), any());
        verify(kernelPort, never()).myBusinessActor(any());
    }

    @Test
    void profil_nomCommercialObligatoire() {
        StepVerifier.create(asOwner(useCase.saveBusinessProfile(new BusinessProfileRequest(" ", null, null, null))))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST)
                .verify();
    }

    // ---------------------------------------------------------------- MFA

    @Test
    void mfa_demandePuisConfirmation() {
        when(kernelPort.enableMfa(any(), eq("EMAIL"))).thenReturn(Mono.just(new OtpChallenge("mfa-chal", 300)));
        when(kernelPort.confirmMfa(any(), eq("mfa-chal"), eq("654321"))).thenReturn(Mono.empty());
        when(kernelPort.currentAccount(any())).thenReturn(Mono.error(new KernelCallException("ME", 503, null)));
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).name("Rental K2")
                .kernelOrganizationId(UUID.randomUUID()).governanceStatus("APPROVED").build();
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.just(org));

        ChallengeResponse challenge = asOwner(useCase.requestMfaCode()).block();
        assertThat(challenge.expiresInSeconds()).isEqualTo(300);
        assertThat(asOwner(useCase.status()).block().mfaCodePending()).isTrue();

        OnboardingStatusResponse status = asOwner(useCase.confirmMfa(new VerificationCodeRequest("654321")))
                .block();

        // /api/users/me en panne : la confirmation récente suffit.
        assertThat(status.mfaEnabled()).isTrue();
        assertThat(status.nextStep()).isEqualTo("DONE");
        assertThat(status.mfaCodePending()).isFalse();
    }

    @Test
    void mfa_avecSeulementUnJetonDEspace() {
        store.evict(EMAIL);
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        when(kernelPort.enableMfa(any(), eq("EMAIL"))).thenReturn(Mono.just(new OtpChallenge("mfa-chal", 300)));

        asOwner(useCase.requestMfaCode()).block();

        ArgumentCaptor<Session> session = ArgumentCaptor.forClass(Session.class);
        verify(kernelPort).enableMfa(session.capture(), eq("EMAIL"));
        assertThat(session.getValue().tenantId()).isEqualTo(SPACE_TENANT);
    }

    @Test
    void mfa_dejaActive_409() {
        when(kernelPort.enableMfa(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("MFA_ENABLE", 409, "MFA_ALREADY_ENABLED")));

        StepVerifier.create(asOwner(useCase.requestMfaCode()))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT)
                .verify();
    }

    // ---------------------------------------------------------------- état

    @Test
    void etat_kernelEnPanne_pasDe500() {
        user.setPhone("+237690000045");
        when(kernelPort.currentAccount(any())).thenReturn(Mono.error(new KernelCallException("ME", 0, "TIMEOUT")));

        OnboardingStatusResponse status = asOwner(useCase.status()).block();

        assertThat(status.nextStep()).isEqualTo("BUSINESS_PROFILE");
        assertThat(status.portalUrl()).isEqualTo("https://dev.yowyob.com");
    }

    @Test
    void etat_sansAucuneSession_deductionLocale() {
        store.evict(EMAIL);

        OnboardingStatusResponse status = asOwner(useCase.status()).block();

        assertThat(status.nextStep()).isEqualTo("PHONE");
        verify(kernelPort, never()).currentAccount(any());
    }

    @Test
    void etat_espaceOuvert_synchroniseLesOrganisations() {
        store.evict(EMAIL);
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).name("Rental K2")
                .kernelOrganizationId(UUID.randomUUID()).governanceStatus("APPROVED").build();
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.empty(), Mono.just(org));
        when(syncService.syncOwnerOrganizations(any(), eq("space-token"), eq(SPACE_TENANT))).thenReturn(Mono.empty());

        OnboardingStatusResponse status = asOwner(useCase.status()).block();

        assertThat(status.organization().name()).isEqualTo("Rental K2");
        assertThat(status.nextStep()).isEqualTo("DONE");
        verify(syncService).syncOwnerOrganizations(any(), anyString(), eq(SPACE_TENANT));
    }

    @Test
    void etat_integrationDesactivee_done() {
        properties.setIntegrationEnabled(false);

        OnboardingStatusResponse status = asOwner(useCase.status()).block();

        assertThat(status.nextStep()).isEqualTo("DONE");
        verify(kernelPort, never()).currentAccount(any());
    }

    @Test
    void masquageDuNumero() {
        assertThat(PhoneNumbers.mask("+237690000045")).isEqualTo("+2376******45");
        assertThat(PhoneNumbers.normalize("00237 690-00-00-45", PhoneNumbers.Kind.MOBILE_CM))
                .contains("+237690000045");
    }

    @Test
    void profilProfessionnel_niuRccmAdresseObligatoires() {
        assertThat(OwnerOnboardingUseCaseImpl.businessProfileError(
                new com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest(
                        "Global Rent", "M000123456789A", "RC/DLA/2020/B/1234", "Rue Njo-Njo, Bonapriso, Douala")))
                .isNull();
        assertThat(OwnerOnboardingUseCaseImpl.businessProfileError(
                new com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest(
                        "Global Rent", null, "RC/DLA/2020/B/1234", "Rue Njo-Njo, Douala")))
                .contains("obligatoires");
        assertThat(OwnerOnboardingUseCaseImpl.businessProfileError(
                new com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest(
                        "Global Rent", "M000 1234", "RC/DLA/2020/B/1234", "Rue Njo-Njo, Douala")))
                .contains("NIU invalide");
        assertThat(OwnerOnboardingUseCaseImpl.businessProfileError(
                new com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest(
                        "Global Rent", "M000123456789A", "RC#1", "Rue Njo-Njo, Douala")))
                .contains("RCCM invalide");
    }
}
