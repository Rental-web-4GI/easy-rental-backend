package com.yowyob.easyrental.kernel.domain.port.out;

import com.yowyob.easyrental.kernel.domain.KernelAppSessionEntity;
import reactor.core.publisher.Mono;

/**
 * Port sortant : persistance de la session applicative Kernel (compte de service).
 */
public interface KernelAppSessionRepositoryPort {

    Mono<KernelAppSessionEntity> findById(String id);

    /** Insère ou remplace la ligne de même id. */
    Mono<Void> upsert(KernelAppSessionEntity session);

    Mono<Void> deleteById(String id);
}
