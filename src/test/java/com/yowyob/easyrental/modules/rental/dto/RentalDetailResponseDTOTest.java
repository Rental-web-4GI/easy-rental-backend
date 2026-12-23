package com.yowyob.easyrental.modules.rental.dto;

import com.yowyob.easyrental.modules.driver.dto.DriverResponseDTO;
import com.yowyob.easyrental.modules.rental.domain.RentalEntity;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleResponseDTO;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RentalDetailResponseDTOTest {

    @Test
    void clientViewShouldHideVehicleInternalsAndDriverDocuments() {
        VehicleResponseDTO vehicle = mock(VehicleResponseDTO.class);
        VehicleResponseDTO publicVehicle = mock(VehicleResponseDTO.class);
        when(vehicle.toPublicView()).thenReturn(publicVehicle);
        DriverResponseDTO driver = new DriverResponseDTO(UUID.randomUUID(), null, null, "Jean", "Mbarga",
                "+237690000000", 30, 1, "profil.jpg", "cni.jpg", "permis.jpg", "CNI-1", "LIC-1",
                LocalDate.of(2030, 1, 1), 5, 4.5, "AVAILABLE", null, null, null);
        RentalEntity rental = RentalEntity.builder().id(UUID.randomUUID()).build();

        RentalDetailResponseDTO view = new RentalDetailResponseDTO(rental, vehicle, driver, null).toClientView();

        assertSame(rental, view.rental());
        assertSame(publicVehicle, view.vehicle());
        assertEquals("Jean", view.driver().firstname());
        assertEquals("profil.jpg", view.driver().profilUrl());
        assertNull(view.driver().cniNumber());
        assertNull(view.driver().cniUrl());
        assertNull(view.driver().licenseNumber());
        assertNull(view.driver().drivingLicenseUrl());
        assertNull(view.driver().licenseExpiry());
    }

    @Test
    void clientViewShouldAcceptMissingVehicleAndDriver() {
        RentalDetailResponseDTO view = new RentalDetailResponseDTO(null, null, null, null).toClientView();
        assertNull(view.vehicle());
        assertNull(view.driver());
    }
}
