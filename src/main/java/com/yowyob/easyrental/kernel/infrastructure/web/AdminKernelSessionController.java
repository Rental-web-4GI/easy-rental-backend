package com.yowyob.easyrental.kernel.infrastructure.web;

import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider.SessionState;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Console admin — « Connexion Kernel » : état de la session applicative du compte de service
 * et saisie du code MFA reçu par email. Les réponses ne contiennent jamais de jeton.
 */
@RestController
@RequestMapping("/api/admin/kernel/session")
@RequiredArgsConstructor
@Tag(name = "Admin Kernel Session", description = "Session applicative Kernel (compte de service) (admin only)")
@SecurityRequirement(name = "bearerAuth")
public class AdminKernelSessionController {

    private final KernelAppTokenProvider appTokenProvider;

    public record ConfirmMfaRequest(String code) {}

    @Operation(summary = "État de la session Kernel du compte de service (sans jeton)")
    @GetMapping
    @PreAuthorize("hasRole('ADMIN')")
    public Mono<SessionState> getState() {
        return Mono.fromSupplier(appTokenProvider::getState);
    }

    @Operation(summary = "Demander un code MFA (envoyé par email au détenteur du compte de service)")
    @PostMapping("/request-mfa")
    @PreAuthorize("hasRole('ADMIN')")
    public Mono<SessionState> requestMfa() {
        return appTokenProvider.requestMfa();
    }

    @Operation(summary = "Valider le code MFA reçu par email et ouvrir la session Kernel")
    @PostMapping("/confirm-mfa")
    @PreAuthorize("hasRole('ADMIN')")
    public Mono<SessionState> confirmMfa(@RequestBody(required = false) ConfirmMfaRequest body) {
        return appTokenProvider.confirmMfa(body != null ? body.code() : null);
    }
}
