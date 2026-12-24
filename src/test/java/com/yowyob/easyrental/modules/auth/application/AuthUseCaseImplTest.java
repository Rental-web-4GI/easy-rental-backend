package com.yowyob.easyrental.modules.auth.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.yowyob.easyrental.config.EasyRentalProperties;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.audit.domain.port.in.AuditUseCase;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.dto.AuthResponse;
import com.yowyob.easyrental.modules.auth.dto.LoginRequest;
import com.yowyob.easyrental.modules.auth.dto.RegisterRequest;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.organization.dto.OrgRegisterRequest;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.modules.subscription.domain.SubscriptionPlanEntity;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import java.util.List;

@ExtendWith(MockitoExtension.class)
class AuthUseCaseImplTest {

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
    private com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter kernelAuthAdapter;
    @Mock
    private com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private com.yowyob.easyrental.kernel.application.KernelUserMappingService kernelUserMappingService;
    @Mock
    private KernelSessionStore kernelSessionStore;
    @Mock
    private com.yowyob.easyrental.kernel.application.KernelOrganizationBootstrapService kernelOrganizationBootstrapService;
    @Mock
    private EasyRentalProperties easyRentalProperties;
    @Mock
    private com.yowyob.easyrental.kernel.infrastructure.adapter.KernelTpAdapter kernelTpAdapter;
    @Mock
    private AuditUseCase auditUseCase;
    @Mock
    private com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerSignupUseCase ownerSignupUseCase;

    @InjectMocks
    private AuthUseCaseImpl authUseCase;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(kernelProperties.isIntegrationEnabled()).thenReturn(false);
        EasyRentalProperties.Client client = new EasyRentalProperties.Client();
        client.setSkipKernelAuth(true);
        org.mockito.Mockito.lenient().when(easyRentalProperties.getClient()).thenReturn(client);
        org.mockito.Mockito.lenient()
                .when(auditUseCase.record(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Mono.empty());
    }

    @Test
    void shouldReturnMfaRequiredWhenKernelLoginRequiresMfa() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        EasyRentalProperties.Client clientProps = new EasyRentalProperties.Client();
        clientProps.setSkipKernelAuth(false);
        when(easyRentalProperties.getClient()).thenReturn(clientProps);
        LoginRequest request = new LoginRequest("admin@test.com", "password");
        when(userRepository.findByEmail("admin@test.com")).thenReturn(Mono.empty());
        when(kernelAuthAdapter.login("admin@test.com", "password"))
                .thenReturn(Mono.just(com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult
                        .mfaRequired("mfa-token", "EMAIL")));

