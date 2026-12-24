package com.yowyob.easyrental.modules.onboarding.domain.port.in;

import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse;
import reactor.core.publisher.Mono;

/** Inscription publique d'un propriétaire (agence ou freelance) auprès du Kernel. */
public interface OwnerSignupUseCase {

    /**
     * Crée le compte Yowyob (sign-up Kernel) et l'utilisateur local (rôle ORGANIZATION).
     * L'email doit ensuite être vérifié (lien reçu par email) avant la connexion.
     */
    Mono<OwnerSignupResponse> signup(OwnerSignupRequest request);
}
