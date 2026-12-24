package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Jetons Kernel du propriétaire, gardés côté serveur ({@link KernelSessionStore}).
 *
 * <ul>
 *   <li><b>Système</b> (tenant Rental) : téléphone, profil business actor, MFA, création d'espace.
 *       Emplacement dédié du store, sinon la session principale si elle n'est pas un jeton d'espace,
 *       sinon renouvellement par le refresh token système.</li>
 *   <li><b>Espace</b> (contexte SHARED_SPACE) : création et lecture des organisations. C'est la
 *       session principale quand elle porte un tenant.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OwnerKernelSessions {

    private final KernelSessionStore sessionStore;
    private final OwnerOnboardingKernelPort kernelPort;

    /** Jeton de l'espace système, renouvelé si besoin ; vide si aucun n'est disponible. */
    public Mono<Optional<Session>> system(String email) {
        Optional<String> dedicated = sessionStore.resolveSystemToken(email);
        if (dedicated.isPresent()) {
            return Mono.just(Optional.of(Session.system(dedicated.get())));
        }
        // Session principale sur le tenant Rental : c'est elle qu'on renouvelle (même session Kernel
        // que le jeton système ; le store recopie le nouveau refresh token dans l'emplacement système).
        return sessionStore.freshSession(email)
                .filter(main -> main.tenantId() == null)
                .map(main -> Optional.of(Session.system(main.accessToken())))
                .onErrorResume(ex -> {
                    log.info("[owner-onboarding] session principale inutilisable : {}", ex.getClass().getSimpleName());
                    return Mono.empty();
                })
                .switchIfEmpty(Mono.defer(() -> refreshSystem(email)));
    }

    private Mono<Optional<Session>> refreshSystem(String email) {
        Optional<String> refresh = sessionStore.resolveSystemRefreshToken(email);
        if (refresh.isEmpty()) {
            return Mono.just(Optional.empty());
        }
        return kernelPort.refreshSystemSession(refresh.get())
                .map(session -> {
                    sessionStore.storeSystemSession(email, session.accessToken(), session.refreshToken());
                    return Optional.of(session);
                })
                .onErrorResume(ex -> {
                    log.info("[owner-onboarding] renouvellement du jeton système impossible : {}",
                            ex.getClass().getSimpleName());
                    return Mono.just(Optional.empty());
                });
    }

    /**
     * Jeton d'espace (session principale avec tenant), s'il existe. Lecture sans renouvellement :
     * le filtre {@code KernelContextWebFilter} a déjà renouvelé la session au début de la requête.
     */
    public Optional<Session> space(String email) {
        Optional<String> tenant = sessionStore.resolveTenantId(email);
        if (tenant.isEmpty()) {
            return Optional.empty();
        }
        return sessionStore.resolve(email)
                .map(token -> new Session(token, sessionStore.resolveRefreshToken(email).orElse(null), tenant.get()));
    }

    /** Jeton système, ou à défaut jeton d'espace (opérations au niveau du compte, comme le MFA). */
    public Mono<Optional<Session>> accountLevel(String email) {
        return system(email).map(system -> system.isPresent() ? system : space(email));
    }

    /**
     * Fait du jeton d'espace la session principale. Le jeton système en cours est d'abord mis de
     * côté : l'inscription en a encore besoin (MFA, profil).
     */
    public void rememberSpace(String email, Session space) {
        if (sessionStore.resolveTenantId(email).isEmpty() && sessionStore.resolveSystemToken(email).isEmpty()) {
            sessionStore.resolve(email).ifPresent(main -> sessionStore.storeSystemSession(
                    email, main, sessionStore.resolveRefreshToken(email).orElse(null)));
        }
        sessionStore.storeSession(email, space.accessToken(), space.refreshToken(), space.tenantId());
    }
}
