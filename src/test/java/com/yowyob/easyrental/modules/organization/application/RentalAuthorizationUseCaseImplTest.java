package com.yowyob.easyrental.modules.organization.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelApplicationGrantAdapter;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelApplicationGrantAdapter.ApplicationGrant;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationDTO;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class RentalAuthorizationUseCaseImplTest {

    private static final String EMAIL = "owner@test.com";

    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private KernelApplicationGrantAdapter grantAdapter;

    private KernelClientProperties properties;
    private RentalAuthorizationUseCaseImpl useCase;
    private UserEntity owner;
    private OrganizationEntity org;
    private final UUID kernelOrgId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        useCase = new RentalAuthorizationUseCaseImpl(organizationRepository, userRepository, grantAdapter, properties);
        owner = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).role("ORGANIZATION").build();
        org = OrganizationEntity.builder().id(UUID.randomUUID()).ownerId(owner.getId())
                .kernelOrganizationId(kernelOrgId).build();
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(owner));
    }

    // ---------------------------------------------------------------- GET

    @Test
    void get_jamaisAutorise_etAbsentDuKernel_notGranted() {
        givenOrg();
        when(grantAdapter.mine()).thenReturn(Flux.empty());

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .assertNext(dto -> {
                    assertThat(dto.status()).isEqualTo("NOT_GRANTED");
                    assertThat(dto.grantedAt()).isNull();
                    assertThat(dto.permissions()).isEmpty();
                    assertThat(dto.requiredPermissions()).containsExactlyElementsOf(
                            RentalAuthorizationUseCaseImpl.DEFAULT_PERMISSIONS);
                    assertThat(dto.kernelLinked()).isTrue();
                })
                .verifyComplete();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void get_autoriseLocalement_maisAbsentDuKernel_passeRevoked() {
        org.setKernelAppGrantStatus("GRANTED");
        org.setKernelAppGrantedAt(LocalDateTime.now().minusDays(1));
        org.setKernelAppGrantPermissions("resources:write");
        givenOrg();
        givenSave();
        when(grantAdapter.mine()).thenReturn(Flux.just(new ApplicationGrant(UUID.randomUUID(), "t", List.of())));

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .assertNext(dto -> assertThat(dto.status()).isEqualTo("REVOKED"))
                .verifyComplete();
        verify(organizationRepository).save(org);
    }

    @Test
    void get_presentDansLeKernel_passeGranted_avecLesPermissionsDuKernel() {
        givenOrg();
        givenSave();
        when(grantAdapter.mine()).thenReturn(Flux.just(
                new ApplicationGrant(kernelOrgId, "t", List.of("resources:write", "third-parties:read"))));

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .assertNext(dto -> {
                    assertThat(dto.status()).isEqualTo("GRANTED");
                    assertThat(dto.grantedAt()).isNotNull();
                    assertThat(dto.permissions()).containsExactly("resources:write", "third-parties:read");
                })
                .verifyComplete();
    }

    @Test
    void get_kernelInjoignable_renvoieLEtatLocal() {
        org.setKernelAppGrantStatus("GRANTED");
        org.setKernelAppGrantPermissions("resources:write,organizations:read");
        givenOrg();
        when(grantAdapter.mine()).thenReturn(Flux.error(new ValidationException("KERNEL_UNAVAILABLE: injoignable")));

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .assertNext(dto -> {
                    assertThat(dto.status()).isEqualTo("GRANTED");
                    assertThat(dto.permissions()).containsExactly("resources:write", "organizations:read");
                })
                .verifyComplete();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void get_sansEntrepriseKernel_pasDAppelKernel() {
        org.setKernelOrganizationId(null);
        givenOrg();

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .assertNext(dto -> assertThat(dto.kernelLinked()).isFalse())
                .verifyComplete();
        verifyNoInteractions(grantAdapter);
    }

    @Test
    void get_autreProprietaire_403() {
        org.setOwnerId(UUID.randomUUID());
        givenOrg();

        StepVerifier.create(asOwner(useCase.getAuthorization(org.getId()), null))
                .expectErrorSatisfies(ex -> assertStatus(ex, HttpStatus.FORBIDDEN))
                .verify();
        verifyNoInteractions(grantAdapter);
    }

    // ---------------------------------------------------------------- PUT

    @Test
    void grant_permissionsParDefaut_avecLaSessionDuProprietaire() {
        givenOrg();
        givenSave();
        when(grantAdapter.grant(eq(kernelOrgId), any(), any()))
                .thenReturn(Mono.just(new ObjectMapper().createObjectNode()));

        StepVerifier.create(asOwner(useCase.grant(org.getId(), null), ownerKernelContext()))
                .assertNext(dto -> {
                    assertThat(dto.status()).isEqualTo("GRANTED");
                    assertThat(dto.grantedAt()).isNotNull();
                    assertThat(dto.permissions()).containsExactlyElementsOf(
                            RentalAuthorizationUseCaseImpl.DEFAULT_PERMISSIONS);
                })
                .verifyComplete();

        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(grantAdapter).grant(eq(kernelOrgId), eq(RentalAuthorizationUseCaseImpl.DEFAULT_PERMISSIONS),
                ctx.capture());
        assertThat(ctx.getValue().bearerToken()).contains("owner-token");
        assertThat(ctx.getValue().tenantId()).contains("tenant-espace");
        assertThat(ctx.getValue().userSession()).isTrue();
        assertThat(org.getKernelAppGrantPermissions()).isEqualTo(String.join(",",
                RentalAuthorizationUseCaseImpl.DEFAULT_PERMISSIONS));
    }

    @Test
    void grant_permissionsChoisies_nettoyees() {
        givenOrg();
        givenSave();
        when(grantAdapter.grant(eq(kernelOrgId), any(), any())).thenReturn(Mono.empty());

        StepVerifier.create(asOwner(useCase.grant(org.getId(),
                        List.of(" resources:write ", "resources:write", "", "third-parties:read")),
                        ownerKernelContext()))
                .assertNext(dto -> assertThat(dto.permissions())
                        .containsExactly("resources:write", "third-parties:read"))
                .verifyComplete();
    }

    @Test
    void grant_permissionManquante_403AvecLeMessageDuKernel() {
        givenOrg();
        String kernelMessage = "ACCESS_DENIED: Vous ne pouvez pas accorder third-parties:write";
        when(grantAdapter.grant(eq(kernelOrgId), any(), any()))
                .thenReturn(Mono.error(new ValidationException(kernelMessage)));

        StepVerifier.create(asOwner(useCase.grant(org.getId(), null), ownerKernelContext()))
                .expectErrorSatisfies(ex -> {
                    assertStatus(ex, HttpStatus.FORBIDDEN);
                    assertThat(ex).hasMessage(kernelMessage);
                })
                .verify();
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void grant_autreErreurKernel_400MessageConserve() {
        givenOrg();
        when(grantAdapter.grant(eq(kernelOrgId), any(), any()))
                .thenReturn(Mono.error(new ValidationException("VALIDATION_ERROR: permission inconnue")));

        StepVerifier.create(asOwner(useCase.grant(org.getId(), null), ownerKernelContext()))
                .expectErrorSatisfies(ex -> assertThat(ex).hasMessage("VALIDATION_ERROR: permission inconnue"))
                .verify();
    }

    @Test
    void grant_sansEntrepriseKernel_409() {
        org.setKernelOrganizationId(null);
        givenOrg();

        StepVerifier.create(asOwner(useCase.grant(org.getId(), null), ownerKernelContext()))
                .expectErrorSatisfies(ex -> assertStatus(ex, HttpStatus.CONFLICT))
                .verify();
        verifyNoInteractions(grantAdapter);
    }

    @Test
    void grant_sansSessionKernel_401() {
        givenOrg();

        StepVerifier.create(asOwner(useCase.grant(org.getId(), null), KernelRequestContext.empty()))
                .expectError(KernelSessionExpiredException.class)
                .verify();
        verifyNoInteractions(grantAdapter);
    }

    // ---------------------------------------------------------------- DELETE

    @Test
    void revoke_passeRevoked() {
        org.setKernelAppGrantStatus("GRANTED");
        org.setKernelAppGrantPermissions("resources:write");
        givenOrg();
        givenSave();
        when(grantAdapter.revoke(eq(kernelOrgId), any())).thenReturn(Mono.empty());

        StepVerifier.create(asOwner(useCase.revoke(org.getId()), ownerKernelContext()))
                .assertNext(dto -> {
                    assertThat(dto.status()).isEqualTo("REVOKED");
                    assertThat(dto.permissions()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void revoke_dejaAbsenteDuKernel_passeRevoked() {
        givenOrg();
        givenSave();
        when(grantAdapter.revoke(eq(kernelOrgId), any()))
                .thenReturn(Mono.error(new ValidationException("HTTP_404: Not Found")));

        StepVerifier.create(asOwner(useCase.revoke(org.getId()), ownerKernelContext()))
                .assertNext(dto -> assertThat(dto.status()).isEqualTo("REVOKED"))
                .verifyComplete();
    }

    // ---------------------------------------------------------------- helpers

    private void givenOrg() {
        when(organizationRepository.findById(org.getId())).thenReturn(Mono.just(org));
    }

    private void givenSave() {
        when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
    }

    private static KernelRequestContext ownerKernelContext() {
        return KernelRequestContext.builder().bearerToken(Optional.of("owner-token"))
                .tenantId(Optional.of("tenant-espace")).userSession(true).build();
    }

    private static Mono<RentalAuthorizationDTO> asOwner(Mono<RentalAuthorizationDTO> mono,
                                                        KernelRequestContext kernelContext) {
        Mono<RentalAuthorizationDTO> withAuth = mono.contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                new UsernamePasswordAuthenticationToken(EMAIL, null)));
        return kernelContext == null ? withAuth
                : withAuth.contextWrite(ctx -> KernelContextHolder.withContext(ctx, kernelContext));
    }

    private static void assertStatus(Throwable ex, HttpStatus status) {
        assertThat(ex).isInstanceOf(HttpStatusException.class);
        assertThat(((HttpStatusException) ex).getStatus()).isEqualTo(status);
    }
}
