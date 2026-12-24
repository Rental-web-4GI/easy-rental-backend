package com.yowyob.easyrental.kernel.infrastructure.persistence;

import com.yowyob.easyrental.kernel.domain.KernelOwnerSessionRecord;
import com.yowyob.easyrental.kernel.domain.port.out.KernelOwnerSessionRepositoryPort;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Table {@code kernel_owner_session} : refresh token Kernel des propriétaires, chiffré par
 * {@link KernelTokenCipher}. Une ligne illisible (clé changée, donnée altérée) est effacée. Aucun
 * jeton, chiffré ou non, n'est journalisé.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KernelOwnerSessionRepositoryAdapter implements KernelOwnerSessionRepositoryPort {

    private final DatabaseClient databaseClient;
    private final KernelTokenCipher cipher;

    @Override
    public Mono<KernelOwnerSessionRecord> find(String email) {
        return databaseClient.sql("""
                        SELECT refresh_token_enc, tenant_id, refresh_expires_at
                        FROM kernel_owner_session WHERE email = :email
                        """)
                .bind("email", email)
                .map((row, meta) -> new StoredRow(
                        row.get("refresh_token_enc", String.class),
                        row.get("tenant_id", String.class),
                        row.get("refresh_expires_at", OffsetDateTime.class)))
                .one()
                .flatMap(stored -> {
                    try {
                        return Mono.just(new KernelOwnerSessionRecord(email,
                                cipher.decrypt(stored.refreshTokenEnc(), email), stored.tenantId(),
                                stored.refreshExpiresAt() != null ? stored.refreshExpiresAt().toInstant() : null));
                    } catch (IllegalArgumentException ex) {
                        log.warn("[kernel-session] session persistée illisible (clé changée ?) : effacée");
                        return delete(email).then(Mono.empty());
                    }
                });
    }

    @Override
    public Mono<Void> save(KernelOwnerSessionRecord session) {
        DatabaseClient.GenericExecuteSpec spec = databaseClient.sql("""
                        INSERT INTO kernel_owner_session
                            (email, refresh_token_enc, tenant_id, refresh_expires_at, updated_at)
                        VALUES (:email, :refresh, :tenant, :refreshExpiresAt, :updatedAt)
                        ON CONFLICT (email) DO UPDATE SET
                            refresh_token_enc = EXCLUDED.refresh_token_enc,
                            tenant_id = EXCLUDED.tenant_id,
                            refresh_expires_at = EXCLUDED.refresh_expires_at,
                            updated_at = EXCLUDED.updated_at
                        """)
                .bind("email", session.email())
                .bind("refresh", cipher.encrypt(session.refreshToken(), session.email()))
                .bind("refreshExpiresAt", toOffset(session.refreshExpiresAt()))
                .bind("updatedAt", toOffset(Instant.now()));
        spec = session.tenantId() != null
                ? spec.bind("tenant", session.tenantId())
                : spec.bindNull("tenant", String.class);
        return spec.then();
    }

    @Override
    public Mono<Void> delete(String email) {
        return databaseClient.sql("DELETE FROM kernel_owner_session WHERE email = :email")
                .bind("email", email)
                .then();
    }

    private static OffsetDateTime toOffset(Instant instant) {
        return (instant != null ? instant : Instant.now()).atOffset(ZoneOffset.UTC);
    }

    private record StoredRow(String refreshTokenEnc, String tenantId, OffsetDateTime refreshExpiresAt) {
        @Override
        public String toString() {
            return "StoredRow[tenantId=" + tenantId + "]";
        }
    }
}
