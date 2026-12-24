package com.yowyob.easyrental.modules.auth.infrastructure.adapter.out.persistence;

import java.util.UUID;

import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import org.springframework.data.r2dbc.repository.Modifying;
import org.springframework.data.r2dbc.repository.Query;
import org.springframework.data.r2dbc.repository.R2dbcRepository;
import reactor.core.publisher.Mono;

public interface UserRepository extends R2dbcRepository<UserEntity, UUID> {
    Mono<UserEntity> findByEmail(String email);

    Mono<UserEntity> findByKernelUserId(UUID kernelUserId);

    Mono<UserEntity> findByKernelPrincipal(String kernelPrincipal);

    @Modifying
    @Query("UPDATE users SET organization_id = null, agency_id = null, poste_id = null")
    Mono<Void> clearUserReferences();

    /** Téléphone enregistré seulement s'il est vide (première réservation du client). */
    @Modifying
    @Query("UPDATE users SET phone = :phone WHERE id = :id AND (phone IS NULL OR TRIM(phone) = '')")
    Mono<Integer> setPhoneIfMissing(UUID id, String phone);

    Mono<Long> countByRole(String role);

    Mono<Long> countByAccountType(String accountType);
}
