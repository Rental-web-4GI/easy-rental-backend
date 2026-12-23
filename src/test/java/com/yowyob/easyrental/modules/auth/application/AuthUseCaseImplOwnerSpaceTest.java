package com.yowyob.easyrental.modules.auth.application;

import com.yowyob.easyrental.config.EasyRentalProperties;
import com.yowyob.easyrental.kernel.application.KernelOrganizationBootstrapService;
import com.yowyob.easyrental.kernel.application.KernelOwnerAssignmentService;
import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.Outcome;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.PendingSpaceMfa;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.SpaceLogin;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.application.KernelUserMappingService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelTpAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.audit.domain.port.in.AuditUseCase;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.auth.dto.AuthResponse;
import com.yowyob.easyrental.modules.auth.dto.LoginRequest;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.security.JwtUtil;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Connexion du propriétaire dans son espace Yowyob (tâches 2.2 / 2.3) : seuls les services Kernel
 * sont simulés (mocks), aucun appel réseau.
 */
@ExtendWith(MockitoExtension.class)
class AuthUseCaseImplOwnerSpaceTest {

    private static final String TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";
    private static final String EMAIL = "owner@gmail.com";

    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private OrganizationRepositoryPort orgRepository;
    @Mock
    private SubscriptionPlanRepositoryPort planRepository;
    @Mock
    private SubscriptionUseCase subscriptionService;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtUtil jwtUtil;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private KernelClientProperties kernelProperties;
    @Mock
    private KernelAuthAdapter kernelAuthAdapter;
    @Mock
    private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private KernelOrganizationBootstrapService kernelOrganizationBootstrapService;
    @Mock
    private KernelUserMappingService kernelUserMappingService;
    @Mock
    private KernelSessionStore kernelSessionStore;
    @Mock
    private EasyRentalProperties easyRentalProperties;
    @Mock
    private KernelTpAdapter kernelTpAdapter;
    @Mock
    private AgencyRepositoryPort agencyRepository;
    @Mock
    private KernelOwnerAssignmentService kernelOwnerAssignmentService;
    @Mock
    private AuditUseCase auditUseCase;
    @Mock
    private KernelOwnerSpaceService kernelOwnerSpaceService;
    @Mock
    private KernelOwnerOrganizationSyncService kernelOwnerOrganizationSyncService;

    @InjectMocks
    private AuthUseCaseImpl authUseCase;

    private UserEntity owner;

    @BeforeEach
    void setUp() {
        lenient().when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        EasyRentalProperties.Client client = new EasyRentalProperties.Client();
        client.setSkipKernelAuth(false);
        lenient().when(easyRentalProperties.getClient()).thenReturn(client);
        lenient().when(auditUseCase.record(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.empty());
        lenient().when(jwtUtil.generateToken(anyString(), anyString())).thenReturn("rental-jwt");
        lenient().when(orgRepository.findByOwnerId(any())).thenReturn(Mono.empty());
        lenient().when(kernelOwnerOrganizationSyncService.syncOwnerOrganizations(any(), any(), any()))
                .thenReturn(Mono.empty());
        owner = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).role("ORGANIZATION")
                .kernelPrincipal("fleetman.k2").build();
    }

