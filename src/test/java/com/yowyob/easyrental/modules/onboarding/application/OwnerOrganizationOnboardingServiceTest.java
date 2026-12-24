package com.yowyob.easyrental.modules.onboarding.application;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yowyob.easyrental.kernel.application.KernelOrganizationBootstrapService;
import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.Outcome;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.SpaceLogin;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.CreatedOrganization;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SpaceCreation;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OrganizationCreationResponse;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Étape « Organisation » : entrée dans l'espace, création, et correspondance des résultats. */
@ExtendWith(MockitoExtension.class)
class OwnerOrganizationOnboardingServiceTest {

    private static final String EMAIL = "jean@gmail.com";
    private static final String SPACE_TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";
    private static final UUID ACTOR_ID = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");
    private static final String KERNEL_ORG_ID = "0b6f4f3e-55a4-4c55-a1c2-6a7d1b2c3d4e";

    @Mock
    private OwnerOnboardingKernelPort kernelPort;
    @Mock
    private KernelOwnerSpaceService ownerSpaceService;
    @Mock
    private KernelOrganizationBootstrapService bootstrapService;
    @Mock
    private KernelOwnerOrganizationSyncService syncService;
    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private OwnerOrganizationProfileFiller profileFiller;

    private KernelSessionStore store;
    private OwnerOrganizationOnboardingService service;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        store = new KernelSessionStore();
        KernelClientProperties properties = new KernelClientProperties();
        service = new OwnerOrganizationOnboardingService(kernelPort, new OwnerKernelSessions(store, kernelPort),
                ownerSpaceService, bootstrapService, syncService, organizationRepository, userRepository, properties,
                profileFiller);
        user = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).role("ORGANIZATION").accountType("COMPANY")
                .kernelPrincipal("jean.dupont").kernelBusinessActorId(ACTOR_ID).build();
        store.storeSession(EMAIL, "system-token", "system-refresh", null);
        lenient().when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.empty());
        lenient().when(bootstrapService.subscribeDefaultServices(any(), any())).thenReturn(Mono.empty());
        lenient().when(syncService.syncCreatedOrganization(any(), any(), anyString(), any())).thenReturn(Mono.empty());
        lenient().when(userRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        lenient().when(profileFiller.fill(any(), any(), any())).thenAnswer(inv -> Mono.just(inv.getArgument(1)));
    }

    private static SpaceLogin authenticated() {
        return new SpaceLogin(Outcome.AUTHENTICATED,
                KernelLoginResult.authenticated("space-token", "space-refresh", "jean.dupont", EMAIL), SPACE_TENANT);
    }

    private static CreatedOrganization created(String governance) {
        return new CreatedOrganization(KERNEL_ORG_ID, governance,
                JsonNodeFactory.instance.objectNode().put("id", KERNEL_ORG_ID).put("shortName", "Rental K2"));
    }

    @Test
    void sansEspace_creeLEspacePuisLOrganisation_CREATED() {
        when(ownerSpaceService.openOwnerSpace("jean.dupont", "Secret#2026x", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.NO_SPACE, null, null)), Mono.just(authenticated()));
        when(kernelPort.createSpace(any(), eq("Rental K2"))).thenReturn(Mono.just(
                new SpaceCreation(SPACE_TENANT, null, null)));
        when(kernelPort.createOrganization(any(), any())).thenReturn(Mono.just(created("APPROVED")));
        OrganizationEntity local = OrganizationEntity.builder().id(UUID.randomUUID()).name("Rental K2")
                .status("ACTIVE").governanceStatus("APPROVED").kernelOrganizationId(UUID.fromString(KERNEL_ORG_ID))
                .build();
        when(organizationRepository.findByKernelOrganizationId(UUID.fromString(KERNEL_ORG_ID)))
                .thenReturn(Mono.just(local));

        OrganizationCreationResponse response = service.create(user,
                new OnboardingOrganizationRequest("  Rental   K2 ", "Secret#2026x")).block();

        assertThat(response.result()).isEqualTo("CREATED");
        assertThat(response.organization().id()).isEqualTo(local.getId());
        assertThat(response.organization().status()).isEqualTo("ACTIVE");
        assertThat(response.portalUrl()).isEqualTo("https://dev.yowyob.com");

        ArgumentCaptor<Session> spaceSystem = ArgumentCaptor.forClass(Session.class);
        verify(kernelPort).createSpace(spaceSystem.capture(), eq("Rental K2"));
        assertThat(spaceSystem.getValue().accessToken()).isEqualTo("system-token");
        assertThat(spaceSystem.getValue().tenantId()).isNull();

        ArgumentCaptor<Session> orgSession = ArgumentCaptor.forClass(Session.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(kernelPort).createOrganization(orgSession.capture(), payload.capture());
        assertThat(orgSession.getValue().accessToken()).isEqualTo("space-token");
        assertThat(orgSession.getValue().tenantId()).isEqualTo(SPACE_TENANT);
        assertThat(payload.getValue())
                .containsEntry("businessActorId", ACTOR_ID.toString())
                .containsEntry("service", "COMOPS")
                .containsEntry("shortName", "Rental K2")
                .containsEntry("longName", "Rental K2")
                .containsEntry("isIndividualBusiness", false)
                .containsEntry("email", EMAIL);
        assertThat((String) payload.getValue().get("code")).matches("RENTAL-K2-[A-Z0-9]{4}");

        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(bootstrapService).subscribeDefaultServices(eq(UUID.fromString(KERNEL_ORG_ID)), ctx.capture());
        assertThat(ctx.getValue().bearerToken()).contains("space-token");
        assertThat(ctx.getValue().tenantId()).contains(SPACE_TENANT);
        verify(syncService).syncCreatedOrganization(eq(user), any(), eq("space-token"), eq(SPACE_TENANT));

        // Jeton d'espace en session principale, jeton système mis de côté.
        assertThat(store.resolve(EMAIL)).contains("space-token");
        assertThat(store.resolveTenantId(EMAIL)).contains(SPACE_TENANT);
        assertThat(store.resolveSystemToken(EMAIL)).contains("system-token");
    }

    @Test
    void espaceDejaOuvert_pasDeMotDePasse_PENDING_APPROVAL() {
        store.storeSession(EMAIL, "space-token", "space-refresh", SPACE_TENANT);
        when(kernelPort.createOrganization(any(), any())).thenReturn(Mono.just(created("PENDING_APPROVAL")));
        when(organizationRepository.findByKernelOrganizationId(any())).thenReturn(Mono.empty());

        OrganizationCreationResponse response = service.create(user,
                new OnboardingOrganizationRequest("Rental K2", null)).block();

        assertThat(response.result()).isEqualTo("PENDING_APPROVAL");
        assertThat(response.organization().id()).isEqualTo(UUID.fromString(KERNEL_ORG_ID));
        assertThat(response.organization().governanceStatus()).isEqualTo("PENDING_APPROVAL");
        verify(ownerSpaceService, never()).openOwnerSpace(any(), any(), any());
    }

    @ParameterizedTest
    @CsvSource({
        "409, BUSINESS_ACTOR_NOT_APPROVED",
        "403, ORGANIZATION_OWNED_BY_SYSTEM_ADMIN",
        "403, ORGANIZATION_ON_SYSTEM_TENANT",
        "400, VALIDATION_ERROR"
    })
    void refusDuKernel_PORTAL_REQUIRED(int status, String errorCode) {
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        when(kernelPort.createOrganization(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("ORGANIZATION_CREATE", status, errorCode)));

        OrganizationCreationResponse response = service.create(user,
                new OnboardingOrganizationRequest("Rental K2", null)).block();

        assertThat(response.result()).isEqualTo("PORTAL_REQUIRED");
        assertThat(response.organization()).isNull();
        assertThat(response.portalUrl()).isEqualTo("https://dev.yowyob.com");
        verify(bootstrapService, never()).subscribeDefaultServices(any(), any());
        verify(kernelPort, times(1)).createOrganization(any(), any());
    }

    @Test
    void conflitDeCode_unSeulNouvelEssai() {
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        when(kernelPort.createOrganization(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("ORGANIZATION_CREATE", 409, "ORGANIZATION_CODE_TAKEN")))
                .thenReturn(Mono.just(created("APPROVED")));
        when(organizationRepository.findByKernelOrganizationId(any())).thenReturn(Mono.empty());

        OrganizationCreationResponse response = service.create(user,
                new OnboardingOrganizationRequest("Rental K2", null)).block();

        assertThat(response.result()).isEqualTo("CREATED");
        verify(kernelPort, times(2)).createOrganization(any(), any());
    }

    @Test
    void kernelEnPanne_503() {
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        when(kernelPort.createOrganization(any(), any()))
                .thenReturn(Mono.error(new KernelCallException("ORGANIZATION_CREATE", 502, null)));

        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest("Rental K2", null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.SERVICE_UNAVAILABLE)
                .verify();
    }

    @Test
    void sansJetonDEspaceNiMotDePasse_428() {
        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest("Rental K2", null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.PRECONDITION_REQUIRED)
                .verify();
        verify(kernelPort, never()).createOrganization(any(), any());
    }

    @Test
    void motDePasseIncorrect_400() {
        when(ownerSpaceService.openOwnerSpace(any(), any(), any()))
                .thenReturn(Mono.error(new ValidationException("KERNEL_DISCOVER_FAILED: HTTP 401 AUTH_INVALID")));

        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest("Rental K2", "mauvais")))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST && h.getMessage().contains("Mot de passe"))
                .verify();
    }

    @Test
    void espaceAvecMfa_409ReconnexionDemandee() {
        when(ownerSpaceService.openOwnerSpace(any(), any(), any())).thenReturn(Mono.just(new SpaceLogin(
                Outcome.MFA_REQUIRED, KernelLoginResult.mfaRequired("mfa-1", "EMAIL"), SPACE_TENANT)));

        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest("Rental K2", "Secret#2026x")))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT)
                .verify();
        verify(kernelPort, never()).createSpace(any(), any());
    }

    @Test
    void organisationDejaLiee_idempotent() {
        OrganizationEntity existing = OrganizationEntity.builder().id(UUID.randomUUID()).name("Rental K2")
                .kernelOrganizationId(UUID.randomUUID()).governanceStatus("APPROVED").build();
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.just(existing));

        OrganizationCreationResponse response = service.create(user,
                new OnboardingOrganizationRequest("Autre nom", null)).block();

        assertThat(response.result()).isEqualTo("CREATED");
        assertThat(response.organization().id()).isEqualTo(existing.getId());
        verify(kernelPort, never()).createOrganization(any(), any());
    }

    @Test
    void profilBusinessActorLuAuKernelEtMemorise() {
        user.setKernelBusinessActorId(null);
        store.storeSession(EMAIL, "space-token", null, SPACE_TENANT);
        store.storeSystemSession(EMAIL, "system-token", null);
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.of(new BusinessActorProfile(
                ACTOR_ID.toString(), "Agence", "ER-1", false, null, null, null, null))));
        when(kernelPort.createOrganization(any(), any())).thenReturn(Mono.just(created("APPROVED")));
        when(organizationRepository.findByKernelOrganizationId(any())).thenReturn(Mono.empty());

        service.create(user, new OnboardingOrganizationRequest("Rental K2", null)).block();

        ArgumentCaptor<Session> session = ArgumentCaptor.forClass(Session.class);
        verify(kernelPort).myBusinessActor(session.capture());
        assertThat(session.getValue().tenantId()).isNull();
        assertThat(user.getKernelBusinessActorId()).isEqualTo(ACTOR_ID);
        verify(userRepository).save(user);
    }

    @Test
    void sansProfilBusinessActor_409() {
        user.setKernelBusinessActorId(null);
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.empty()));

        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest("Rental K2", "Secret#2026x")))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.CONFLICT && h.getMessage().contains("profil"))
                .verify();
    }

    @Test
    void nomInvalide_400() {
        StepVerifier.create(service.create(user, new OnboardingOrganizationRequest(" ", null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST)
                .verify();
    }

    @Test
    void codeOrganisation() {
        assertThat(OwnerOrganizationOnboardingService.organizationCode("Location Élégance & Fils"))
                .matches("LOCATION-ELEGANCE-FI-[A-Z0-9]{4}");
        assertThat(OwnerOrganizationOnboardingService.organizationCode("***")).matches("ORG-[A-Z0-9]{4}");
    }
}
