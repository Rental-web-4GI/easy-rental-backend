package com.yowyob.easyrental.modules.organization.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.audit.domain.port.in.AuditUseCase;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.application.KernelLocalOrganizationLinkService;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.media.domain.port.in.MediaUseCase;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.organization.dto.OrgResponseDTO;
import com.yowyob.easyrental.modules.organization.dto.OrgUpdateDTO;
import com.yowyob.easyrental.modules.organization.mapper.OrgMapper;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.SubscriptionPlanEntity;
import com.yowyob.easyrental.modules.subscription.dto.SubscriptionResponseDTO;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpStatus;
import org.junit.jupiter.api.Test;
import com.yowyob.easyrental.shared.enums.PaymentMethod;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.any;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrganizationUseCaseImplTest {

    @Mock private OrganizationRepositoryPort organizationRepository;
    @Mock private SubscriptionPlanRepositoryPort planRepository;
    @Mock private OrgMapper orgMapper;
    @Mock private MediaUseCase mediaService;
    @Mock private UserRepositoryPort userRepository;
    @Mock private SubscriptionUseCase subscriptionUseCase;
    @Mock private KernelClientProperties kernelProperties;
    @Mock private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock private KernelLocalOrganizationLinkService kernelLocalOrganizationLinkService;
    @Mock private AgencyRepositoryPort agencyRepositoryPort;
    @Mock private AuditUseCase auditUseCase;

    private OrganizationUseCaseImpl organizationUseCase;

    @BeforeEach
    void setUp() {
        organizationUseCase = new OrganizationUseCaseImpl(
                organizationRepository,
                planRepository,
                orgMapper,
                mediaService,
                userRepository,
                subscriptionUseCase,
                kernelProperties,
                kernelOrganizationAdapter,
                kernelLocalOrganizationLinkService,
                agencyRepositoryPort,
                auditUseCase);
        lenient().when(kernelProperties.isIntegrationEnabled()).thenReturn(false);
        lenient().when(kernelLocalOrganizationLinkService.ensureLocalOrganization(any(), any()))
                .thenReturn(Mono.empty());
    }

    @Test
    void shouldGetOrganization() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = OrganizationEntity.builder().id(id).name("Org").build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        when(organizationRepository.findById(id)).thenReturn(Mono.just(entity));
        when(orgMapper.toDto(entity)).thenReturn(dto);

        StepVerifier.create(organizationUseCase.getOrganization(id))
                .expectNext(dto)
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenOrganizationNotFound() {
        UUID id = UUID.randomUUID();
        when(organizationRepository.findById(id)).thenReturn(Mono.empty());

        StepVerifier.create(organizationUseCase.getOrganization(id))
                .expectError(RuntimeException.class)
                .verify();
    }

    @Test
    void shouldValidateQuotaForVehicle() {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentVehicles(1).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder().id(planId).maxVehicles(5).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(subscriptionUseCase.checkAndDowngrade(organization)).thenReturn(Mono.just(organization));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));

        StepVerifier.create(organizationUseCase.validateQuota(orgId, "VEHICLE"))
                .expectNext(true)
                .verifyComplete();
    }

    @Test
    void shouldValidateQuotaForAgencyDriverAndStaff() {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId)
                .currentAgencies(1).currentDrivers(2).currentUsers(3).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).maxAgencies(5).maxDrivers(5).maxUsers(5).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(subscriptionUseCase.checkAndDowngrade(any(OrganizationEntity.class))).thenReturn(Mono.just(organization));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));

        StepVerifier.create(organizationUseCase.validateQuota(orgId, "AGENCY"))
                .expectNext(true)
                .verifyComplete();
        StepVerifier.create(organizationUseCase.validateQuota(orgId, "DRIVER"))
                .expectNext(true)
                .verifyComplete();
        StepVerifier.create(organizationUseCase.validateQuota(orgId, "STAFF"))
                .expectNext(true)
                .verifyComplete();
        StepVerifier.create(organizationUseCase.validateQuota(orgId, "UNKNOWN"))
                .expectNext(false)
                .verifyComplete();
    }

    @Test
    void shouldUpdateOrganizationWithAllFields() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = OrganizationEntity.builder().id(id).name("Old").ownerId(OWNER_ID).build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        givenOwner();
        when(organizationRepository.findById(id)).thenReturn(Mono.just(entity));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(dto);

        OrgUpdateDTO updateDto = mock(OrgUpdateDTO.class);
        when(updateDto.name()).thenReturn("New");
        when(updateDto.description()).thenReturn("Desc");
        when(updateDto.address()).thenReturn("Addr");
        when(updateDto.city()).thenReturn("City");
        when(updateDto.postalCode()).thenReturn("12345");
        when(updateDto.region()).thenReturn("Region");
        when(updateDto.phone()).thenReturn("690000000");
        when(updateDto.email()).thenReturn("org@test.com");
        when(updateDto.website()).thenReturn("https://org.com");
        when(updateDto.timezone()).thenReturn("Africa/Douala");
        when(updateDto.logoUrl()).thenReturn("logo.png");
        when(updateDto.registrationNumber()).thenReturn("RC123");
        when(updateDto.taxNumber()).thenReturn("M000123456789A");
        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id, updateDto)))
                .expectNext(dto)
                .verifyComplete();
        assertThat(entity.getPhone()).isEqualTo("+237690000000");
    }

    @Test
    void updateOrganizationShouldPersistDriverRuleLogoAndLegalIds() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = OrganizationEntity.builder()
                .id(id).name("Old").ownerId(OWNER_ID).isDriverBookingRequired(false).build();
        givenOwner();
        when(organizationRepository.findById(id)).thenReturn(Mono.just(entity));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));
        OrgUpdateDTO updateDto = new OrgUpdateDTO("Kmer Auto", null, null, null, "00237", null, null, null,
                null, null, "media/logo.png", "RC/DLA/2020/B/1234", "M000123456789A", true);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id, updateDto)))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(entity.getName()).isEqualTo("Kmer Auto");
        assertThat(entity.getPostalCode()).isEqualTo("00237");
        assertThat(entity.getLogoUrl()).isEqualTo("media/logo.png");
        assertThat(entity.getRegistrationNumber()).isEqualTo("RC/DLA/2020/B/1234");
        assertThat(entity.getTaxNumber()).isEqualTo("M000123456789A");
        assertThat(entity.getIsDriverBookingRequired()).isTrue();
    }

    // ------------------------------------------------- « Paramètres de l'organisation » (PUT /api/org/{id})

    private static final UUID OWNER_ID = UUID.randomUUID();

    private void givenOwner() {
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(
                UserEntity.builder().id(OWNER_ID).email("owner@test.com").build()));
    }

    private static OrgUpdateDTO settings(String email, String website, String registrationNumber, String taxNumber) {
        return new OrgUpdateDTO(null, null, null, null, null, null, null, email, website, null, null,
                registrationNumber, taxNumber, null);
    }

    private OrganizationEntity ownedOrg(UUID id) {
        OrganizationEntity entity = OrganizationEntity.builder().id(id).name("Kmer Auto").ownerId(OWNER_ID)
                .email("contact@kmer.cm").website("www.kmer.cm").description("Location").address("Akwa")
                .registrationNumber("ANCIEN-FORMAT").taxNumber("vieux niu").build();
        givenOwner();
        when(organizationRepository.findById(id)).thenReturn(Mono.just(entity));
        return entity;
    }

    @Test
    void updateOrganization_parUnAutreProprietaire_estRefusee() {
        UUID id = UUID.randomUUID();
        OrganizationEntity foreign = OrganizationEntity.builder().id(id).ownerId(UUID.randomUUID()).build();
        givenOwner();
        when(organizationRepository.findById(id)).thenReturn(Mono.just(foreign));

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id, settings("a@b.cm", null, null, null))))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(HttpStatusException.class);
                    assertThat(((HttpStatusException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                })
                .verify();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void updateOrganization_emailMalForme_400EnFrancais() {
        UUID id = UUID.randomUUID();
        ownedOrg(id);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id,
                        settings("contact@kmer", null, null, null))))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(ValidationException.class);
                    assertThat(ex.getMessage()).isEqualTo(OrganizationRequestValidator.ERR_EMAIL);
                })
                .verify();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void updateOrganization_niuModifieInvalide_400() {
        UUID id = UUID.randomUUID();
        ownedOrg(id);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id, settings(null, null, null, "12345"))))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && OrganizationRequestValidator.ERR_NIU.equals(ex.getMessage()))
                .verify();
    }

    @Test
    void updateOrganization_siteAvecEspace_400() {
        UUID id = UUID.randomUUID();
        ownedOrg(id);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id,
                        settings(null, "www.kmer .cm", null, null))))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && OrganizationRequestValidator.ERR_WEBSITE.equals(ex.getMessage()))
                .verify();
    }

    @Test
    void updateOrganization_anciensRccmEtNiuInchanges_nebloquentPas_etNiuNormalise() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = ownedOrg(id);
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id,
                        settings(" agence@kmer.cm ", null, "ANCIEN-FORMAT", "VIEUX NIU"))))
                .expectNextCount(1)
                .verifyComplete();
        assertThat(entity.getEmail()).isEqualTo("agence@kmer.cm");
        assertThat(entity.getRegistrationNumber()).isEqualTo("ANCIEN-FORMAT");
        assertThat(entity.getTaxNumber()).isEqualTo("vieux niu");

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id,
                        settings(null, null, null, "m 000123456789 a"))))
                .expectNextCount(1)
                .verifyComplete();
        assertThat(entity.getTaxNumber()).isEqualTo("M000123456789A");
    }

    @Test
    void updateOrganization_chaineVide_effaceLesChampsFacultatifs_maisPasNomEmailVille() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = ownedOrg(id);
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));
        OrgUpdateDTO cleared = new OrgUpdateDTO("", "", "", "", "", "", "", "", "", null, "", "", "", false);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganization(id, cleared)))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(entity.getWebsite()).isNull();
        assertThat(entity.getDescription()).isNull();
        assertThat(entity.getAddress()).isNull();
        assertThat(entity.getRegistrationNumber()).isNull();
        assertThat(entity.getTaxNumber()).isNull();
        assertThat(entity.getName()).isEqualTo("Kmer Auto");
        assertThat(entity.getEmail()).isEqualTo("contact@kmer.cm");
        assertThat(entity.getIsDriverBookingRequired()).isFalse();
    }

    // ---------------------------------------------------------------- onboarding (POST /api/org/onboarding)

    private static OrgUpdateDTO localProfile() {
        return new OrgUpdateDTO("Kmer Auto", null, "Rue Njo-Njo", "Douala", null, null, null, null,
                null, null, "media/logo.png", "RC/DLA/2020/B/1234", "M000123456789A", null);
    }

    private <T> Mono<T> asOwner(Mono<T> mono) {
        return mono.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                new UsernamePasswordAuthenticationToken("owner@test.com", null)));
    }

    @Test
    void completeOnboarding_modeKernel_organisationLiee_metAJourSeulementLesChampsLocaux() {
        UserEntity owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        OrganizationEntity linked = OrganizationEntity.builder().id(UUID.randomUUID()).ownerId(owner.getId())
                .name("Kmer Auto").kernelOrganizationId(UUID.randomUUID()).build();
        lenient().when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(owner));
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.just(linked));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(asOwner(organizationUseCase.completeOnboarding(localProfile())))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(linked.getLogoUrl()).isEqualTo("media/logo.png");
        assertThat(linked.getAddress()).isEqualTo("Rue Njo-Njo");
        assertThat(linked.getRegistrationNumber()).isEqualTo("RC/DLA/2020/B/1234");
        assertThat(linked.getTaxNumber()).isEqualTo("M000123456789A");
        verify(kernelOrganizationAdapter, never()).createOrganization(any(), any());
        verify(kernelOrganizationAdapter, never()).createBusinessActor(any(), any());
        verify(planRepository, never()).findByName(any());
    }

    @Test
    void completeOnboarding_modeKernel_organisationKernelSansLigneLocale_relieePuisMiseAJour() {
        UserEntity owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        OrganizationEntity linked = OrganizationEntity.builder().id(UUID.randomUUID()).ownerId(owner.getId())
                .kernelOrganizationId(UUID.randomUUID()).build();
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(owner));
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.empty());
        when(kernelLocalOrganizationLinkService.ensureLocalOrganization(eq(owner), any()))
                .thenReturn(Mono.just(linked));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(asOwner(organizationUseCase.completeOnboarding(localProfile())))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(linked.getTaxNumber()).isEqualTo("M000123456789A");
        verify(kernelOrganizationAdapter, never()).createOrganization(any(), any());
    }

    @Test
    void completeOnboarding_modeKernel_sansOrganisationYowyob_renvoieVersLAssistant() {
        UserEntity owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com")
                .kernelUserId(UUID.randomUUID()).build();
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(owner));
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.empty());

        StepVerifier.create(asOwner(organizationUseCase.completeOnboarding(localProfile())))
                .expectErrorSatisfies(ex -> {
                    assertThat(ex).isInstanceOf(HttpStatusException.class);
                    assertThat(((HttpStatusException) ex).getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(ex.getMessage()).startsWith("ONBOARDING_WIZARD_REQUIRED")
                            .contains("assistant d'inscription");
                })
                .verify();

        verify(organizationRepository, never()).save(any());
        verify(kernelOrganizationAdapter, never()).createOrganization(any(), any());
    }

    @Test
    void completeOnboarding_modeLocal_creeLOrganisationLocale() {
        UserEntity owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        SubscriptionPlanEntity free = SubscriptionPlanEntity.builder().id(UUID.randomUUID()).name("FREE").build();
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(owner));
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.empty());
        when(planRepository.findByName("FREE")).thenReturn(Mono.just(free));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(subscriptionUseCase.createHistoryRecord(any(), eq("FREE"), any())).thenReturn(Mono.empty());
        when(orgMapper.toDto(any())).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(asOwner(organizationUseCase.completeOnboarding(localProfile())))
                .expectNextCount(1)
                .verifyComplete();

        verify(organizationRepository).save(org.mockito.ArgumentMatchers.argThat(saved ->
                owner.getId().equals(saved.getOwnerId()) && "Kmer Auto".equals(saved.getName())
                        && saved.getKernelOrganizationId() == null));
        verify(kernelLocalOrganizationLinkService, never()).ensureLocalOrganization(any(), any());
    }

    @Test
    void shouldListAllOrganizations() {
        OrganizationEntity entity = OrganizationEntity.builder().id(UUID.randomUUID()).build();
        when(organizationRepository.findAll()).thenReturn(Flux.just(entity));
        when(orgMapper.toDto(entity)).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(organizationUseCase.getAllOrganizations())
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldUpdateVehicleCounter() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder().id(orgId).currentVehicles(2).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(organizationRepository.save(any())).thenReturn(Mono.just(organization));

        StepVerifier.create(organizationUseCase.updateVehicleCounter(orgId, 1))
                .verifyComplete();
    }

    @Test
    void shouldUpdateAgencyCounter() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder().id(orgId).currentAgencies(1).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(organizationRepository.save(any())).thenReturn(Mono.just(organization));

        StepVerifier.create(organizationUseCase.updateAgencyCounter(orgId, 1))
                .verifyComplete();
    }

    @Test
    void shouldUpdateStaffCounter() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder().id(orgId).currentUsers(2).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(organizationRepository.save(any())).thenReturn(Mono.just(organization));

        StepVerifier.create(organizationUseCase.updateStaffCounter(orgId, 1))
                .verifyComplete();
    }

    @Test
    void shouldUpdateDriverCounter() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder().id(orgId).currentDrivers(1).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(organizationRepository.save(any())).thenReturn(Mono.just(organization));

        StepVerifier.create(organizationUseCase.updateDriverCounter(orgId, 1))
                .verifyComplete();
    }

    @Test
    void shouldUpdateOrganizationWithMedia() {
        UUID id = UUID.randomUUID();
        OrganizationEntity entity = OrganizationEntity.builder().id(id).name("Org").ownerId(OWNER_ID).build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        OrgUpdateDTO updateDto = mock(OrgUpdateDTO.class);
        givenOwner();
        when(organizationRepository.findById(id)).thenReturn(Mono.just(entity));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(orgMapper.toDto(any())).thenReturn(dto);

        StepVerifier.create(asOwner(organizationUseCase.updateOrganizationWithMedia(id, updateDto, null, null)))
                .expectNext(dto)
                .verifyComplete();
    }

    @Test
    void shouldGetCurrentOrgAndUser() {
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).name("MyOrg").build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(user));
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.just(org));
        when(orgMapper.toDto(org)).thenReturn(dto);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("owner@test.com", null);

        StepVerifier.create(organizationUseCase.getCurrentOrgAndUser()
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth)))
                .expectNextMatches(r -> r.user().getEmail().equals("owner@test.com"))
                .verifyComplete();
    }

    @Test
    void shouldSyncGovernanceStatusFromKernelOnGetCurrentOrgAndUser() throws Exception {
        UUID kernelOrgId = UUID.randomUUID();
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(UUID.randomUUID())
                .name("Sahel org")
                .kernelOrganizationId(kernelOrgId)
                .governanceStatus("PENDING_APPROVAL")
                .build();
        OrganizationEntity approvedOrg = OrganizationEntity.builder()
                .id(org.getId())
                .name(org.getName())
                .kernelOrganizationId(kernelOrgId)
                .governanceStatus("APPROVED")
                .build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        ObjectNode kernelOrg = new ObjectMapper().createObjectNode().put("governanceStatus", "APPROVED");
        KernelRequestContext kernelContext = KernelRequestContext.builder()
                .bearerToken(java.util.Optional.of("token"))
                .build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(user));
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.just(org));
        when(kernelOrganizationAdapter.getOrganization(eq(kernelOrgId), eq(kernelContext)))
                .thenReturn(Mono.just(kernelOrg));
        when(organizationRepository.save(any())).thenReturn(Mono.just(approvedOrg));
        when(orgMapper.toDto(approvedOrg)).thenReturn(dto);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("owner@test.com", null);

        StepVerifier.create(organizationUseCase.getCurrentOrgAndUser()
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth))
                        .contextWrite(ctx -> KernelContextHolder.withContext(ctx, kernelContext)))
                .expectNextMatches(r -> r.user().getEmail().equals("owner@test.com"))
                .verifyComplete();

        verify(organizationRepository).save(any());
    }

    @Test
    void shouldSkipKernelGovernanceSyncWhenIntegrationDisabled() {
        UUID kernelOrgId = UUID.randomUUID();
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email("owner@test.com").build();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(UUID.randomUUID())
                .kernelOrganizationId(kernelOrgId)
                .governanceStatus("PENDING_APPROVAL")
                .build();
        OrgResponseDTO dto = mock(OrgResponseDTO.class);
        when(userRepository.findByEmail("owner@test.com")).thenReturn(Mono.just(user));
        when(organizationRepository.findByOwnerId(user.getId())).thenReturn(Mono.just(org));
        when(orgMapper.toDto(org)).thenReturn(dto);
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("owner@test.com", null);

        StepVerifier.create(organizationUseCase.getCurrentOrgAndUser()
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth)))
                .expectNextCount(1)
                .verifyComplete();

        verify(kernelOrganizationAdapter, never()).getOrganization(any(), any());
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void shouldGetOrganizationsByPlan() {
        UUID planId = UUID.randomUUID();
        OrganizationEntity entity = OrganizationEntity.builder().id(UUID.randomUUID()).subscriptionPlanId(planId).build();
        when(organizationRepository.findAllBySubscriptionPlanId(planId)).thenReturn(Flux.just(entity));
        when(orgMapper.toDto(entity)).thenReturn(mock(OrgResponseDTO.class));

        StepVerifier.create(organizationUseCase.getOrganizationsByPlan(planId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldToggleAutoRenewWithResponse() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).build();
        SubscriptionResponseDTO response = new SubscriptionResponseDTO(
                "PRO", "Pro plan", BigDecimal.TEN, 30, 10, 5, null, true, false,
                15L, false, false, false, false, false, BigDecimal.TEN, "MONTHLY");
        when(subscriptionUseCase.toggleAutoRenew(orgId, true)).thenReturn(Mono.just(org));
        when(subscriptionUseCase.buildSubscriptionResponse(org)).thenReturn(Mono.just(response));

        StepVerifier.create(organizationUseCase.toggleAutoRenewWithResponse(orgId, true))
                .expectNextMatches(r -> r.planName().equals("PRO"))
                .verifyComplete();
    }

    @Test
    void shouldGetOrgSubscriptionStatus() {
        UUID orgId = UUID.randomUUID();
        SubscriptionResponseDTO response = new SubscriptionResponseDTO(
                "FREE", "Free", BigDecimal.ZERO, 30, 10, 5, null, false, false,
                0L, false, false, false, false, false, BigDecimal.ZERO, "UNLIMITED");
        when(subscriptionUseCase.getOrgSubscriptionStatus(orgId)).thenReturn(Mono.just(response));

        StepVerifier.create(organizationUseCase.getOrgSubscriptionStatus(orgId))
                .expectNextMatches(r -> r.planName().equals("FREE"))
                .verifyComplete();
    }

    @Test
    void shouldUpgradePlanWithResponse() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder().id(UUID.randomUUID()).name("PRO").build();
        SubscriptionResponseDTO response = new SubscriptionResponseDTO(
                "PRO", "Pro", BigDecimal.TEN, 30, 10, 5, null, false, false,
                20L, false, false, false, false, false, BigDecimal.TEN, "MONTHLY");
        when(subscriptionUseCase.upgradePlan(orgId, "PRO", PaymentMethod.MOMO)).thenReturn(Mono.just(plan));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(subscriptionUseCase.buildSubscriptionResponse(org)).thenReturn(Mono.just(response));

        StepVerifier.create(organizationUseCase.upgradePlanWithResponse(orgId, "PRO", PaymentMethod.MOMO))
                .expectNextMatches(r -> r.planName().equals("PRO"))
                .verifyComplete();
    }
}
