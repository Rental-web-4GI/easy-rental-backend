package com.yowyob.easyrental.kernel.domain.port.out;

import com.yowyob.easyrental.kernel.domain.KernelOwnerSessionRecord;
import reactor.core.publisher.Mono;

/**
 * Port sortant : persistance des sessions Kernel des propriétaires (refresh token chiffré), pour
 * qu'un redémarrage du backend ne les oblige pas à se reconnecter avec un nouveau code MFA.
 */
public interface KernelOwnerSessionRepositoryPort {

    /** Session persistée de cet email (clé normalisée), vide si aucune ou illisible. */
    Mono<KernelOwnerSessionRecord> find(String email);

    /** Insère ou remplace la session de cet email. */
    Mono<Void> save(KernelOwnerSessionRecord session);

    Mono<Void> delete(String email);
}
