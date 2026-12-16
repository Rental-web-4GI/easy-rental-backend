package com.yowyob.easyrental.kernel.infrastructure.persistence;

import com.yowyob.easyrental.kernel.domain.KernelAppSessionEntity;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

import java.time.Instant;

@Repository
public interface KernelAppSessionRepository extends R2dbcRepository<KernelAppSessionEntity, String> {

    @Modifying
    @Query("""
            INSERT INTO kernel_app_session
                (id, refresh_token, refresh_expires_at, access_token, access_expires_at, context_id, updated_at)
            VALUES
                (:id, :refreshToken, :refreshExpiresAt, :accessToken, :accessExpiresAt, :contextId, :updatedAt)
            ON CONFLICT (id) DO UPDATE SET
                refresh_token = EXCLUDED.refresh_token,
                refresh_expires_at = EXCLUDED.refresh_expires_at,
                access_token = EXCLUDED.access_token,
                access_expires_at = EXCLUDED.access_expires_at,
                context_id = EXCLUDED.context_id,
                updated_at = EXCLUDED.updated_at
            """)
    Mono<Void> upsert(String id, String refreshToken, Instant refreshExpiresAt,
                      String accessToken, Instant accessExpiresAt, String contextId, Instant updatedAt);
}
