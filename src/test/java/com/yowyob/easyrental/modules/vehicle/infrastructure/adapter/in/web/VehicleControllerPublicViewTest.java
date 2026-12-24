package com.yowyob.easyrental.modules.vehicle.infrastructure.adapter.in.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yowyob.easyrental.modules.driver.domain.port.in.DriverUseCase;
import com.yowyob.easyrental.modules.pricing.domain.PricingEntity;
import com.yowyob.easyrental.modules.vehicle.domain.port.in.VehicleUseCase;
import com.yowyob.easyrental.modules.vehicle.dto.InsuranceDTO;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleDetailResponseDTO;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleResponseDTO;
import com.yowyob.easyrental.shared.security.AccessControlService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.test.StepVerifier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * VIN et assurance : visibles dans les consoles (propriétaire, employé), masqués pour le client et le visiteur.
 */
class VehicleControllerPublicViewTest {

    private final VehicleUseCase vehicleUseCase = mock(VehicleUseCase.class);
    private final VehicleController controller = new VehicleController(
            vehicleUseCase, mock(DriverUseCase.class), mock(AccessControlService.class));

    private static VehicleResponseDTO vehicle(UUID id) {
        return new VehicleResponseDTO(
                id, UUID.randomUUID(), UUID.randomUUID(), "LT-456-CE", "JTDBR32E720123456", "Toyota", "Yaris",
                null, 5, 1000.0, "AVAILABLE", "Noir", "MANUAL", null, null, null,
                new InsuranceDTO("Activa", "POL-1", null), new String[0], new String[0], new PricingEntity());
    }

    private static UsernamePasswordAuthenticationToken auth(String role) {
        return new UsernamePasswordAuthenticationToken("u", null, List.of(new SimpleGrantedAuthority(role)));
    }

    @Test
    void visitorCatalogHidesVinAndInsurance() {
        when(vehicleUseCase.getAvailableVehicles()).thenReturn(Flux.just(vehicle(UUID.randomUUID())));

        StepVerifier.create(controller.getAvailableVehicles())
                .assertNext(v -> {
                    assertThat(v.vinNumber()).isNull();
                    assertThat(v.insuranceDetails()).isNull();
                    assertThat(v.licencePlate()).isEqualTo("LT-456-CE");
                })
                .verifyComplete();
    }

    @Test
    void clientDetailsHideVin() {
        UUID id = UUID.randomUUID();
        when(vehicleUseCase.getVehicleDetails(id)).thenReturn(Mono.just(
                new VehicleDetailResponseDTO(vehicle(id), new PricingEntity(), List.of(), 4.5, List.of(), false)));

        StepVerifier.create(controller.getVehicleDetails(id)
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth("ROLE_CLIENT"))))
                .assertNext(res -> assertThat(res.getBody().vehicle().vinNumber()).isNull())
                .verifyComplete();
    }

    @Test
    void fleetConsolesKeepVinAndInsurance() {
        UUID id = UUID.randomUUID();
        when(vehicleUseCase.getVehicleDetails(id)).thenReturn(Mono.just(
                new VehicleDetailResponseDTO(vehicle(id), new PricingEntity(), List.of(), 4.5, List.of(), false)));
        UUID orgId = UUID.randomUUID();
        when(vehicleUseCase.getVehiclesByOrg(orgId)).thenReturn(Flux.just(vehicle(UUID.randomUUID())));

        StepVerifier.create(controller.getVehicleDetails(id)
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth("ROLE_STAFF"))))
                .assertNext(res -> {
                    assertThat(res.getBody().vehicle().vinNumber()).isEqualTo("JTDBR32E720123456");
                    assertThat(res.getBody().vehicle().insuranceDetails()).isNotNull();
                })
                .verifyComplete();
        StepVerifier.create(controller.getAllByOrg(orgId)
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth("ROLE_ORGANIZATION"))))
                .assertNext(v -> assertThat(v.vinNumber()).isEqualTo("JTDBR32E720123456"))
                .verifyComplete();
    }
}
