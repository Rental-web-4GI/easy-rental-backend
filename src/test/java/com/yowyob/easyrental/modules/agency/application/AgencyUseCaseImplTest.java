package com.yowyob.easyrental.modules.agency.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.application.KernelAgencyPushService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.dto.AgencyRequestDTO;
import com.yowyob.easyrental.modules.agency.dto.AgencyResponseDTO;
import com.yowyob.easyrental.modules.agency.mapper.AgencyMapper;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.SubscriptionPlanEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AgencyUseCaseImplTest {

    @Mock
    private AgencyRepositoryPort agencyRepository;
    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private SubscriptionPlanRepositoryPort planRepository;
    @Mock
    private AgencyMapper agencyMapper;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private KernelClientProperties kernelProperties;
    @Mock
    private com.yowyob.easyrental.modules.rating.domain.port.in.RatingUseCase ratingUseCase;

    @Mock
    private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private KernelAgencyPushService kernelAgencyPushService;
    @Mock
    private UserRepositoryPort userRepository;

    @InjectMocks
    private AgencyUseCaseImpl agencyUseCase;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        lenient().when(kernelProperties.isIntegrationEnabled()).thenReturn(false);
        lenient().when(ratingUseCase.getStatsForTarget(any(), any()))
                .thenReturn(Mono.just(new com.yowyob.easyrental.modules.rating.dto.RatingStatsDTO(
                        0.0, 0L, java.util.Map.of())));
    }

    @Test
    void shouldReturnErrorWhenAgencyNotFound() {
        UUID id = UUID.randomUUID();
        when(agencyRepository.findById(id)).thenReturn(Mono.empty());

        StepVerifier.create(agencyUseCase.getAgency(id))
                .expectError(RuntimeException.class)
                .verify();
    }

    @Test
    void shouldGetAgencyWhenFound() {
        UUID id = UUID.randomUUID();
        AgencyEntity entity = AgencyEntity.builder().id(id).name("Agency Douala").build();
        AgencyResponseDTO dto = mock(AgencyResponseDTO.class);
        when(dto.name()).thenReturn("Agency Douala");
        when(agencyRepository.findById(id)).thenReturn(Mono.just(entity));
        when(agencyMapper.toDto(any(), any(), any(), any())).thenReturn(dto);

        StepVerifier.create(agencyUseCase.getAgency(id))
                .expectNextMatches(r -> r.name().equals("Agency Douala"))
                .verifyComplete();
    }

    @Test
    void shouldListAgenciesByOrg() {
        UUID orgId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).build();
        AgencyEntity entity = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(orgId).name("A1").build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyRepository.findAllByOrganizationId(orgId)).thenReturn(Flux.just(entity));
        when(agencyMapper.toDto(entity)).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.getAgenciesByOrg(orgId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldCanAddVehicleResource() {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentVehicles(1).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).maxVehicles(5).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));

        StepVerifier.create(agencyUseCase.canAddResource(orgId, "VEHICLE"))
                .expectNext(true)
                .verifyComplete();
    }

    @Test
    void shouldCreateAgency() {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        OrganizationEntity organization = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentAgencies(0).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxAgencies(10).build();
        AgencyRequestDTO request = mock(AgencyRequestDTO.class);
        when(request.name()).thenReturn("New Agency");
        when(request.city()).thenReturn("Douala");
        AgencyEntity saved = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(orgId).name("New Agency").build();
        AgencyResponseDTO dto = mock(AgencyResponseDTO.class);
        when(dto.name()).thenReturn("New Agency");

        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(organization));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));
        when(agencyRepository.save(any())).thenReturn(Mono.just(saved));
        when(organizationRepository.save(any())).thenReturn(Mono.just(organization));
        when(agencyMapper.toDto(saved)).thenReturn(dto);

        StepVerifier.create(agencyUseCase.createAgency(orgId, request))
                .expectNextMatches(r -> r.name().equals("New Agency"))
                .verifyComplete();
    }

    @Test
    void shouldDeleteAgency() {
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AgencyEntity agency = AgencyEntity.builder().id(id).organizationId(orgId).build();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).currentAgencies(2).build();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(agency));
        when(agencyRepository.deleteById(id)).thenReturn(Mono.empty());
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyRepository.countByOrganizationId(orgId)).thenReturn(Mono.just(1L));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));

        StepVerifier.create(agencyUseCase.deleteAgency(id))
                .verifyComplete();
    }

    @Test
    void shouldListAllAgencies() {
        AgencyEntity entity = AgencyEntity.builder().id(UUID.randomUUID()).name("All").build();
        when(agencyRepository.findCatalogAgencies()).thenReturn(Flux.just(entity));
        when(agencyMapper.toDto(any(), any(), any(), any())).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.getAllAgencies())
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldSearchAgencies() {
        AgencyEntity entity = AgencyEntity.builder().id(UUID.randomUUID()).name("Search").build();
        when(agencyRepository.searchAgencies("douala", "Douala")).thenReturn(Flux.just(entity));
        when(agencyMapper.toDto(any(), any(), any(), any())).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.searchAgencies("douala", "Douala"))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldUpdateAgency() {
        UUID id = UUID.randomUUID();
        AgencyEntity existing = AgencyEntity.builder().id(id).name("Old").build();
        AgencyRequestDTO request = mock(AgencyRequestDTO.class);
        when(request.name()).thenReturn("Updated");
        AgencyResponseDTO dto = mock(AgencyResponseDTO.class);
        when(agencyRepository.findById(id)).thenReturn(Mono.just(existing));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyMapper.toDto(any())).thenReturn(dto);

        StepVerifier.create(agencyUseCase.updateAgency(id, request))
                .expectNext(dto)
                .verifyComplete();
    }

    @Test
    void agencyWithoutEmailOrLogoShouldDisplayOrganizationOnes() {
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AgencyEntity entity = AgencyEntity.builder()
                .id(id).organizationId(orgId).name("Akwa").email(" ").managerId(UUID.randomUUID()).build();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).email("contact@kmer-auto.cm").logoUrl("media/org-logo.png").accountType("COMPANY").build();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(entity));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyMapper.toDto(any(), any(), any(), any())).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.getAgency(id))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<AgencyEntity> captor = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyMapper).toDto(captor.capture(), eq("COMPANY"), any(), any());
        assertThat(captor.getValue().getEmail()).isEqualTo("contact@kmer-auto.cm");
        assertThat(captor.getValue().getLogoUrl()).isEqualTo("media/org-logo.png");
    }

    @Test
    void agencyOwnEmailAndLogoShouldBeKept() {
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AgencyEntity entity = AgencyEntity.builder()
                .id(id).organizationId(orgId).name("Akwa").email("akwa@kmer-auto.cm").logoUrl("media/akwa.png").build();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).email("contact@kmer-auto.cm").logoUrl("media/org-logo.png").build();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(entity));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyMapper.toDto(any(), any(), any(), any())).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.getAgency(id))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(entity.getEmail()).isEqualTo("akwa@kmer-auto.cm");
        assertThat(entity.getLogoUrl()).isEqualTo("media/akwa.png");
    }

    @Test
    void updateOfKernelLinkedAgencyShouldBeMarkedPendingThenPushed() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AgencyEntity existing = AgencyEntity.builder().id(id).organizationId(orgId).name("Ancien nom")
                .kernelAgencyId(UUID.randomUUID()).build();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).kernelOrganizationId(UUID.randomUUID()).build();
        AgencyRequestDTO request = mock(AgencyRequestDTO.class);
        when(request.name()).thenReturn("Nouveau nom");
        when(request.city()).thenReturn("Yaoundé");
        java.util.List<Boolean> pendingAtSave = new java.util.ArrayList<>();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(existing));
        when(agencyRepository.save(any())).thenAnswer(inv -> {
            AgencyEntity saved = inv.getArgument(0);
            pendingAtSave.add(saved.getKernelSyncPending());
            return Mono.just(saved);
        });
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(kernelAgencyPushService.pushLocalUpdate(org, existing)).thenAnswer(inv -> {
            existing.setKernelSyncPending(false);
            return Mono.just(existing);
        });
        when(agencyMapper.toDto(existing)).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.updateAgency(id, request))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(pendingAtSave).containsExactly(true);
        assertThat(existing.getName()).isEqualTo("Nouveau nom");
        assertThat(existing.getCity()).isEqualTo("Yaoundé");
        verify(kernelAgencyPushService).pushLocalUpdate(org, existing);
    }

    @Test
    void updateOfLocalAgencyShouldNotTouchKernel() {
        UUID id = UUID.randomUUID();
        AgencyEntity existing = AgencyEntity.builder().id(id).name("Locale").build();
        AgencyRequestDTO request = mock(AgencyRequestDTO.class);
        when(request.name()).thenReturn("Locale 2");
        when(agencyRepository.findById(id)).thenReturn(Mono.just(existing));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyMapper.toDto(any())).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.updateAgency(id, request))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(existing.getKernelSyncPending()).isFalse();
        verifyNoInteractions(kernelAgencyPushService);
    }

    @Test
    void syncShouldRetryPendingAgencyInsteadOfOverwritingIt() throws Exception {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID kernelOrgId = UUID.randomUUID();
        UUID pendingKernelId = UUID.randomUUID();
        UUID syncedKernelId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).subscriptionPlanId(planId)
                .kernelOrganizationId(kernelOrgId).build();
        AgencyEntity pending = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(orgId)
                .kernelAgencyId(pendingKernelId).name("Nom local récent").city("Kribi")
                .kernelSyncPending(true).build();
        AgencyEntity synced = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(orgId)
                .kernelAgencyId(syncedKernelId).name("Ancien").build();
        ObjectMapper json = new ObjectMapper();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(kernelOrganizationAdapter.listAgencies(eq(kernelOrgId), any())).thenReturn(Flux.just(
                json.readTree("{\"id\":\"" + pendingKernelId + "\",\"code\":\"AG-1\",\"name\":\"Nom Kernel\","
                        + "\"city\":\"Douala\"}"),
                json.readTree("{\"id\":\"" + syncedKernelId + "\",\"code\":\"AG-2\",\"name\":\"Nom Kernel 2\"}")));
        when(agencyRepository.findAllByOrganizationId(orgId)).thenReturn(Flux.just(pending, synced));
        when(planRepository.findById(planId)).thenReturn(Mono.just(
                SubscriptionPlanEntity.builder().id(planId).maxAgencies(5).build()));
        when(kernelAgencyPushService.retryPending(eq(org), eq(pending), any())).thenReturn(Mono.just(pending));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyRepository.countByOrganizationId(orgId)).thenReturn(Mono.just(2L));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyMapper.toDto(any(AgencyEntity.class))).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.getAgenciesByOrg(orgId))
                .expectNextCount(2)
                .verifyComplete();

        assertThat(pending.getName()).isEqualTo("Nom local récent");
        assertThat(pending.getCity()).isEqualTo("Kribi");
        assertThat(synced.getName()).isEqualTo("Nom Kernel 2");
        verify(kernelAgencyPushService).retryPending(eq(org), eq(pending), any());
        verify(agencyRepository, never()).save(pending);
    }

    // ------------------------------------------------------------------ P2-8 : validation serveur

    private static AgencyRequestDTO form(String name, String city, String phone, String email) {
        return new AgencyRequestDTO(name, null, "Rue de la Joie", city, null, null, null, phone, email, null,
                null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static AgencyRequestDTO position(Double latitude, Double longitude, Boolean clearLocation) {
        return new AgencyRequestDTO(null, null, null, null, null, null, null, null, null, null,
                latitude, longitude, null, null, null, null, null, null, null, null, null, clearLocation);
    }

    @Test
    void creationSansNom_400EnFrancais_sansAppelAuxDepots() {
        StepVerifier.create(agencyUseCase.createAgency(UUID.randomUUID(), form("  ", "Douala", null, null)))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && "Saisissez le nom de l'agence.".equals(ex.getMessage()))
                .verify();
        verifyNoInteractions(organizationRepository, agencyRepository);
    }

    @Test
    void creationSansVille_400() {
        StepVerifier.create(agencyUseCase.createAgency(UUID.randomUUID(), form("Akwa", null, null, null)))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && "Saisissez la ville de l'agence.".equals(ex.getMessage()))
                .verify();
    }

    @Test
    void creationEmailMalForme_400_maisEmailVideAccepte() {
        StepVerifier.create(agencyUseCase.createAgency(UUID.randomUUID(),
                        form("Akwa", "Douala", null, "agence@kmer")))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().startsWith("Email de l'agence invalide"))
                .verify();
        AgencyRequestValidator.validate(form("Akwa", "Douala", null, ""), true);
    }

    @Test
    void creationTelephoneInvalide_400() {
        StepVerifier.create(agencyUseCase.createAgency(UUID.randomUUID(), form("Akwa", "Douala", "512", null)))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().startsWith("Téléphone de l'agence"))
                .verify();
    }

    @Test
    void validation_cautionEtPositionHorsBornes_400() {
        AgencyRequestDTO deposit = new AgencyRequestDTO("Akwa", null, null, "Douala", null, null, null, null,
                null, null, null, null, null, null, null, null, null, 150.0, null, null, null, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> AgencyRequestValidator.validate(deposit, true))
                .isInstanceOf(ValidationException.class).hasMessageContaining("entre 0 et 100");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> AgencyRequestValidator.validate(position(4.05, null, null), false))
                .isInstanceOf(ValidationException.class).hasMessageContaining("incomplète");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> AgencyRequestValidator.validate(position(95.0, 9.7, null), false))
                .isInstanceOf(ValidationException.class).hasMessageContaining("invalide");
    }

    @Test
    void miseAJourPartielle_nomVide_400_maisNomAbsentAccepte() {
        AgencyRequestValidator.validate(position(null, null, null), false);
        UUID id = UUID.randomUUID();
        StepVerifier.create(agencyUseCase.updateAgency(id, form("", null, null, null)))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && "Saisissez le nom de l'agence.".equals(ex.getMessage()))
                .verify();
        verifyNoInteractions(agencyRepository);
    }

    // ------------------------------------------------------------------ P2-2 : téléphone prérempli

    private OrganizationEntity orgWithQuota(UUID orgId, String phone, UUID ownerId) {
        UUID planId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).subscriptionPlanId(planId)
                .currentAgencies(0).phone(phone).ownerId(ownerId).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(planRepository.findById(planId)).thenReturn(Mono.just(
                SubscriptionPlanEntity.builder().id(planId).name("FREE").maxAgencies(5).build()));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyMapper.toDto(any(AgencyEntity.class))).thenReturn(mock(AgencyResponseDTO.class));
        return org;
    }

    @Test
    void creationSansTelephone_reprendCeluiDeLOrganisation() {
        UUID orgId = UUID.randomUUID();
        orgWithQuota(orgId, "233 42 11 22", UUID.randomUUID());

        StepVerifier.create(agencyUseCase.createAgency(orgId, form("Akwa", "Douala", null, null)))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<AgencyEntity> saved = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyRepository).save(saved.capture());
        assertThat(saved.getValue().getPhone()).isEqualTo("+237233421122");
        verifyNoInteractions(userRepository);
    }

    @Test
    void creationSansTelephone_niPourLOrganisation_reprendLeMobileVerifieDuProprietaire() {
        UUID orgId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        orgWithQuota(orgId, null, ownerId);
        when(userRepository.findById(ownerId)).thenReturn(Mono.just(
                UserEntity.builder().id(ownerId).email("owner@kmer.cm").phone("+237677001122").build()));

        StepVerifier.create(agencyUseCase.createAgency(orgId, form("Akwa", "Douala", null, null)))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<AgencyEntity> saved = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyRepository).save(saved.capture());
        assertThat(saved.getValue().getPhone()).isEqualTo("+237677001122");
    }

    @Test
    void creationAvecTelephoneSaisi_leGarde() {
        UUID orgId = UUID.randomUUID();
        orgWithQuota(orgId, "+237233421122", null);

        StepVerifier.create(agencyUseCase.createAgency(orgId, form("Akwa", "Douala", "6 99 00 11 22", null)))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<AgencyEntity> saved = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyRepository).save(saved.capture());
        assertThat(saved.getValue().getPhone()).isEqualTo("+237699001122");
    }

    // ------------------------------------------------------------------ « Retirer la position »

    @Test
    void clearLocation_effaceLaPosition_etCoordonneesNullesSansDrapeau_neLaTouchentPas() {
        UUID id = UUID.randomUUID();
        AgencyEntity existing = AgencyEntity.builder().id(id).name("Akwa").latitude(4.05).longitude(9.7).build();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(existing));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(agencyMapper.toDto(any(AgencyEntity.class))).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.updateAgency(id, position(null, null, null)))
                .expectNextCount(1)
                .verifyComplete();
        assertThat(existing.getLatitude()).isEqualTo(4.05);
        assertThat(existing.getLongitude()).isEqualTo(9.7);

        StepVerifier.create(agencyUseCase.updateAgency(id, position(null, null, true)))
                .expectNextCount(1)
                .verifyComplete();
        assertThat(existing.getLatitude()).isNull();
        assertThat(existing.getLongitude()).isNull();
    }

    @Test
    void clearLocation_surAgenceLiee_estPousseAuKernel() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        UUID id = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        AgencyEntity existing = AgencyEntity.builder().id(id).organizationId(orgId).name("Akwa")
                .latitude(4.05).longitude(9.7).kernelAgencyId(UUID.randomUUID()).build();
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).kernelOrganizationId(UUID.randomUUID())
                .build();
        when(agencyRepository.findById(id)).thenReturn(Mono.just(existing));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(kernelAgencyPushService.pushLocalUpdate(org, existing)).thenReturn(Mono.just(existing));
        when(agencyMapper.toDto(any(AgencyEntity.class))).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(agencyUseCase.updateAgency(id, position(null, null, true)))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<AgencyEntity> pushed = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(kernelAgencyPushService).pushLocalUpdate(eq(org), pushed.capture());
        assertThat(pushed.getValue().getLatitude()).isNull();
        assertThat(pushed.getValue().getKernelSyncPending()).isTrue();
    }

    @Test
    void positionDuKernel_reprise_siRenseignee_jamaisVideeNiZeroZero() throws Exception {
        ObjectMapper json = new ObjectMapper();
        AgencyEntity agency = AgencyEntity.builder().latitude(4.05).longitude(9.7).build();
        AgencyUseCaseImpl.applyKernelLocation(agency, json.readTree("{\"latitude\":null,\"longitude\":null}"));
        assertThat(agency.getLatitude()).isEqualTo(4.05);
        AgencyUseCaseImpl.applyKernelLocation(agency, json.readTree("{\"latitude\":0,\"longitude\":0}"));
        assertThat(agency.getLatitude()).isEqualTo(4.05);
        AgencyUseCaseImpl.applyKernelLocation(agency, json.readTree("{\"latitude\":3.86,\"longitude\":11.5}"));
        assertThat(agency.getLatitude()).isEqualTo(3.86);
        assertThat(agency.getLongitude()).isEqualTo(11.5);
    }
}
