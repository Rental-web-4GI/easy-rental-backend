package com.yowyob.easyrental.kernel.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

import java.time.Instant;

/**
 * Session applicative Kernel persistée (table {@code kernel_app_session}, migration 40).
 *
 * <p>Une seule ligne logique, de clé {@link #PLATFORM_ADMIN_ID}. L'écriture passe par un
 * upsert ({@code INSERT ... ON CONFLICT}) : pas besoin de {@code Persistable}.</p>
 *
 * <p>Les jetons sont exclus de {@code toString()} pour ne jamais finir dans un log.</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("kernel_app_session")
public class KernelAppSessionEntity {

    /** Clé fixe de l'unique session applicative (compte platform-admin). */
    public static final String PLATFORM_ADMIN_ID = "platform-admin";

    @Id
    private String id;

    @ToString.Exclude
    private String refreshToken;

    private Instant refreshExpiresAt;

    @ToString.Exclude
    private String accessToken;

    private Instant accessExpiresAt;

    private String contextId;

    private Instant updatedAt;
}
