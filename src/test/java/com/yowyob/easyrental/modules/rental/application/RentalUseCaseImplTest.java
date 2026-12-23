package com.yowyob.easyrental.modules.rental.application;

import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.AuthUserPort;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.agency.dto.AgencyResponseDTO;
import com.yowyob.easyrental.modules.agency.mapper.AgencyMapper;
import com.yowyob.easyrental.modules.driver.domain.port.in.DriverUseCase;
import com.yowyob.easyrental.modules.driver.dto.DriverResponseDTO;
import com.yowyob.easyrental.modules.notification.domain.port.in.NotificationUseCase;
import com.yowyob.easyrental.modules.notification.dto.NotificationResponseDTO;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.pricing.domain.port.in.PricingUseCase;
import com.yowyob.easyrental.modules.pricing.domain.PricingEntity;
import com.yowyob.easyrental.modules.rental.domain.RentalEntity;
import com.yowyob.easyrental.modules.rental.domain.port.out.RentalRepositoryPort;
import com.yowyob.easyrental.modules.rental.domain.port.in.RentalPaymentUseCase;
import com.yowyob.easyrental.modules.rental.dto.PaymentRequest;
import com.yowyob.easyrental.modules.rental.dto.AgencyRentalRequest;
import com.yowyob.easyrental.modules.rental.dto.RentalDetailResponseDTO;
import com.yowyob.easyrental.modules.rental.dto.RentalInitRequest;
import com.yowyob.easyrental.modules.rental.dto.RentalInitResponse;
import com.yowyob.easyrental.modules.schedule.domain.port.in.ScheduleUseCase;
import com.yowyob.easyrental.modules.schedule.domain.ScheduleEntity;
import com.yowyob.easyrental.modules.vehicle.domain.port.in.VehicleUseCase;
import com.yowyob.easyrental.modules.vehicle.domain.VehicleEntity;
import com.yowyob.easyrental.modules.vehicle.domain.port.out.VehicleRepositoryPort;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleResponseDTO;
import com.yowyob.easyrental.shared.enums.RentalStatus;
import com.yowyob.easyrental.shared.enums.RentalType;
import com.yowyob.easyrental.shared.enums.ResourceType;
import com.yowyob.easyrental.shared.exception.ResourceNotFoundException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RentalUseCaseImplTest {

    @Mock private RentalRepositoryPort rentalRepository;
    @Mock private VehicleRepositoryPort vehicleRepository;
    @Mock private AgencyRepositoryPort agencyRepository;
    @Mock private OrganizationRepositoryPort organizationRepository;
    @Mock private PricingUseCase pricingService;
    @Mock private ScheduleUseCase scheduleService;
    @Mock private NotificationUseCase notificationService;
    @Mock private RentalPaymentUseCase rentalPaymentUseCase;
    @Mock private AgencyMapper agencyMapper;
    @Mock private VehicleUseCase vehicleService;
    @Mock private DriverUseCase driverService;
    @Mock private AuthUserPort authUserPort;
    @Mock private com.yowyob.easyrental.modules.loyalty.domain.port.in.LoyaltyUseCase loyaltyUseCase;
    @InjectMocks private RentalUseCaseImpl rentalUseCase;

    private UUID vehicleId;
    private UUID agencyId;
    private UUID orgId;
    private VehicleEntity vehicle;
    private AgencyEntity agency;

    @BeforeEach
    void setUp() {
        vehicleId = UUID.randomUUID();
        agencyId = UUID.randomUUID();
        orgId = UUID.randomUUID();
        vehicle = VehicleEntity.builder().id(vehicleId).agencyId(agencyId).organizationId(orgId).build();
        agency = AgencyEntity.builder().id(agencyId).organizationId(orgId).name("Agency").build();
        doReturn(Mono.just(mock(NotificationResponseDTO.class)))
                .when(notificationService)
                .createNotification(nullable(UUID.class), nullable(UUID.class), any(), any(),
                        nullable(UUID.class), nullable(UUID.class), any(), any(Object[].class));
        when(driverService.getDriverById(any())).thenReturn(Mono.empty());
        when(authUserPort.savePhoneIfMissing(any(), any())).thenReturn(Mono.just(true));
    }

    private static DriverResponseDTO driverWithLicenseExpiry(UUID driverId, LocalDate expiry) {
        return new DriverResponseDTO(driverId, null, null, "Jean", "Mbarga", null, 30, 1, null, null, null,
                null, "LIC-1", expiry, 5, null, "AVAILABLE", null, null, null);
    }

    private AgencyRentalRequest counterRequest(String email, String cni, UUID driverId, LocalDate clientExpiry) {
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        return new AgencyRentalRequest("Client Name", "690000000", email, cni, vehicleId, driverId,
                start, start.plusDays(2), RentalType.DAILY, null, null, clientExpiry);
    }

    /** Stubs nécessaires à une création au comptoir sans chauffeur obligatoire. */
    private void stubCounterCreation() {
        PricingEntity vehiclePrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(100)).build();
        PricingEntity driverPrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(50)).build();
        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(
                OrganizationEntity.builder().id(orgId).isDriverBookingRequired(false).build()));
        when(pricingService.getPricing(ResourceType.VEHICLE, vehicleId)).thenReturn(Mono.just(vehiclePrice));
        when(pricingService.getPricing(eq(ResourceType.DRIVER), any())).thenReturn(Mono.just(driverPrice));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));
        when(rentalRepository.countConflictingRentals(any(), any(), any())).thenReturn(Mono.just(0L));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(rentalPaymentUseCase.processPayment(any(), any(PaymentRequest.class)))
                .thenAnswer(inv -> Mono.just(RentalEntity.builder().id(UUID.randomUUID()).build()));
    }

    @Test
    void shouldReturnErrorWhenRentalNotFound() {
        UUID id = UUID.randomUUID();
        when(rentalRepository.findById(id)).thenReturn(Mono.empty());

        StepVerifier.create(rentalUseCase.getRentalDetails(id))
                .expectError(ResourceNotFoundException.class)
                .verify();
    }

    @Test
    void shouldGetRentalDetails() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).vehicleId(vehicleId).agencyId(agencyId).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(vehicleService.getVehicleById(vehicleId)).thenReturn(Mono.just(mock(VehicleResponseDTO.class)));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(rentalUseCase.getRentalDetails(rentalId))
                .expectNextMatches(RentalDetailResponseDTO.class::isInstance)
                .verifyComplete();
    }

    @Test
    void shouldGetRentalDetailsWhenVehicleMissing() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).vehicleId(vehicleId).agencyId(agencyId).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(vehicleService.getVehicleById(vehicleId)).thenReturn(Mono.empty());
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));

        StepVerifier.create(rentalUseCase.getRentalDetails(rentalId))
                .expectNextMatches(dto -> dto.rental().getId().equals(rentalId) && dto.vehicle() == null)
                .verifyComplete();
    }

    @Test
    void shouldGetClientActiveReservations() {
        UUID clientId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(UUID.randomUUID()).clientId(clientId)
                .status(RentalStatus.PENDING).build();
        when(rentalRepository.findAllByClientIdAndStatusIn(any(), any())).thenReturn(Flux.just(rental));

        StepVerifier.create(rentalUseCase.getClientActiveReservations(clientId))
                .expectNextCount(1)
                .verifyComplete();
    }

    @Test
    void shouldGetClientRentalsHistory() {
        UUID clientId = UUID.randomUUID();
        when(rentalRepository.findAllByClientIdAndStatusIn(any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(rentalUseCase.getClientRentalsHistory(clientId))
                .verifyComplete();
    }

    @Test
    void shouldStartRentalWhenPaid() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).status(RentalStatus.PAID)
                .amountPaid(BigDecimal.TEN).totalAmount(BigDecimal.TEN).agencyId(agencyId).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(rentalUseCase.startRental(rentalId))
                .expectNextMatches(r -> r.getStatus() == RentalStatus.ONGOING)
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenStartRentalNotPaid() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).status(RentalStatus.PENDING).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));

        StepVerifier.create(rentalUseCase.startRental(rentalId))
                .expectError(com.yowyob.easyrental.shared.exception.RentalConflictException.class)
                .verify();
    }

    @Test
    void shouldSignalEndRental() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).status(RentalStatus.ONGOING)
                .agencyId(agencyId).vehicleId(vehicleId).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(rentalUseCase.signalEndRental(rentalId))
                .expectNextMatches(r -> r.getStatus() == RentalStatus.UNDER_REVIEW)
                .verifyComplete();
    }

    @Test
    void shouldValidateReturn() {
        UUID rentalId = UUID.randomUUID();
        LocalDateTime end = LocalDateTime.now().plusDays(1);
        RentalEntity rental = RentalEntity.builder().id(rentalId).status(RentalStatus.UNDER_REVIEW)
                .agencyId(agencyId).vehicleId(vehicleId).endDate(end).clientId(UUID.randomUUID()).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(scheduleService.addUnavailability(any(), any(), any(), any()))
                .thenReturn(Mono.just(ScheduleEntity.builder().id(UUID.randomUUID()).build()));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(rentalUseCase.validateReturn(rentalId))
                .expectNextMatches(r -> r.getStatus() == RentalStatus.COMPLETED)
                .verifyComplete();
    }

    @Test
    void shouldCancelRental() {
        UUID rentalId = UUID.randomUUID();
        RentalEntity rental = RentalEntity.builder().id(rentalId).status(RentalStatus.PENDING)
                .amountPaid(BigDecimal.ZERO).vehicleId(vehicleId).agencyId(agencyId)
                .startDate(LocalDateTime.now()).endDate(LocalDateTime.now().plusDays(1)).build();
        when(rentalRepository.findById(rentalId)).thenReturn(Mono.just(rental));
        when(scheduleService.removeScheduleForRental(any(), any(), any(), any())).thenReturn(Mono.empty());
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(rentalUseCase.cancelRental(rentalId))
                .expectNextMatches(r -> r.getStatus() == RentalStatus.CANCELLED)
                .verifyComplete();
    }

    @Test
    void shouldInitiateRental() {
        UUID clientId = UUID.randomUUID();
        UUID driverId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now();
        LocalDateTime end = start.plusDays(2);
        RentalInitRequest request = new RentalInitRequest(
                vehicleId, driverId, start, end, RentalType.DAILY, "690000000", null);
        PricingEntity vehiclePrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(100)).build();
        PricingEntity driverPrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(50)).build();
        UserEntity client = UserEntity.builder()
                .id(clientId)
                .fullname("Franck Client")
                .email("franck@gmail.com")
                .build();

        when(authUserPort.findById(clientId)).thenReturn(Mono.just(client));
        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(
                OrganizationEntity.builder().id(orgId).isDriverBookingRequired(true).build()));
        when(pricingService.getPricing(ResourceType.VEHICLE, vehicleId)).thenReturn(Mono.just(vehiclePrice));
        when(pricingService.getPricing(ResourceType.DRIVER, driverId)).thenReturn(Mono.just(driverPrice));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));
        when(rentalRepository.findExistingPendingRental(clientId, vehicleId)).thenReturn(Mono.empty());
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    @Test
    void shouldRejectInitiateRentalWhenStartDateIsInThePast() {
        UUID clientId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now().minusDays(2);
        LocalDateTime end = start.plusDays(1);
        RentalInitRequest request = new RentalInitRequest(
                vehicleId, null, start, end, RentalType.DAILY, "690000000", null);

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectError(ValidationException.class)
                .verify();
    }

    @Test
    void shouldCreateAgencyRental() {
        UUID driverId = UUID.randomUUID();
        LocalDateTime start = LocalDateTime.now();
        LocalDateTime end = start.plusDays(1);
        AgencyRentalRequest request = new AgencyRentalRequest(
                "Client Name", "690000000", "client@test.com", "CNI123",
                vehicleId, driverId, start, end, RentalType.DAILY, null, null, null);
        PricingEntity vehiclePrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(100)).build();
        PricingEntity driverPrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(50)).build();

        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(pricingService.getPricing(ResourceType.VEHICLE, vehicleId)).thenReturn(Mono.just(vehiclePrice));
        when(pricingService.getPricing(ResourceType.DRIVER, driverId)).thenReturn(Mono.just(driverPrice));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));
        when(rentalRepository.countConflictingRentals(any(), any(), any())).thenReturn(Mono.just(0L));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(rentalPaymentUseCase.processPayment(any(), any(PaymentRequest.class)))
                .thenAnswer(inv -> Mono.just(RentalEntity.builder().id(UUID.randomUUID()).build()));

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    @Test
    void agencyRentalWithoutDriverShouldBeRejectedWhenOrganizationRequiresOne() {
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        AgencyRentalRequest request = new AgencyRentalRequest(
                "Client Name", "690000000", null, "CNI123",
                vehicleId, null, start, start.plusDays(1), RentalType.DAILY, null, null, null);
        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(organizationRepository.findById(vehicle.getOrganizationId())).thenReturn(Mono.just(
                OrganizationEntity.builder().id(vehicle.getOrganizationId()).isDriverBookingRequired(true).build()));

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, request))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("Driver selection is required"))
                .verify();

        verify(rentalRepository, never()).save(any());
    }

    @Test
    void agencyRentalWithoutDriverShouldBeAcceptedWhenOrganizationDoesNotRequireOne() {
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        AgencyRentalRequest request = new AgencyRentalRequest(
                "Client Name", "690000000", null, "CNI123",
                vehicleId, null, start, start.plusDays(1), RentalType.DAILY, null, null, null);
        PricingEntity vehiclePrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(100)).build();
        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(organizationRepository.findById(vehicle.getOrganizationId())).thenReturn(Mono.just(
                OrganizationEntity.builder().id(vehicle.getOrganizationId()).isDriverBookingRequired(false).build()));
        when(pricingService.getPricing(ResourceType.VEHICLE, vehicleId)).thenReturn(Mono.just(vehiclePrice));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));
        when(rentalRepository.countConflictingRentals(any(), any(), any())).thenReturn(Mono.just(0L));
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(rentalPaymentUseCase.processPayment(any(), any(PaymentRequest.class)))
                .thenAnswer(inv -> Mono.just(RentalEntity.builder().id(UUID.randomUUID()).build()));

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    @Test
    void shouldGetAgencyReservations() {
        when(rentalRepository.findAllByAgencyIdAndStatusIn(any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(rentalUseCase.getAgencyReservations(agencyId))
                .verifyComplete();
    }

    @Test
    void shouldGetAgencyRentals() {
        when(rentalRepository.findAllByAgencyIdAndStatusIn(any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(rentalUseCase.getAgencyRentals(agencyId))
                .verifyComplete();
    }

    @Test
    void shouldGetOrganizationReservations() {
        when(rentalRepository.findAllByOrganizationIdAndStatusIn(any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(rentalUseCase.getOrganizationReservations(orgId))
                .verifyComplete();
    }

    @Test
    void shouldGetOrganizationRentals() {
        when(rentalRepository.findAllByOrganizationIdAndStatusIn(any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(rentalUseCase.getOrganizationRentals(orgId))
                .verifyComplete();
    }

    // --- Comptoir : pièce d'identité, email, permis -------------------------------------------

    @Test
    void counterRentalWithoutIdDocumentShouldBeRejected() {
        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, counterRequest(null, "   ", null, null)))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("pièce d'identité"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void counterRentalWithInvalidEmailShouldBeRejected() {
        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId,
                        counterRequest("pas-un-email", "CNI123", null, null)))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().startsWith("Email du client invalide"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void counterRentalShouldStoreTrimmedEmailAndUppercaseIdDocument() {
        stubCounterCreation();

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId,
                        counterRequest("  client@test.com ", " ab  123 ", null, null)))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();

        ArgumentCaptor<RentalEntity> saved = ArgumentCaptor.forClass(RentalEntity.class);
        verify(rentalRepository).save(saved.capture());
        org.junit.jupiter.api.Assertions.assertEquals("client@test.com", saved.getValue().getClientEmail());
        org.junit.jupiter.api.Assertions.assertEquals("AB 123", saved.getValue().getCniNumber());
        org.junit.jupiter.api.Assertions.assertEquals("+237690000000", saved.getValue().getClientPhone());
    }

    @Test
    void counterRentalWithBlankEmailShouldStoreNoEmail() {
        stubCounterCreation();

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, counterRequest("  ", "CNI123", null, null)))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();

        ArgumentCaptor<RentalEntity> saved = ArgumentCaptor.forClass(RentalEntity.class);
        verify(rentalRepository).save(saved.capture());
        org.junit.jupiter.api.Assertions.assertNull(saved.getValue().getClientEmail());
    }

    @Test
    void counterRentalWithExpiredDriverLicenseShouldBeRejected() {
        UUID driverId = UUID.randomUUID();
        stubCounterCreation();
        when(driverService.getDriverById(driverId)).thenReturn(Mono.just(
                driverWithLicenseExpiry(driverId, LocalDate.now().minusDays(1))));

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, counterRequest(null, "CNI123", driverId, null)))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("du chauffeur Jean Mbarga a expiré"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void counterRentalWithValidDriverLicenseShouldBeAccepted() {
        UUID driverId = UUID.randomUUID();
        stubCounterCreation();
        when(driverService.getDriverById(driverId)).thenReturn(Mono.just(
                driverWithLicenseExpiry(driverId, LocalDate.now().plusYears(1))));

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, counterRequest(null, "CNI123", driverId, null)))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    @Test
    void counterRentalWithExpiredClientLicenseShouldBeRejectedWhenClientDrives() {
        stubCounterCreation();

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId,
                        counterRequest(null, "CNI123", null, LocalDate.now().minusMonths(2))))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("du client a expiré"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void counterRentalShouldIgnoreClientLicenseWhenADriverIsAssigned() {
        UUID driverId = UUID.randomUUID();
        stubCounterCreation();

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId,
                        counterRequest(null, "CNI123", driverId, LocalDate.now().minusMonths(2))))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    // --- Réservation client : permis du chauffeur, téléphone mémorisé -------------------------

    private RentalInitRequest stubClientBooking(UUID clientId, UUID driverId, UserEntity client) {
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        PricingEntity vehiclePrice = PricingEntity.builder().pricePerDay(BigDecimal.valueOf(100)).build();
        when(authUserPort.findById(clientId)).thenReturn(Mono.just(client));
        when(vehicleRepository.findById(vehicleId)).thenReturn(Mono.just(vehicle));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(
                OrganizationEntity.builder().id(orgId).isDriverBookingRequired(false).build()));
        when(pricingService.getPricing(ResourceType.VEHICLE, vehicleId)).thenReturn(Mono.just(vehiclePrice));
        when(pricingService.getPricing(eq(ResourceType.DRIVER), any())).thenReturn(Mono.just(vehiclePrice));
        when(agencyRepository.findById(agencyId)).thenReturn(Mono.just(agency));
        when(agencyMapper.toDto(agency)).thenReturn(mock(AgencyResponseDTO.class));
        when(rentalRepository.findExistingPendingRental(clientId, vehicleId)).thenReturn(Mono.empty());
        when(rentalRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        return new RentalInitRequest(vehicleId, driverId, start, start.plusDays(3), RentalType.DAILY,
                "6 90 00 00 00", null);
    }

    @Test
    void clientBookingWithDriverLicenseExpiringDuringRentalShouldBeRejected() {
        UUID clientId = UUID.randomUUID();
        UUID driverId = UUID.randomUUID();
        RentalInitRequest request = stubClientBooking(clientId, driverId,
                UserEntity.builder().id(clientId).role("CLIENT").build());
        when(driverService.getDriverById(driverId)).thenReturn(Mono.just(
                driverWithLicenseExpiry(driverId, LocalDate.now().plusDays(1))));

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("avant la fin de la location"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void firstClientBookingShouldRememberPhoneInProfile() {
        UUID clientId = UUID.randomUUID();
        UserEntity client = UserEntity.builder().id(clientId).role("CLIENT").build();
        RentalInitRequest request = stubClientBooking(clientId, null, client);

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();

        verify(authUserPort).savePhoneIfMissing(clientId, "+237690000000");
    }

    @Test
    void clientBookingShouldKeepExistingProfilePhone() {
        UUID clientId = UUID.randomUUID();
        UserEntity client = UserEntity.builder().id(clientId).role("CLIENT").phone("+237677000000").build();
        RentalInitRequest request = stubClientBooking(clientId, null, client);

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();

        verify(authUserPort, never()).savePhoneIfMissing(any(), any());
    }

    @Test
    void phoneMemoryFailureShouldNotBlockClientBooking() {
        UUID clientId = UUID.randomUUID();
        RentalInitRequest request = stubClientBooking(clientId, null,
                UserEntity.builder().id(clientId).role("CLIENT").build());
        when(authUserPort.savePhoneIfMissing(any(), any())).thenReturn(Mono.error(new IllegalStateException("db")));

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectNextMatches(RentalInitResponse::isAllowed)
                .verifyComplete();
    }

    // --- Tarif obligatoire pour le mode choisi -------------------------------------------------

    @Test
    void hourlyCounterRentalWithoutVehicleHourlyPriceShouldBeRejected() {
        stubCounterCreation(); // véhicule : prix par jour uniquement
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        AgencyRentalRequest request = new AgencyRentalRequest("Client Name", "690000000", null, "CNI123",
                vehicleId, null, start, start.plusHours(3), RentalType.HOURLY, null, null, null);

        StepVerifier.create(rentalUseCase.createAgencyRental(agencyId, request))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().startsWith("Ce véhicule n'a pas de prix à l'heure"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void hourlyClientBookingWithoutVehicleHourlyPriceShouldBeRejected() {
        UUID clientId = UUID.randomUUID();
        stubClientBooking(clientId, null, UserEntity.builder().id(clientId).role("CLIENT").build());
        LocalDateTime start = LocalDateTime.now().plusHours(1);
        RentalInitRequest request = new RentalInitRequest(vehicleId, null, start, start.plusHours(2),
                RentalType.HOURLY, "690000000", null);

        StepVerifier.create(rentalUseCase.initiateRental(clientId, request))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("pas de prix à l'heure"))
                .verify();
        verify(rentalRepository, never()).save(any());
    }

    @Test
    void requirePricedForShouldRejectDriverWithoutRateForMode() {
        PricingEntity vehicleRates = PricingEntity.builder().pricePerDay(BigDecimal.TEN)
                .pricePerHour(BigDecimal.ONE).build();
        PricingEntity driverDailyOnly = PricingEntity.builder().pricePerDay(BigDecimal.TEN).build();

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                RentalUseCaseImpl.requirePricedFor(RentalType.HOURLY, vehicleRates, null));
        ValidationException e = org.junit.jupiter.api.Assertions.assertThrows(ValidationException.class, () ->
                RentalUseCaseImpl.requirePricedFor(RentalType.HOURLY, vehicleRates, driverDailyOnly));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().startsWith("Le chauffeur choisi n'a pas de tarif"));
    }
}
