package com.yowyob.easyrental.modules.organization.dto;

import java.util.List;

/**
 * Corps optionnel de {@code PUT /api/organizations/{id}/rental-authorization}.
 *
 * @param permissions permissions à accorder ; absent ou vide = les permissions demandées par défaut
 */
public record RentalAuthorizationRequest(List<String> permissions) {
}
