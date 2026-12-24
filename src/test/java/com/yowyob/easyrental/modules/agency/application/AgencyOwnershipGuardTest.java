package com.yowyob.easyrental.modules.agency.application;

import com.yowyob.easyrental.kernel.application.KernelAgencyPushService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.agency.dto.AgencyRequestDTO;
import com.yowyob.easyrental.modules.agency.mapper.AgencyMapper;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Un compte « organisation » ne gère que les agences de sa propre organisation. */
@ExtendWith(MockitoExtension.class)
class AgencyOwnershipGuardTest {

    @Mock
    private AgencyRepositoryPort agencyRepository;
    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private SubscriptionPlanRepositoryPort planRepository;
    @Mock
    private AgencyMapper agencyMapper;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private KernelClientProperties kernelProperties;
    @Mock
    private com.yowyob.easyrental.modules.rating.domain.port.in.RatingUseCase ratingUseCase;
    @Mock
    private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private KernelAgencyPushService kernelAgencyPushService;
    @Mock
    private UserRepositoryPort userRepository;

    @org.mockito.InjectMocks
    private AgencyUseCaseImpl service;
    private final UUID orgId = UUID.randomUUID();
    private final UUID agencyId = UUID.randomUUID();
    private final UserEntity intruder = UserEntity.builder().id(UUID.randomUUID()).email("autre@demo.cm").build();

    @BeforeEach
    void setUp() {
        OrganizationEntity org = OrganizationEntity.builder().id(orgId).ownerId(UUID.randomUUID()).build();
        when(userRepository.findByEmail("autre@demo.cm")).thenReturn(Mono.just(intruder));
        when(organizationRepository.findById(orgId)).thenReturn(Mono.just(org));
    }

    private static <T> Mono<T> asOrganizationOwner(Mono<T> call) {
        var auth = new UsernamePasswordAuthenticationToken("autre@demo.cm", null,
                List.of(new SimpleGrantedAuthority("ROLE_ORGANIZATION")));
        return call.contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth));
    }

    private static boolean isForbidden(Throwable ex) {
        return ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.FORBIDDEN;
    }

    @Test
    void creerUneAgenceDansLOrganisationDUnAutre_403() {
        AgencyRequestDTO request = org.mockito.Mockito.mock(AgencyRequestDTO.class);
        StepVerifier.create(asOrganizationOwner(service.createAgency(orgId, request)))
                .expectErrorMatches(AgencyOwnershipGuardTest::isForbidden)
                .verify();
        verify(agencyRepository, never()).save(any());
    }

    @Test
    void supprimerLAgenceDUnAutre_403() {
        when(agencyRepository.findById(agencyId))
                .thenReturn(Mono.just(AgencyEntity.builder().id(agencyId).organizationId(orgId).build()));
        StepVerifier.create(asOrganizationOwner(service.deleteAgency(agencyId)))
                .expectErrorMatches(AgencyOwnershipGuardTest::isForbidden)
                .verify();
        verify(agencyRepository, never()).deleteById(any(UUID.class));
        assertThat(intruder.getId()).isNotNull();
    }
}
