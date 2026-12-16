package com.yowyob.easyrental.kernel.infrastructure.persistence;

import com.yowyob.easyrental.kernel.domain.KernelAppSessionEntity;
import com.yowyob.easyrental.kernel.domain.port.out.KernelAppSessionRepositoryPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Instant;

@Component
@RequiredArgsConstructor
public class KernelAppSessionRepositoryAdapter implements KernelAppSessionRepositoryPort {

    private final KernelAppSessionRepository repository;

    @Override
    public Mono<KernelAppSessionEntity> findById(String id) {
        return repository.findById(id);
    }

    @Override
    public Mono<Void> upsert(KernelAppSessionEntity session) {
        Instant updatedAt = session.getUpdatedAt() != null ? session.getUpdatedAt() : Instant.now();
        return repository.upsert(
                session.getId(),
                session.getRefreshToken(),
                session.getRefreshExpiresAt(),
                session.getAccessToken(),
                session.getAccessExpiresAt(),
                session.getContextId(),
                updatedAt);
    }

    @Override
    public Mono<Void> deleteById(String id) {
        return repository.deleteById(id);
    }
}
