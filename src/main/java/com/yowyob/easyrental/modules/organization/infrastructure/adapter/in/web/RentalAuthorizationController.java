package com.yowyob.easyrental.modules.organization.infrastructure.adapter.in.web;

import com.yowyob.easyrental.modules.organization.domain.port.in.RentalAuthorizationUseCase;
import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationDTO;
import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * Accès de Rental à l'entreprise Yowyob (autorisation d'application Kernel), géré par le
 * propriétaire sur sa propre organisation.
 */
@RestController
@RequestMapping("/api/organizations/{id}/rental-authorization")
@RequiredArgsConstructor
@Tag(name = "Rental Authorization", description = "Autorisation donnée à Rental d'agir pour l'entreprise Yowyob")
@SecurityRequirement(name = "bearerAuth")
public class RentalAuthorizationController {

    private final RentalAuthorizationUseCase rentalAuthorizationUseCase;

    @Operation(summary = "État de l'accès de Rental à l'entreprise Yowyob")
    @GetMapping
    @PreAuthorize("hasRole('ORGANIZATION')")
    public Mono<ResponseEntity<RentalAuthorizationDTO>> get(@PathVariable UUID id) {
        return rentalAuthorizationUseCase.getAuthorization(id).map(ResponseEntity::ok);
    }

    @Operation(summary = "Autoriser Rental à agir pour l'entreprise Yowyob")
    @PutMapping
    @PreAuthorize("hasRole('ORGANIZATION')")
    public Mono<ResponseEntity<RentalAuthorizationDTO>> grant(
            @PathVariable UUID id,
            @RequestBody(required = false) RentalAuthorizationRequest request) {
        return rentalAuthorizationUseCase.grant(id, request != null ? request.permissions() : null)
                .map(ResponseEntity::ok);
    }

    @Operation(summary = "Retirer l'accès de Rental à l'entreprise Yowyob")
    @DeleteMapping
    @PreAuthorize("hasRole('ORGANIZATION')")
    public Mono<ResponseEntity<RentalAuthorizationDTO>> revoke(@PathVariable UUID id) {
        return rentalAuthorizationUseCase.revoke(id).map(ResponseEntity::ok);
    }
}
