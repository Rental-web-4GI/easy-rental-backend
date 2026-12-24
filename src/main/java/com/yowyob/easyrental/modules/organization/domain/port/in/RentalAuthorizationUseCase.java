package com.yowyob.easyrental.modules.organization.domain.port.in;

import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationDTO;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

/**
 * Autorisation donnée par le propriétaire à Rental d'agir pour son entreprise dans le Kernel
 * (application grant). Le propriétaire n'agit que sur SA propre organisation.
 */
public interface RentalAuthorizationUseCase {

    /** État de l'autorisation, vérifié auprès du Kernel quand c'est possible. */
    Mono<RentalAuthorizationDTO> getAuthorization(UUID organizationId);

    /** Autorise Rental (permissions null ou vides = permissions par défaut). */
    Mono<RentalAuthorizationDTO> grant(UUID organizationId, List<String> permissions);

    /** Retire l'autorisation de Rental. */
    Mono<RentalAuthorizationDTO> revoke(UUID organizationId);
}