    @Test
    void proprietaire_sansMfa_jetonDEspaceEtSynchro() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(owner));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.AUTHENTICATED,
                        KernelLoginResult.authenticated("space-token", "space-refresh", "fleetman.k2", EMAIL),
                        TENANT)));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "space-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.login(new LoginRequest(EMAIL, "secret")))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()) && !Boolean.TRUE.equals(r.mfaRequired()))
                .verifyComplete();

        verify(kernelSessionStore).storeSession(EMAIL, "space-token", "space-refresh", TENANT);
        verify(kernelOwnerOrganizationSyncService).syncOwnerOrganizations(owner, "space-token", TENANT);
        verify(kernelAuthAdapter, never()).login(anyString(), anyString());
    }

    @Test
    void proprietaire_avecMfa_renvoieLeDefiSansSynchro() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(owner));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.MFA_REQUIRED,
                        KernelLoginResult.mfaRequired("mfa-1", "EMAIL"), TENANT)));

        AuthResponse response = authUseCase.login(new LoginRequest(EMAIL, "secret")).block();

        assertThat(response.mfaRequired()).isTrue();
        assertThat(response.mfaToken()).isEqualTo("mfa-1");
        assertThat(response.mfaChannel()).isEqualTo("EMAIL");
        assertThat(response.token()).isNull();
        verify(kernelOwnerOrganizationSyncService, never()).syncOwnerOrganizations(any(), any(), any());
        verify(kernelSessionStore, never()).storeSession(any(), any(), any(), any());
    }

    @Test
    void confirmMfa_espace_utiliseLeTenantMemoriseEtSynchronise() {
        PendingSpaceMfa pending = new PendingSpaceMfa(TENANT, EMAIL, Instant.now().plusSeconds(300));
        when(kernelOwnerSpaceService.pendingMfa("mfa-1")).thenReturn(Optional.of(pending));
        when(kernelOwnerSpaceService.confirmMfa("mfa-1", "123456", pending))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("space-token", "r-1", null, null)));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "space-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.confirmMfa("mfa-1", "123456"))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();

        verify(kernelSessionStore).storeSession(EMAIL, "space-token", "r-1", TENANT);
        verify(kernelOwnerOrganizationSyncService).syncOwnerOrganizations(owner, "space-token", TENANT);
        verify(kernelAuthAdapter, never()).confirmMfa(anyString(), anyString());
    }

    @Test
    void confirmMfa_horsEspace_comportementHistorique() {
        when(kernelOwnerSpaceService.pendingMfa("mfa-x")).thenReturn(Optional.empty());
        when(kernelAuthAdapter.confirmMfa("mfa-x", "123456"))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("plain-token")));
        when(kernelUserMappingService.syncFromAccessToken("plain-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.confirmMfa("mfa-x", "123456"))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();

        verify(kernelSessionStore).storeSession(EMAIL, "plain-token", null, null);
        verify(kernelOwnerOrganizationSyncService, never()).syncOwnerOrganizations(any(), any(), any());
    }

    @Test
    void sansSharedSpace_loginSimpleConserve() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(owner));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.NO_SPACE, null, null)));
        when(kernelAuthAdapter.login("fleetman.k2", "secret"))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("plain-token")));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "plain-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.login(new LoginRequest(EMAIL, "secret")))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();

        verify(kernelSessionStore).storeSession(EMAIL, "plain-token", null, null);
        verify(kernelOwnerOrganizationSyncService, never()).syncOwnerOrganizations(any(), any(), any());
    }

    @Test
    void discoverEnEchec_repliSurLeLoginSimple() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.just(owner));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.error(new ValidationException("KERNEL_DISCOVER_FAILED: HTTP 500")));
        when(kernelAuthAdapter.login("fleetman.k2", "secret"))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("plain-token")));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "plain-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.login(new LoginRequest(EMAIL, "secret")))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();
    }

    @Test
    void inconnuAvecGmail_loginPourObtenirLeUsernamePuisEspace() {
        UserEntity created = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).role("ORGANIZATION").build();
        when(userRepository.findByEmail(EMAIL)).thenReturn(Mono.empty());
        when(kernelAuthAdapter.login(EMAIL, "secret"))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("plain-token", null, "fleetman.k2", EMAIL)));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.AUTHENTICATED,
                        KernelLoginResult.authenticated("space-token", null, null, null), TENANT)));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "space-token")).thenReturn(Mono.just(created));
        when(userRepository.save(created)).thenReturn(Mono.just(created));

        StepVerifier.create(authUseCase.login(new LoginRequest(EMAIL, "secret")))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();

        assertThat(created.getKernelPrincipal()).isEqualTo("fleetman.k2");
        verify(kernelSessionStore).storeSession(EMAIL, "space-token", null, TENANT);
        verify(kernelOwnerOrganizationSyncService).syncOwnerOrganizations(created, "space-token", TENANT);
    }

    @Test
    void inconnuAvecUsername_discoverDirect() {
        when(userRepository.findByEmail("fleetman.k2")).thenReturn(Mono.empty());
        when(userRepository.findByKernelPrincipal("fleetman.k2")).thenReturn(Mono.empty());
        when(kernelOwnerSpaceService.openOwnerSpace(eq("fleetman.k2"), eq("secret"), isNull()))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.MFA_REQUIRED,
                        KernelLoginResult.mfaRequired("mfa-2", "EMAIL"), TENANT)));

        StepVerifier.create(authUseCase.login(new LoginRequest("fleetman.k2", "secret")))
                .expectNextMatches(r -> Boolean.TRUE.equals(r.mfaRequired()) && "mfa-2".equals(r.mfaToken()))
                .verifyComplete();

        verify(kernelAuthAdapter, never()).login(anyString(), anyString());
    }

    @Test
    void usernameSaisi_proprietaireLocalRetrouveParSonPrincipal() {
        when(userRepository.findByEmail("fleetman.k2")).thenReturn(Mono.empty());
        when(userRepository.findByKernelPrincipal("fleetman.k2")).thenReturn(Mono.just(owner));
        when(kernelOwnerSpaceService.openOwnerSpace("fleetman.k2", "secret", EMAIL))
                .thenReturn(Mono.just(new SpaceLogin(Outcome.AUTHENTICATED,
                        KernelLoginResult.authenticated("space-token", null, null, null), TENANT)));
        when(kernelUserMappingService.syncFromKernelLogin(EMAIL, "space-token")).thenReturn(Mono.just(owner));

        StepVerifier.create(authUseCase.login(new LoginRequest("fleetman.k2", "secret")))
                .expectNextMatches(r -> "rental-jwt".equals(r.token()))
                .verifyComplete();

        verify(kernelSessionStore).storeSession(EMAIL, "space-token", null, TENANT);
    }

    @Test
    void clientLocal_loginSimpleSansDiscover() {
        UserEntity clientUser = UserEntity.builder().id(UUID.randomUUID()).email("client@gmail.com")
                .role("CLIENT").kernelPrincipal("client.k2").build();
        when(userRepository.findByEmail("client@gmail.com")).thenReturn(Mono.just(clientUser));
        when(kernelAuthAdapter.login("client.k2", "secret"))
                .thenReturn(Mono.just(KernelLoginResult.authenticated("client-token")));
        when(kernelUserMappingService.syncFromKernelLogin("client@gmail.com", "client-token"))
                .thenReturn(Mono.just(clientUser));

        StepVerifier.create(authUseCase.login(new LoginRequest("client@gmail.com", "secret")))
                .expectNextMatches(r -> "client-token".equals(r.token()))
                .verifyComplete();

        verify(kernelOwnerSpaceService, never()).openOwnerSpace(any(), any(), any());
    }
}