        StepVerifier.create(authUseCase.login(request))
                .expectNextMatches(r -> Boolean.TRUE.equals(r.mfaRequired())
                        && "mfa-token".equals(r.mfaToken()))
                .verifyComplete();
    }

    @Test
    void shouldLoginWhenCredentialsAreValid() {
        LoginRequest request = new LoginRequest("user@test.com", "password");
        UserEntity user = UserEntity.builder().id(UUID.randomUUID())
                .email("user@test.com").password("hash").role("CLIENT").build();
        when(userRepository.findByEmail("user@test.com")).thenReturn(Mono.just(user));
        when(passwordEncoder.matches("password", "hash")).thenReturn(true);
        when(jwtUtil.generateToken(any(), any())).thenReturn("token");

        StepVerifier.create(authUseCase.login(request))
                .expectNextMatches(r -> r.token().equals("token"))
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenLoginFails() {
        LoginRequest request = new LoginRequest("user@test.com", "wrong");
        UserEntity user = UserEntity.builder().id(UUID.randomUUID())
                .email("user@test.com").password("hash").role("CLIENT").build();
        when(userRepository.findByEmail("user@test.com")).thenReturn(Mono.just(user));
        when(passwordEncoder.matches("wrong", "hash")).thenReturn(false);

        StepVerifier.create(authUseCase.login(request))
                .expectErrorMatches(e -> e.getMessage().equals("Bad credentials"))
                .verify();
    }

    @Test
    void shouldGetCurrentUserFromSecurityContext() {
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email("user@test.com").build();
        when(userRepository.findByEmail("user@test.com")).thenReturn(Mono.just(user));
        var auth = new UsernamePasswordAuthenticationToken("user@test.com", null);

        StepVerifier.create(authUseCase.getCurrentUser()
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(auth)))
                .expectNext(user)
                .verifyComplete();
    }

    @Test
    void shouldRefreshTokenWhenValid() {
        UserEntity user = UserEntity.builder().id(UUID.randomUUID())
                .email("user@test.com").role("CLIENT").build();
        when(jwtUtil.validateToken("old-token")).thenReturn(true);
        when(jwtUtil.getUsernameFromToken("old-token")).thenReturn("user@test.com");
        when(userRepository.findByEmail("user@test.com")).thenReturn(Mono.just(user));
        when(jwtUtil.generateToken(anyString(), any())).thenReturn("new-token");

        StepVerifier.create(authUseCase.refreshToken("Bearer old-token"))
                .expectNextMatches(r -> r.token().equals("new-token"))
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenRefreshTokenInvalid() {
        when(jwtUtil.validateToken("bad")).thenReturn(false);

        StepVerifier.create(authUseCase.refreshToken("bad"))
                .expectErrorMatches(e -> e instanceof ValidationException
                        && e.getMessage().contains("SESSION_EXPIRED"))
                .verify();
    }

    @Test
    void shouldRegisterClient() {
        RegisterRequest request = new RegisterRequest("John", "Doe", "new@test.com", "pass");
        when(userRepository.findByEmail("new@test.com")).thenReturn(Mono.empty());
        when(passwordEncoder.encode("pass")).thenReturn("encoded");
        UserEntity saved = UserEntity.builder().id(UUID.randomUUID()).email("new@test.com").role("CLIENT").build();
        when(userRepository.save(any())).thenReturn(Mono.just(saved));

        StepVerifier.create(authUseCase.registerClient(request))
                .expectNextMatches(r -> r.user().getEmail().equals("new@test.com")
                        && !r.emailVerificationRequired())
                .verifyComplete();
    }

    @Test
    void shouldReturnErrorWhenRegisterClientEmailExists() {
        RegisterRequest request = new RegisterRequest("John", "Doe", "exists@test.com", "pass");
        when(userRepository.findByEmail("exists@test.com"))
                .thenReturn(Mono.just(UserEntity.builder().id(UUID.randomUUID()).email("exists@test.com").build()));

        StepVerifier.create(authUseCase.registerClient(request))
                .expectError(ValidationException.class)
                .verify();
    }

    @Test
    void shouldRegisterClientWithKernelEmailVerificationRequired() {
        RegisterRequest request = new RegisterRequest("John", "Doe", "kernel-client@test.com", "pass");
        ObjectNode signUpData = new ObjectMapper().createObjectNode();
        signUpData.put("status", "EMAIL_VERIFICATION_REQUIRED");
        signUpData.put("id", UUID.randomUUID().toString());
        UserEntity saved = UserEntity.builder()
                .id(UUID.randomUUID())
                .email("kernel-client@test.com")
                .role("CLIENT")
                .build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        EasyRentalProperties.Client clientProps = new EasyRentalProperties.Client();
        clientProps.setSkipKernelAuth(false);
        when(easyRentalProperties.getClient()).thenReturn(clientProps);
        when(userRepository.findByEmail("kernel-client@test.com")).thenReturn(Mono.empty());
        when(kernelAuthAdapter.signUp(anyMap())).thenReturn(Mono.just(signUpData));
        when(userRepository.save(any())).thenReturn(Mono.just(saved));

        StepVerifier.create(authUseCase.registerClient(request))
                .expectNextMatches(r -> r.emailVerificationRequired()
                        && r.user().getEmail().equals("kernel-client@test.com"))
                .verifyComplete();
    }

    @Test
    void shouldRegisterOrganization() {
        OrgRegisterRequest request = new OrgRegisterRequest("Jane", "Doe", "org@test.com", "pass", "My Org");
        UUID planId = UUID.randomUUID();
        SubscriptionPlanEntity freePlan = SubscriptionPlanEntity.builder()
                .id(planId).name("FREE").maxAgencies(5).maxUsers(10).price(BigDecimal.ZERO).build();

        when(userRepository.findByEmail("org@test.com")).thenReturn(Mono.empty());
        when(planRepository.findByName("FREE")).thenReturn(Mono.just(freePlan));
        when(passwordEncoder.encode("pass")).thenReturn("encoded");
        when(userRepository.save(any())).thenAnswer(inv -> {
            UserEntity u = inv.getArgument(0);
            return Mono.just(u);
        });
        when(orgRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        when(subscriptionService.createHistoryRecord(any(), anyString(), any())).thenReturn(Mono.empty());

        StepVerifier.create(authUseCase.registerOrganization(request))
                .expectNextMatches(org -> org.getName().equals("My Org"))
                .verifyComplete();
    }

    @Test
    void registerOrganization_modeKernel_delegueALInscriptionProprietaire() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(ownerSignupUseCase.signup(any())).thenReturn(Mono.just(
                new com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse(
                        "jane.doe", "jane.doe@yowyob.com", "EMAIL_VERIFICATION_REQUIRED")));

        StepVerifier.create(authUseCase.registerOrganization(
                        new OrgRegisterRequest("Jane", "Doe", "org@test.com", "Secret#2026x", "My Org")))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().startsWith("EMAIL_NOT_VERIFIED")
                        && ex.getMessage().contains("jane.doe"))
                .verify();

        org.mockito.Mockito.verify(ownerSignupUseCase).signup(org.mockito.ArgumentMatchers.argThat(
                r -> "ORGANIZATION".equals(r.kind()) && "org@test.com".equals(r.email())));
        org.mockito.Mockito.verify(orgRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void registerFreelance_modeKernel_delegueAvecLeTypeFreelance() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(ownerSignupUseCase.signup(any())).thenReturn(Mono.just(
                new com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse(
                        "jane.doe", null, "EMAIL_VERIFICATION_REQUIRED")));

        StepVerifier.create(authUseCase.registerFreelance(new com.yowyob.easyrental.modules.auth.dto
                        .RegisterFreelanceRequest("Jane", "Doe", "fr@test.com", "+237690000000", "Douala",
                        "Secret#2026x", null)))
                .expectErrorMatches(ex -> ex.getMessage().startsWith("EMAIL_NOT_VERIFIED"))
                .verify();

        org.mockito.Mockito.verify(ownerSignupUseCase).signup(org.mockito.ArgumentMatchers.argThat(
                r -> "FREELANCE".equals(r.kind()) && "fr@test.com".equals(r.email())));
        org.mockito.Mockito.verify(orgRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void refreshToken_proprietaire_sessionKernelRenouvelee_nouveauJwt() {
        String email = "owner@test.com";
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email(email).role("ORGANIZATION").build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(jwtUtil.validateToken(anyString())).thenReturn(true);
        when(jwtUtil.getUsernameFromToken(anyString())).thenReturn(email);
        when(jwtUtil.generateToken(anyString(), any())).thenReturn("new-local-token");
        when(userRepository.findByEmail(email)).thenReturn(Mono.just(user));
        // Le store renouvelle lui-même le jeton Kernel expiré.
        when(kernelSessionStore.freshSession(email)).thenReturn(Mono.just(
                new KernelSessionStore.OwnerSession("new-kernel-token", "new-refresh", "tenant-1")));

        AuthResponse response = authUseCase.refreshToken("Bearer some-valid-local-token").block();

        assertNotNull(response);
        org.junit.jupiter.api.Assertions.assertEquals("new-local-token", response.token());
        verify(kernelSessionStore).freshSession(email);
    }

    @Test
    void refreshToken_proprietaire_sessionKernelExpiree_401() {
        String email = "owner@test.com";
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email(email).role("ORGANIZATION").build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(jwtUtil.validateToken(anyString())).thenReturn(true);
        when(jwtUtil.getUsernameFromToken(anyString())).thenReturn(email);
        when(userRepository.findByEmail(email)).thenReturn(Mono.just(user));
        when(kernelSessionStore.freshSession(email)).thenReturn(Mono.error(new KernelSessionExpiredException()));

        StepVerifier.create(authUseCase.refreshToken("Bearer some-valid-local-token"))
                .expectErrorMatches(ex -> ex instanceof KernelSessionExpiredException e
                        && e.getStatus() == org.springframework.http.HttpStatus.UNAUTHORIZED)
                .verify();
    }

    @Test
    void refreshToken_proprietaire_sansSessionKernel_401() {
        String email = "owner@test.com";
        UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email(email).role("ORGANIZATION").build();

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(jwtUtil.validateToken(anyString())).thenReturn(true);
        when(jwtUtil.getUsernameFromToken(anyString())).thenReturn(email);
        when(userRepository.findByEmail(email)).thenReturn(Mono.just(user));
        when(kernelSessionStore.freshSession(email)).thenReturn(Mono.empty());

        StepVerifier.create(authUseCase.refreshToken("Bearer some-valid-local-token"))
                .expectError(KernelSessionExpiredException.class)
                .verify();
    }

    @Test
    void refreshToken_whenLocalTokenInvalid_throwsValidationException() {
        when(jwtUtil.validateToken("invalid.token.here")).thenReturn(false);

        // Act & Assert
        StepVerifier.create(authUseCase.refreshToken("Bearer invalid.token.here"))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().contains("SESSION_EXPIRED"))
                .verify();
    }

    @Test
    void requestEmailVerification_whenKernelEnabled_callsKernelAdapter() {
        String email = "client@test.com";
        String kernelToken = "kernel-access-token";

        when(kernelProperties.isIntegrationEnabled()).thenReturn(true);
        when(kernelSessionStore.freshSession(email)).thenReturn(Mono.just(
                new KernelSessionStore.OwnerSession(kernelToken, null, null)));
        when(kernelAuthAdapter.requestEmailVerification(any(KernelRequestContext.class)))
                .thenReturn(Mono.just(org.mockito.Mockito.mock(com.fasterxml.jackson.databind.JsonNode.class)));

        StepVerifier.create(
                authUseCase.requestEmailVerification()
                        .contextWrite(ReactiveSecurityContextHolder.withAuthentication(
                                new UsernamePasswordAuthenticationToken(email, null, List.of())))
        )
        .verifyComplete();

        verify(kernelAuthAdapter).requestEmailVerification(any(KernelRequestContext.class));
    }

    @Test
    void requestEmailVerification_whenKernelDisabled_completesImmediately() {
        when(kernelProperties.isIntegrationEnabled()).thenReturn(false);

        StepVerifier.create(authUseCase.requestEmailVerification())
                .verifyComplete();

        verifyNoInteractions(kernelAuthAdapter);
    }
}
