package com.yowyob.easyrental.modules.rental.infrastructure.adapter.in.web;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Mono;

import java.util.Set;

/**
 * Qui voit les données internes d'une location (VIN, assurance, pièces du chauffeur) : les comptes de
 * l'agence et de l'organisation, et l'admin. Les clients reçoivent la vue client.
 */
final class RentalViewPolicy {

    private static final Set<String> FLEET_AUTHORITIES = Set.of("ROLE_ORGANIZATION", "ROLE_STAFF", "ROLE_ADMIN");

    private RentalViewPolicy() {
    }

    /** {@code true} si l'appelant est un compte agence, organisation ou admin. */
    static Mono<Boolean> callerSeesFleetData() {
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> Mono.justOrEmpty(ctx.getAuthentication()))
                .map(auth -> auth.isAuthenticated() && auth.getAuthorities().stream()
                        .map(GrantedAuthority::getAuthority)
                        .anyMatch(FLEET_AUTHORITIES::contains))
                .defaultIfEmpty(false);
    }
}
