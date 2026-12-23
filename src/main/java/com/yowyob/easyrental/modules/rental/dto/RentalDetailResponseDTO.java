package com.yowyob.easyrental.modules.rental.dto;

import com.yowyob.easyrental.modules.agency.dto.AgencyResponseDTO;
import com.yowyob.easyrental.modules.driver.dto.DriverResponseDTO;
import com.yowyob.easyrental.modules.rental.domain.RentalEntity;
import com.yowyob.easyrental.modules.vehicle.dto.VehicleResponseDTO;

public record RentalDetailResponseDTO(
    RentalEntity rental,
    VehicleResponseDTO vehicle,
    DriverResponseDTO driver, // Peut être null si aucun chauffeur n'est sélectionné
    AgencyResponseDTO agency
) {

    /**
     * Vue destinée au client : véhicule en vue publique (ni VIN ni assurance) et chauffeur sans ses pièces
     * (n° et scans de CNI et de permis), qui restent des données internes à l'agence.
     */
    public RentalDetailResponseDTO toClientView() {
        return new RentalDetailResponseDTO(
            rental,
            vehicle != null ? vehicle.toPublicView() : null,
            driver != null ? publicDriver(driver) : null,
            agency);
    }

    private static DriverResponseDTO publicDriver(DriverResponseDTO d) {
        return new DriverResponseDTO(d.id(), d.organizationId(), d.agencyId(), d.firstname(), d.lastname(), d.tel(),
            d.age(), d.gender(), d.profilUrl(), null, null, null, null, null, d.yearsExperience(), d.rating(),
            d.status(), d.createdAt(), d.updatedAt(), d.pricing());
    }
}
