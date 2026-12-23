package com.yowyob.easyrental.modules.vehicle.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Formulaire véhicule (création et modification complète).
 *
 * <p>Obligatoires (contrôlés par {@code VehicleRequestValidator}) : agence, catégorie, marque, modèle,
 * immatriculation, et le prix par jour à la création. Tout le reste est facultatif. Le statut n'est plus
 * saisi dans ce formulaire (création = AVAILABLE, puis « Tarifs &amp; statut ») : {@code statut} n'est
 * conservé que pour les anciens clients et ignoré s'il est absent. Les prix ne sont lus qu'à la création ;
 * ensuite ils se modifient via {@code PUT /api/vehicles/{id}/pricing}.</p>
 */
public record VehicleRequestDTO(
    UUID agencyId,
    UUID categoryId,
    String licencePlate,
    String vinNumber,
    String brand,
    String model,
    LocalDateTime yearProduction,
    Integer places,
    Double kilometrage,
    String statut,
    String color,
    String transmission,

    // Équipements
    FonctionnalitiesDTO functionalities,

    // Technique
    EngineDTO engineDetails,
    FuelEfficiencyDTO fuelEfficiency,

    // Assurance
    InsuranceDTO insuranceDetails,

    String[] description,
    String[] images,

    // Tarifs saisis à la création (price_per_day obligatoire, price_per_hour facultatif)
    BigDecimal pricePerDay,
    BigDecimal pricePerHour
) {}
