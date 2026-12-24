package com.yowyob.easyrental.modules.vehicle.application;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelResourceAdapter;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.port.in.OrganizationUseCase;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.pricing.domain.port.in.PricingUseCase;
import com.yowyob.easyrental.modules.pricing.domain.PricingEntity;
import com.yowyob.easyrental.modules.review.domain.port.in.ReviewUseCase;
import com.yowyob.easyrental.modules.schedule.domain.port.in.ScheduleUseCase;
import com.yowyob.easyrental.modules.schedule.domain.ScheduleEntity;
import com.yowyob.easyrental.modules.subscription.domain.SubscriptionPlanEntity;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.modules.vehicle.domain.VehicleCategoryEntity;
import com.yowyob.easyrental.modules.vehicle.domain.VehicleEntity;
import com.yowyob.easyrental.modules.vehicle.domain.port.out.CategoryRepositoryPort;
import com.yowyob.easyrental.modules.vehicle.domain.port.out.VehicleRepositoryPort;
import com.yowyob.easyrental.modules.vehicle.dto.PricingUpdateDTO;
import com.yowyob.easyrental.modules.vehicle.dto.ScheduleUpdateDTO;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleDetailResponseDTO;
import com.yowyob.easyrental.modules.vehicle.dto.InsuranceDTO;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleRequestDTO;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleResponseDTO;
import com.yowyob.easyrental.modules.vehicle.mapper.VehicleMapper;
import com.yowyob.easyrental.shared.dto.ScheduleRequestDTO;
import com.yowyob.easyrental.shared.enums.ResourceType;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class VehicleUseCaseImplTest {

    @Mock private VehicleRepositoryPort vehicleRepository;
    @Mock private OrganizationRepositoryPort organizationRepository;
    @Mock private OrganizationUseCase organizationService;
    @Mock private SubscriptionPlanRepositoryPort planRepository;
    @Mock private CategoryRepositoryPort categoryRepository;
    @Mock private VehicleMapper vehicleMapper;
    @Mock private AgencyRepositoryPort agencyRepository;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private ScheduleUseCase scheduleService;
    @Mock private PricingUseCase pricingService;
    @Mock private ReviewUseCase reviewService;
    @Mock private ObjectMapper objectMapper;
    @Mock private KernelClientProperties kernelProperties;
    @Mock private KernelResourceAdapter kernelResourceAdapter;
    @InjectMocks private VehicleUseCaseImpl vehicleUseCase;

    private UUID categoryId;
    private VehicleEntity sampleVehicle;
    private VehicleResponseDTO sampleDto;

    @BeforeEach
    void setUp() {
        categoryId = UUID.randomUUID();
        sampleVehicle = VehicleEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(UUID.randomUUID())
                .agencyId(UUID.randomUUID())
                .categoryId(categoryId)
                .licencePlate("AB-123")
                .build();
        sampleDto = mock(VehicleResponseDTO.class);
    }

    private void stubInitialPricing() {
        when(pricingService.setPricing(any(), eq(ResourceType.VEHICLE), any(), any(), any(), any()))
                .thenReturn(Mono.just(new PricingEntity()));
    }

    private void stubEnrichVehicle() {
        when(categoryRepository.findById(categoryId)).thenReturn(Mono.just(
                VehicleCategoryEntity.builder().id(categoryId).name("SUV").build()));
        when(pricingService.getPricing(eq(ResourceType.VEHICLE), any())).thenReturn(Mono.just(new PricingEntity()));
        when(vehicleMapper.toDto(any(), any(), any())).thenReturn(sampleDto);
    }

    @Test
    void shouldReturnErrorWhenVehicleNotFoundOnUpdate() {
        UUID id = UUID.randomUUID();
        when(vehicleRepository.findById(id)).thenReturn(Mono.empty());

        StepVerifier.create(vehicleUseCase.updateVehicle(id, validRequest(UUID.randomUUID(), null)))
                .expectErrorMessage("Véhicule non trouvé")
                .verify();
    }

    private VehicleRequestDTO validRequest(UUID agencyId, BigDecimal pricePerDay) {
        return new VehicleRequestDTO(
                agencyId, categoryId, "LT-100-AA", null, "Toyota", "Corolla",
                null, 5, 0.0, null, null, "MANUAL", null, null, null, null, null, null, pricePerDay, null);
    }

    @Test
    void createShouldRejectMissingDailyPriceBeforeAnyCall() {
        UUID orgId = UUID.randomUUID();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, validRequest(UUID.randomUUID(), null)))
                .expectErrorSatisfies(err -> assertThat(err)
                        .isInstanceOf(ValidationException.class)
                        .hasMessageContaining("prix par jour"))
                .verify();

        verifyNoInteractions(organizationRepository, kernelResourceAdapter, vehicleRepository, pricingService);
    }

    @Test
    void updateShouldRejectBlankPlate() {
        UUID id = UUID.randomUUID();
        VehicleRequestDTO request = new VehicleRequestDTO(
                UUID.randomUUID(), categoryId, "  ", null, "Toyota", "Corolla",
                null, 5, 0.0, null, null, "MANUAL", null, null, null, null, null, null, null, null);

        StepVerifier.create(vehicleUseCase.updateVehicle(id, request))
                .expectErrorMessage("Indiquez l'immatriculation du véhicule.")
                .verify();
        verifyNoInteractions(vehicleRepository);
    }

    @Test
    void createShouldStoreInitialPricingSoVehicleIsPublished() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentVehicles(0).build();
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(planRepository.findById(planId)).thenReturn(Mono.just(
                SubscriptionPlanEntity.builder().id(planId).name("FREE").maxVehicles(10).build()));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(
                AgencyEntity.builder().id(agencyId).totalVehicles(0).activeVehicles(0).build()));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();
        stubInitialPricing();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, validRequest(agencyId, BigDecimal.valueOf(30_000))))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<VehicleEntity> saved = ArgumentCaptor.forClass(VehicleEntity.class);
        verify(vehicleRepository).save(saved.capture());
        assertThat(saved.getValue().getStatut()).isEqualTo("AVAILABLE");
        verify(pricingService).setPricing(orgId, ResourceType.VEHICLE, saved.getValue().getId(),
                null, BigDecimal.valueOf(30_000), null);
    }

    @Test
    void updateShouldKeepStatusAndDescriptionWhenAbsentFromForm() throws Exception {
        UUID id = sampleVehicle.getId();
        sampleVehicle.setStatut("RENTED");
        io.r2dbc.postgresql.codec.Json description = io.r2dbc.postgresql.codec.Json.of("[\"Climatisée\"]");
        sampleVehicle.setDescriptionList(description);
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.updateVehicle(id, validRequest(sampleVehicle.getAgencyId(), null)))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(sampleVehicle.getStatut()).isEqualTo("RENTED");
        assertThat(sampleVehicle.getDescriptionList()).isSameAs(description);
        verify(pricingService, never()).setPricing(any(), any(), any(), any(), any(), any());
    }

    @Test
    void shouldGetVehiclesByOrg() {
        UUID orgId = UUID.randomUUID();
        when(vehicleRepository.findAllByOrganizationId(orgId)).thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehiclesByOrg(orgId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldUpdateVehicleStatus() {
        UUID id = sampleVehicle.getId();
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.updateVehicleStatus(id, "rented"))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldCreateVehicle() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentVehicles(0).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxVehicles(10).build();
        VehicleRequestDTO request = new VehicleRequestDTO(
                agencyId, categoryId, "AB-123", "VIN1", "Toyota", "Corolla",
                LocalDateTime.now(), 5, 10000.0, "AVAILABLE", "Red", "AUTO",
                null, null, null, null, null, null, BigDecimal.valueOf(25_000), null);

        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(
                AgencyEntity.builder().id(agencyId).totalVehicles(0).activeVehicles(0).build()));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();
        stubInitialPricing();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, request))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldCreateVehicleViaKernel() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        UUID kernelOrgId = UUID.randomUUID();
        UUID kernelAgencyId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId)
                .subscriptionPlanId(planId)
                .currentVehicles(0)
                .kernelOrganizationId(kernelOrgId)
                .build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxVehicles(10).build();
        VehicleRequestDTO request = new VehicleRequestDTO(
                agencyId, categoryId, "AB-123", "VIN1", "Toyota", "Corolla",
                LocalDateTime.now(), 5, 10000.0, "AVAILABLE", "Red", "AUTO",
                null, null, null, null, null, null, BigDecimal.valueOf(25_000), null);
        KernelRequestContext kernelContext = KernelRequestContext.builder()
                .bearerToken(java.util.Optional.of("token"))
                .build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(
                AgencyEntity.builder().id(agencyId).kernelAgencyId(kernelAgencyId)
                        .totalVehicles(0).activeVehicles(0).build()));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));
        when(kernelResourceAdapter.createResource(any(), any(), any(), any()))
                .thenReturn(Mono.just(JsonNodeFactory.instance.objectNode().put("id", UUID.randomUUID().toString())));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();
        stubInitialPricing();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, request)
                        .contextWrite(ctx -> KernelContextHolder.withContext(ctx, kernelContext)))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldCreateVehicleWithoutVinYearOrInsuranceExpiry() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId).subscriptionPlanId(planId).currentVehicles(0)
                .kernelOrganizationId(UUID.randomUUID()).build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxVehicles(10).build();
        VehicleRequestDTO request = new VehicleRequestDTO(
                agencyId, categoryId, "LT-456-CE", "  ", "Toyota", "Yaris",
                null, 5, 0.0, "AVAILABLE", null, "MANUAL",
                null, null, null, new InsuranceDTO("", "", null), null, null, BigDecimal.valueOf(25_000), null);

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(
                AgencyEntity.builder().id(agencyId).kernelAgencyId(UUID.randomUUID())
                        .totalVehicles(0).activeVehicles(0).build()));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));
        when(kernelResourceAdapter.createResource(any(), any(), any(), any()))
                .thenReturn(Mono.just(JsonNodeFactory.instance.objectNode().put("id", UUID.randomUUID().toString())));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();
        stubInitialPricing();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, request)
                        .contextWrite(ctx -> KernelContextHolder.withContext(ctx, KernelRequestContext.builder()
                                .bearerToken(java.util.Optional.of("token")).build())))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<Map<String, Object>> payload =
                ArgumentCaptor.forClass(Map.class);
        verify(kernelResourceAdapter).createResource(any(), any(), payload.capture(), any());
        assertThat(payload.getValue()).containsEntry("serialNumber", "LT-456-CE");
        ArgumentCaptor<VehicleEntity> saved = ArgumentCaptor.forClass(VehicleEntity.class);
        verify(vehicleRepository).save(saved.capture());
        assertThat(saved.getValue().getVinNumber()).isNull();
        assertThat(saved.getValue().getYearProduction()).isNull();
    }

    @Test
    void updateShouldStoreBlankVinAsNull() throws Exception {
        UUID id = sampleVehicle.getId();
        sampleVehicle.setVinNumber("OLDVIN");
        VehicleRequestDTO request = new VehicleRequestDTO(
                sampleVehicle.getAgencyId(), categoryId, "AB-123", "", "Toyota", "Corolla",
                null, 5, 0.0, null, null, "AUTO", null, null, null, null, null, null, null, null);
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.updateVehicle(id, request))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(sampleVehicle.getVinNumber()).isNull();
        assertThat(sampleVehicle.getYearProduction()).isNull();
    }

    @Test
    void shouldFallbackToLocalVehicleWhenKernelResourceQuotaUnavailable() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        UUID kernelOrgId = UUID.randomUUID();
        UUID kernelAgencyId = UUID.randomUUID();
        OrganizationEntity org = OrganizationEntity.builder()
                .id(orgId)
                .subscriptionPlanId(planId)
                .currentVehicles(0)
                .kernelOrganizationId(kernelOrgId)
                .build();
        SubscriptionPlanEntity plan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxVehicles(10).build();
        VehicleRequestDTO request = new VehicleRequestDTO(
                agencyId, categoryId, "AB-999", "VIN9", "Toyota", "Yaris",
                LocalDateTime.now(), 5, 10000.0, "AVAILABLE", "Blue", "AUTO",
                null, null, null, null, null, null, BigDecimal.valueOf(25_000), null);
        KernelRequestContext kernelContext = KernelRequestContext.builder()
                .bearerToken(java.util.Optional.of("token"))
                .build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(
                AgencyEntity.builder().id(agencyId).kernelAgencyId(kernelAgencyId)
                        .totalVehicles(0).activeVehicles(0).build()));
        when(planRepository.findById(planId)).thenReturn(Mono.just(plan));
        when(kernelResourceAdapter.createResource(any(), any(), any(), any()))
                .thenReturn(Mono.error(new RuntimeException(
                        "ORGANIZATION_SERVICE_QUOTA_UNAVAILABLE: Organization service request quota unavailable.")));
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");
        when(vehicleRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(organizationRepository.save(any())).thenReturn(Mono.just(org));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        stubEnrichVehicle();
        stubInitialPricing();

        StepVerifier.create(vehicleUseCase.createVehicle(orgId, request)
                        .contextWrite(ctx -> KernelContextHolder.withContext(ctx, kernelContext)))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetVehicleDetails() {
        UUID id = sampleVehicle.getId();
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(scheduleService.getResourceSchedule(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(reviewService.getReviews(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(organizationRepository.findById(sampleVehicle.getOrganizationId())).thenReturn(Mono.just(
                OrganizationEntity.builder().id(sampleVehicle.getOrganizationId()).isDriverBookingRequired(false).build()));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehicleDetails(id))
                .expectNextMatches(VehicleDetailResponseDTO.class::isInstance)
                .verifyComplete();
    }

    @Test
    void shouldGetVehicleById() {
        UUID id = sampleVehicle.getId();
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehicleById(id))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetVehiclesByAgency() {
        UUID agencyId = UUID.randomUUID();
        when(vehicleRepository.findAllByAgencyId(agencyId)).thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehiclesByAgency(agencyId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetAvailableVehicles() {
        when(vehicleRepository.findCatalogAvailableVehicles()).thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getAvailableVehicles())
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldSearchAvailableVehicles() {
        UUID agencyId = UUID.randomUUID();
        when(vehicleRepository.searchAvailableVehicles(agencyId, categoryId, "toyota"))
                .thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.searchAvailableVehicles(agencyId, categoryId, "toyota"))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetAvailableVehiclesByAgency() {
        UUID agencyId = UUID.randomUUID();
        when(vehicleRepository.findAllByAgencyIdAndStatut(agencyId, "AVAILABLE")).thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getAvailableVehiclesByAgency(agencyId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetVehiclesByOrgAndCategory() {
        UUID orgId = UUID.randomUUID();
        when(vehicleRepository.findAllByOrganizationIdAndCategoryId(orgId, categoryId))
                .thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehiclesByOrgAndCategory(orgId, categoryId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetVehiclesByAgencyAndCategory() {
        UUID agencyId = UUID.randomUUID();
        when(vehicleRepository.findAllByAgencyIdAndCategoryId(agencyId, categoryId))
                .thenReturn(Flux.just(sampleVehicle));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.getVehiclesByAgencyAndCategory(agencyId, categoryId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldUpdateVehiclePricing() {
        UUID id = sampleVehicle.getId();
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(pricingService.setPricing(any(), eq(ResourceType.VEHICLE), eq(id), any(), any(), any()))
                .thenReturn(Mono.just(new PricingEntity()));
        when(scheduleService.getResourceSchedule(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(reviewService.getReviews(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(organizationRepository.findById(sampleVehicle.getOrganizationId())).thenReturn(Mono.just(
                OrganizationEntity.builder().id(sampleVehicle.getOrganizationId()).build()));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.updateVehiclePricing(id,
                        new PricingUpdateDTO(BigDecimal.TEN, BigDecimal.valueOf(100), null)))
                .expectNextMatches(VehicleDetailResponseDTO.class::isInstance)
                .verifyComplete();
    }

    @Test
    void shouldUpdateVehicleSchedules() {
        UUID id = sampleVehicle.getId();
        ScheduleRequestDTO schedule = new ScheduleRequestDTO(
                LocalDateTime.now(), LocalDateTime.now().plusDays(1), "MAINTENANCE", "Test");
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(scheduleService.addUnavailability(any(), eq(ResourceType.VEHICLE), eq(id), any()))
                .thenReturn(Mono.just(ScheduleEntity.builder().id(UUID.randomUUID()).build()));
        when(scheduleService.getResourceSchedule(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(reviewService.getReviews(ResourceType.VEHICLE, id)).thenReturn(Flux.empty());
        when(organizationRepository.findById(sampleVehicle.getOrganizationId())).thenReturn(Mono.just(
                OrganizationEntity.builder().id(sampleVehicle.getOrganizationId()).build()));
        stubEnrichVehicle();

        StepVerifier.create(vehicleUseCase.updateVehicleSchedules(id, new ScheduleUpdateDTO(List.of(schedule))))
                .expectNextMatches(VehicleDetailResponseDTO.class::isInstance)
                .verifyComplete();
    }

    @Test
    void shouldDeleteVehicle() {
        UUID id = sampleVehicle.getId();
        when(vehicleRepository.findById(id)).thenReturn(Mono.just(sampleVehicle));
        when(vehicleRepository.delete(any())).thenReturn(Mono.empty());
        when(organizationService.updateVehicleCounter(sampleVehicle.getOrganizationId(), -1)).thenReturn(Mono.empty());
        when(agencyRepository.findById(sampleVehicle.getAgencyId())).thenReturn(Mono.just(
                AgencyEntity.builder().id(sampleVehicle.getAgencyId()).totalVehicles(1).activeVehicles(1).build()));
        when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(vehicleUseCase.deleteVehicle(id))
                .verifyComplete();
    }
}
