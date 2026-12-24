package com.yowyob.easyrental.modules.auth.domain.port.out;

import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * Outgoing port for authenticated user lookup.
 *
 * @author Easy Rental Team
 * @since 2026-05-31
 */
public interface AuthUserPort {

    Mono<UserEntity> findByEmail(String email);

    Mono<UserEntity> findById(UUID id);

    /**
     * Enregistre le téléphone (E.164) de l'utilisateur seulement s'il n'en a pas encore.
     *
     * @return {@code true} si le numéro a été enregistré, {@code false} si un numéro existait déjà
     */
    Mono<Boolean> savePhoneIfMissing(UUID id, String phone);
}
