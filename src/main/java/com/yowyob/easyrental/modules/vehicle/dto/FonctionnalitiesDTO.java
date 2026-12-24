package com.yowyob.easyrental.modules.vehicle.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Équipements d'un véhicule, tous affichés au client (fiche et réservations).
 *
 * <p>Les anciennes cases jamais montrées au client (ceinture, couchette, eau, housses, entrée audio) ont été
 * retirées : les JSON déjà stockés qui les contiennent restent lisibles grâce à {@code ignoreUnknown}.</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FonctionnalitiesDTO(
    boolean air_condition, boolean usb_input, boolean child_seat, boolean bluetooth,
    boolean onboard_computer, boolean gps, boolean luggage
) {}
