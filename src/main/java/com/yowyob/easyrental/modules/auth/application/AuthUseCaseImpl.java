package com.yowyob.easyrental.modules.auth.application;

import com.yowyob.easyrental.config.EasyRentalProperties;
import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.application.KernelUsernameGenerator;
import com.yowyob.easyrental.kernel.application.KernelUserMappingService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelTpAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.modules.audit.domain.port.in.AuditUseCase;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.in.AuthUseCase;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.auth.dto.AuthResponse;
import com.yowyob.easyrental.modules.auth.dto.LoginRequest;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.dto.RegisterClientResponse;
import com.yowyob.easyrental.modules.auth.dto.RegisterFreelanceRequest;
import com.yowyob.easyrental.modules.auth.dto.RegisterRequest;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.domain.OwnerKind;
import com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerSignupUseCase;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupRequest;
import com.yowyob.easyrental.modules.organization.dto.OrgRegisterRequest;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.shared.events.AuditEvent;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.security.JwtUtil;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Mono;

/**
 * Auth use cases with optional kernel-core delegation.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthUseCaseImpl implements AuthUseCase {

    private final UserRepositoryPort userRepository;
    private final OrganizationRepositoryPort orgRepository;
    private final SubscriptionPlanRepositoryPort planRepository;
    private final SubscriptionUseCase subscriptionService;
    private final PasswordEncoder passwordEncoder;
    private final JwtUtil jwtUtil;
    private final ApplicationEventPublisher eventPublisher;
    private final KernelClientProperties kernelProperties;
    private final KernelAuthAdapter kernelAuthAdapter;
    private final KernelUserMappingService kernelUserMappingService;
    private final KernelSessionStore kernelSessionStore;
    private final EasyRentalProperties easyRentalProperties;
    private final KernelTpAdapter kernelTpAdapter;
    private final AgencyRepositoryPort agencyRepository;
    private final AuditUseCase auditUseCase;
    private final KernelOwnerSpaceService kernelOwnerSpaceService;
    private final KernelOwnerOrganizationSyncService kernelOwnerOrganizationSyncService;
    private final OwnerSignupUseCase ownerSignupUseCase;

    @Override
    public Mono<AuthResponse> login(LoginRequest request) {
        Mono<AuthResponse> flow;
        if (kernelProperties.isIntegrationEnabled()) {
            flow = tryLocalAdminLogin(request)
                    .switchIfEmpty(tryLocalStaffLogin(request))
                    .switchIfEmpty(tryLocalClientLogin(request))
                    .switchIfEmpty(kernelLogin(request));
        } else {
            flow = localLogin(request);
        }
        // onErrorResume (au lieu de doOnError) pour que l'audit s'exécute DANS la
        // chaîne réactive — il capte ainsi l'IP/user-agent du contexte (AuditContextFilter).
        return flow.onErrorResume(error ->
                auditLoginFailed(request).then(Mono.error(error)));
    }

    private Mono<Void> auditLoginFailed(LoginRequest request) {
        return auditUseCase.record(null, "LOGIN_FAILED", null, null, null, null,
                buildLoginMetadata(request, null));
    }

    /**
     * R3 : refuse la connexion des membres (owner/staff) d'une organisation suspendue.
     * Passe silencieusement pour les autres rôles ou si l'organisation est active/introuvable.
     */
    private Mono<Void> ensureOrgActive(UserEntity user) {
        String role = user.getRole();
        if (!"ORGANIZATION".equalsIgnoreCase(role) && !"STAFF".equalsIgnoreCase(role)) {
            return Mono.empty();
        }
        Mono<OrganizationEntity> orgMono = user.getOrganizationId() != null
                ? orgRepository.findById(user.getOrganizationId())
                : orgRepository.findByOwnerId(user.getId());
        return orgMono
                .filter(org -> "SUSPENDED".equalsIgnoreCase(org.getStatus()))
                .flatMap(org -> Mono.<Void>error(new ValidationException("ORG_SUSPENDED")))
                .then();
    }

    private String buildLoginMetadata(LoginRequest request, String role) {
        String email = (request == null || request.email() == null) ? "" : request.email().trim();
        String source = (request == null || request.source() == null) ? "" : request.source().trim().toUpperCase();
        StringBuilder sb = new StringBuilder("{\"email\":\"")
                .append(email.replace("\"", "\\\""))
                .append("\"");
        if (!source.isBlank()) {
            sb.append(",\"source\":\"").append(source.replace("\"", "\\\"")).append("\"");
        }
        if (role != null && !role.isBlank()) {
            sb.append(",\"role\":\"").append(role).append("\"");
        }
        return sb.append("}").toString();
    }

    private Mono<AuthResponse> tryLocalAdminLogin(LoginRequest request) {
        return tryLocalRoleLogin(request, "ADMIN", "Admin logged in locally: ");
    }

    private Mono<AuthResponse> tryLocalStaffLogin(LoginRequest request) {
        return tryLocalRoleLogin(request, "STAFF", "Staff logged in locally: ");
    }

    private Mono<AuthResponse> tryLocalClientLogin(LoginRequest request) {
        if (!easyRentalProperties.getClient().isSkipKernelAuth()) {
            return Mono.empty();
        }
        return tryLocalRoleLogin(request, "CLIENT", "Client logged in locally (skip-kernel-auth): ");
    }

    private Mono<AuthResponse> tryLocalRoleLogin(LoginRequest request, String role, String auditPrefix) {
        String email = request.email() == null ? "" : request.email().trim().toLowerCase();
        return userRepository.findByEmail(email)
                .filter(user -> role.equalsIgnoreCase(user.getRole()))
                .filter(user -> user.getPassword() != null)
                .filter(user -> passwordEncoder.matches(request.password(), user.getPassword()))
                .flatMap(user -> ensureOrgActive(user).then(Mono.defer(() -> {
                    eventPublisher.publishEvent(new AuditEvent("LOGIN", "AUTH", auditPrefix + user.getEmail()));
                    return auditUseCase.record(user.getId(), "LOGIN_SUCCESS", "USER", user.getId(), null, null,
                            buildLoginMetadata(request, role))
                        .thenReturn(AuthResponse.withToken(jwtUtil.generateToken(user.getEmail(), user.getRole())));
                })));
    }

    private boolean useKernelClientAuth() {
        return kernelProperties.isIntegrationEnabled()
                && !easyRentalProperties.getClient().isSkipKernelAuth();
    }

    @Override
    public Mono<AuthResponse> confirmMfa(String mfaToken, String code) {
        // MFA déclenché par le select-context de l'espace du propriétaire : la confirmation doit
        // porter le X-Tenant-Id de l'espace, mémorisé côté serveur sous ce mfaToken.
        Optional<KernelOwnerSpaceService.PendingSpaceMfa> pendingSpace = kernelOwnerSpaceService.pendingMfa(mfaToken);
        if (pendingSpace.isPresent()) {
            KernelOwnerSpaceService.PendingSpaceMfa pending = pendingSpace.get();
            return kernelOwnerSpaceService.confirmMfa(mfaToken, code, pending)
                    .flatMap(result -> completeSpaceLogin(
                            result, pending.tenantId(), pending.loginEmail(), null, null));
        }
        return kernelAuthAdapter.confirmMfa(mfaToken, code)
                .flatMap(result -> kernelUserMappingService.syncFromAccessToken(result.accessToken())
                        .flatMap(user -> issueAuthResponse(user, result.accessToken(), result.refreshToken(),
                                null, null)));
    }

    /**
     * Connexion déléguée au Kernel.
     *
     * <ul>
     *   <li>Utilisateur local non propriétaire (ex. client Kernel) : login Kernel simple (inchangé).</li>
     *   <li>Propriétaire (rôle ORGANIZATION) ou utilisateur inconnu localement : connexion dans son
     *       espace Yowyob (discover-contexts → SHARED_SPACE → select-context, MFA possible), puis
     *       synchronisation de ses organisations et agences. Sans espace SHARED_SPACE : login simple.</li>
     * </ul>
     */
    private Mono<AuthResponse> kernelLogin(LoginRequest request) {
        String input = request.email() == null ? "" : request.email().trim();
        // Identifiant saisi = email local, ou nom d'utilisateur Kernel (kernel_principal).
        // Repli en minuscules : l'inscription propriétaire enregistre l'email et le username en minuscules.
        String lowered = input.toLowerCase(java.util.Locale.ROOT);
        return userRepository.findByEmail(input)
                .switchIfEmpty(Mono.defer(() -> !lowered.equals(input) && lowered.contains("@")
                        ? userRepository.findByEmail(lowered)
                        : Mono.empty()))
                .switchIfEmpty(Mono.defer(() -> isKernelUsername(input)
                        ? userRepository.findByKernelPrincipal(input)
                                .switchIfEmpty(Mono.defer(() -> lowered.equals(input)
                                        ? Mono.empty()
                                        : userRepository.findByKernelPrincipal(lowered)))
                        : Mono.empty()))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(localUser -> {
                    if (localUser.isPresent() && !"ORGANIZATION".equalsIgnoreCase(localUser.get().getRole())) {
                        // L'utilisateur saisit son email, mais Kernel attend le username stocké dans
                        // kernel_principal au moment du signup (fallback : l'identifiant saisi).
                        UserEntity user = localUser.get();
                        String principal = hasText(user.getKernelPrincipal()) ? user.getKernelPrincipal() : input;
                        return plainKernelLogin(request, principal, user.getEmail());
                    }
                    return ownerKernelLogin(request, input, localUser.orElse(null));
                });
    }

    /**
     * Résout le nom d'utilisateur Kernel (discover-contexts le refuse avec un email) puis ouvre
     * l'espace du propriétaire : {@code kernel_principal} stocké, sinon l'identifiant saisi s'il
     * n'est pas un email, sinon le {@code username} renvoyé par un login simple.
     */
    private Mono<AuthResponse> ownerKernelLogin(LoginRequest request, String input, UserEntity localUser) {
        String loginEmail = localUser != null ? localUser.getEmail() : (input.contains("@") ? input : null);
        String stored = localUser != null ? localUser.getKernelPrincipal() : null;
        if (isKernelUsername(stored)) {
            return openOwnerSpace(request, stored, loginEmail, null);
        }
        if (isKernelUsername(input)) {
            return openOwnerSpace(request, input, loginEmail, null);
        }
        String loginPrincipal = hasText(stored) ? stored : input;
        return kernelAuthAdapter.login(loginPrincipal, request.password())
                .flatMap(result -> {
                    if (result.mfaRequired()) {
                        // Sans username, pas de discover-contexts possible : MFA du login simple.
                        return Mono.just(AuthResponse.mfaRequired(result.mfaToken(), result.mfaChannel()));
                    }
                    if (!isKernelUsername(result.username())) {
                        return completePlainLogin(result, loginPrincipal, loginEmail, request);
                    }
                    return openOwnerSpace(request, result.username(), loginEmail, result);
                });
    }

    private Mono<AuthResponse> openOwnerSpace(
            LoginRequest request, String principal, String loginEmail, KernelLoginResult plainResult) {
        return kernelOwnerSpaceService.openOwnerSpace(principal, request.password(), loginEmail)
                .map(Optional::of)
                .onErrorResume(ex -> {
                    log.warn("[auth] ouverture de l'espace Kernel impossible, repli sur la connexion simple : {}",
                            ex.getClass().getSimpleName());
                    return Mono.just(Optional.empty());
                })
                .flatMap(space -> {
                    if (space.isEmpty() || space.get().outcome() == KernelOwnerSpaceService.Outcome.NO_SPACE) {
                        // Pas d'espace SHARED_SPACE (organisation pas encore créée sur le portail) :
                        // comportement historique (login simple).
                        return plainResult != null
                                ? completePlainLogin(plainResult, principal, loginEmail, request)
                                : plainKernelLogin(request, principal, loginEmail);
                    }
                    KernelLoginResult result = space.get().result();
                    if (space.get().outcome() == KernelOwnerSpaceService.Outcome.MFA_REQUIRED) {
                        return Mono.just(AuthResponse.mfaRequired(result.mfaToken(), result.mfaChannel()));
                    }
                    return completeSpaceLogin(result, space.get().tenantId(), loginEmail, principal, request);
                });
    }

    private Mono<AuthResponse> plainKernelLogin(LoginRequest request, String principal, String loginEmail) {
        return kernelAuthAdapter.login(principal, request.password())
                .flatMap(result -> {
                    if (result.mfaRequired()) {
                        return Mono.just(AuthResponse.mfaRequired(result.mfaToken(), result.mfaChannel()));
                    }
                    return completePlainLogin(result, principal, loginEmail, request);
                });
    }

    private Mono<AuthResponse> completePlainLogin(
            KernelLoginResult result, String principal, String loginEmail, LoginRequest request) {
        String token = result.accessToken();
        // Email local en priorité : le principal peut être un username Kernel, qui ne doit pas
        // remplacer l'email de l'utilisateur local.
        String syncEmail = firstText(loginEmail, result.email(), principal);
        return kernelUserMappingService.syncFromKernelLogin(syncEmail, token)
                .flatMap(user -> rememberKernelPrincipal(user, firstText(result.username(), principal)))
                .flatMap(user -> issueAuthResponse(user, token, result.refreshToken(), null, request));
    }

    /** Jeton d'espace obtenu (select-context sans MFA, ou confirmation MFA). */
    private Mono<AuthResponse> completeSpaceLogin(
            KernelLoginResult result, String tenantId, String loginEmail, String principal, LoginRequest request) {
        String token = result.accessToken();
        String syncEmail = firstText(loginEmail, result.email());
        Mono<UserEntity> userMono = syncEmail != null
                ? kernelUserMappingService.syncFromKernelLogin(syncEmail, token)
                : kernelUserMappingService.syncFromAccessToken(token);
        return userMono
                .flatMap(user -> rememberKernelPrincipal(user, firstText(principal, result.username())))
                .flatMap(user -> issueAuthResponse(user, token, result.refreshToken(), tenantId, request));
    }

    /** Mémorise le username Kernel pour les prochaines connexions (discover-contexts l'exige). */
    private Mono<UserEntity> rememberKernelPrincipal(UserEntity user, String principal) {
        if (!isKernelUsername(principal) || hasText(user.getKernelPrincipal())) {
            return Mono.just(user);
        }
        user.setKernelPrincipal(principal);
        return userRepository.save(user).defaultIfEmpty(user);
    }

    private static boolean isKernelUsername(String value) {
        return hasText(value) && !value.contains("@");
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstText(String... values) {
        for (String value : values) {
            if (hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    /**
     * Réponse de connexion. Pour un propriétaire, le jeton Kernel reste côté serveur (session
     * avec le tenant de son espace) et un JWT Rental est renvoyé ; ses organisations et agences
     * sont synchronisées si le jeton est un jeton d'espace ({@code tenantId} non nul).
     */
    private Mono<AuthResponse> issueAuthResponse(UserEntity user, String kernelAccessToken, String refreshToken,
                                                 String tenantId, LoginRequest request) {
        AuthResponse response;
        Mono<Void> sync = Mono.empty();
        if ("ORGANIZATION".equalsIgnoreCase(user.getRole())) {
            kernelSessionStore.storeSession(user.getEmail(), kernelAccessToken, refreshToken, tenantId);
            if (tenantId == null) {
                // Jeton de l'espace système : gardé à part pour l'assistant d'inscription (téléphone,
                // profil, MFA), qui en a encore besoin après l'entrée dans l'espace du propriétaire.
                kernelSessionStore.storeSystemSession(user.getEmail(), kernelAccessToken, refreshToken);
            }
            response = AuthResponse.withToken(jwtUtil.generateToken(user.getEmail(), user.getRole()));
            if (tenantId != null) {
                sync = kernelOwnerOrganizationSyncService.syncOwnerOrganizations(user, kernelAccessToken, tenantId);
            }
        } else {
            response = AuthResponse.withToken(kernelAccessToken);
        }
        return sync.then(Mono.defer(() -> ensureOrgActive(user))).then(Mono.defer(() ->
                auditUseCase.record(user.getId(), "LOGIN_SUCCESS", "USER", user.getId(), null, null,
                        buildLoginMetadata(request, user.getRole())).thenReturn(response)));
    }

    private Mono<AuthResponse> localLogin(LoginRequest request) {
        String email = request.email() == null ? "" : request.email().trim().toLowerCase();
        return userRepository.findByEmail(email)
                .filter(u -> u.getPassword() != null && passwordEncoder.matches(request.password(), u.getPassword()))
                .flatMap(u -> ensureOrgActive(u).then(Mono.defer(() -> {
                    eventPublisher.publishEvent(new AuditEvent("LOGIN", "AUTH", "User logged in: " + u.getEmail()));
                    return auditUseCase.record(u.getId(), "LOGIN_SUCCESS", "USER", u.getId(), null, null,
                            buildLoginMetadata(request, u.getRole()))
                        .thenReturn(AuthResponse.withToken(jwtUtil.generateToken(u.getEmail(), u.getRole())));
                })))
                .switchIfEmpty(Mono.error(new RuntimeException("Bad credentials")));
    }

    @Override
    public Mono<UserEntity> getCurrentUser() {
        if (kernelProperties.isIntegrationEnabled()) {
            return KernelContextHolder.current()
                    .flatMap(ctx -> ctx.bearerToken()
                            .map(token -> {
                                if (jwtUtil.validateToken(token)) {
                                    return localCurrentUser();
                                }
                                return kernelAuthAdapter.getCurrentUser(ctx)
                                        .flatMap(node -> kernelUserMappingService.syncFromKernelUser(node, token));
                            })
                            .orElseGet(this::localCurrentUser));
        }
        return localCurrentUser();
    }

    private Mono<UserEntity> localCurrentUser() {
        return ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getName())
                .flatMap(userRepository::findByEmail);
    }

    @Override
    public Mono<AuthResponse> refreshToken(String oldToken) {
        if (oldToken != null && oldToken.startsWith("Bearer ")) {
            oldToken = oldToken.substring(7);
        }
        if (jwtUtil.validateToken(oldToken)) {
            String email = jwtUtil.getUsernameFromToken(oldToken);
            if (kernelProperties.isIntegrationEnabled()) {
                // Propriétaire : le JWT Rental n'est prolongé que si sa session Kernel l'est aussi
                // (renouvelée au besoin) ; sinon 401, le frontend revient à la connexion.
                return userRepository.findByEmail(email)
                        .flatMap(user -> ensureOwnerKernelSession(user)
                                .thenReturn(AuthResponse.withToken(
                                        jwtUtil.generateToken(user.getEmail(), user.getRole()))));
            }
            return userRepository.findByEmail(email)
                    .map(user -> AuthResponse.withToken(jwtUtil.generateToken(user.getEmail(), user.getRole())));
        }
        return Mono.error(new com.yowyob.easyrental.shared.exception.ValidationException(
                "SESSION_EXPIRED: Token invalide ou expiré. Veuillez vous reconnecter."));
    }

    /**
     * Session Kernel du propriétaire renouvelée si besoin ; absente ou expirée → 401. Kernel injoignable :
     * le JWT est tout de même prolongé (la session sera renouvelée au prochain appel).
     */
    private Mono<Void> ensureOwnerKernelSession(UserEntity user) {
        if (!"ORGANIZATION".equalsIgnoreCase(user.getRole())) {
            return Mono.empty();
        }
        return kernelSessionStore.freshSession(user.getEmail())
                .switchIfEmpty(Mono.error(KernelSessionExpiredException::new))
                .onErrorResume(ex -> !(ex instanceof KernelSessionExpiredException), ex -> {
                    log.warn("[auth] session Kernel non renouvelée au refresh du JWT : {}",
                            ex.getClass().getSimpleName());
                    return Mono.empty();
                })
                .then();
    }

    private static final String CLIENT_EMAIL_VERIFICATION_MESSAGE =
            "Un email de verification a ete envoye. Verifiez votre boite mail avant de vous connecter.";
    private static final String CLIENT_REGISTERED_MESSAGE = "Compte client cree avec succes.";

    @Override
    @Transactional(noRollbackFor = ValidationException.class)
    public Mono<RegisterClientResponse> registerClient(RegisterRequest request) {
        Mono<RegisterClientResponse> flow = useKernelClientAuth()
                ? kernelRegisterClient(request)
                : localRegisterClient(request);
        return flow
                .doOnSuccess(resp -> {
                    if (resp != null && resp.user() != null) {
                        auditUseCase.record(resp.user().getId(), "SIGNUP_CLIENT_SUCCESS", "USER",
                                resp.user().getId(), null, null, null).subscribe();
                    }
                })
                .doOnError(err -> auditUseCase.record(null, "SIGNUP_CLIENT_FAILED", null, null, null, null,
                        signupFailureMetadata(request.email(), err)).subscribe());
    }

    private String signupFailureMetadata(String email, Throwable err) {
        String safeEmail = email == null ? "" : email.replace("\"", "\\\"");
        String reason = err != null && err.getMessage() != null
                ? err.getMessage().replace("\"", "\\\"")
                : "";
        return "{\"email\":\"" + safeEmail + "\",\"reason\":\"" + reason + "\"}";
    }

    private Mono<RegisterClientResponse> kernelRegisterClient(RegisterRequest request) {
        return userRepository.findByEmail(request.email())
                .flatMap(this::handleExistingClientOnKernelRegister)
                .switchIfEmpty(Mono.defer(() -> {
                    // Le pattern Kernel exige un username [A-Za-z0-9._-] sans @ :
                    // envoyer l'email complet fait générer un placeholder pending-<uuid> par Kernel.
                    String kernelUsername = KernelUsernameGenerator.fromEmail(request.email());

                    Map<String, Object> payload = new HashMap<>();
                    payload.put("tenantId", kernelProperties.getTenantId());
                    payload.put("firstName", request.firstname());
                    payload.put("lastName", request.lastname());
                    payload.put("username", kernelUsername);
                    payload.put("email", request.email());
                    payload.put("password", request.password());
                    payload.put("accountType", "BUSINESS");

                    return kernelAuthAdapter.signUp(payload)
                            .flatMap(signUpData -> {
                                String status = signUpData.path("status").asText(null);
                                UUID kernelUserId = parseUuid(signUpData.path("id").asText(null));
                                // Récupérer le username effectivement retenu par Kernel
                                // (il peut différer si collision : suffix -2 etc.)
                                String effectivePrincipal = signUpData.path("username").asText(kernelUsername);

                                if ("EMAIL_VERIFICATION_REQUIRED".equals(status)) {
                                    return savePendingKernelClient(request, kernelUserId, effectivePrincipal)
                                            .map(user -> new RegisterClientResponse(
                                                    user,
                                                    true,
                                                    CLIENT_EMAIL_VERIFICATION_MESSAGE));
                                }

                                String token = signUpData.path("accessToken").asText(null);
                                if (token == null) {
                                    return Mono.error(new ValidationException(
                                            "KERNEL_SIGNUP_INCOMPLETE: Kernel sign-up did not return "
                                                    + "an access token."));
                                }
                                return kernelUserMappingService.syncFromAccessToken(token)
                                        .flatMap(user -> applyClientProfile(user, request,
                                                kernelUserId, effectivePrincipal))
                                        .map(user -> new RegisterClientResponse(
                                                user,
                                                false,
                                                CLIENT_REGISTERED_MESSAGE));
                            });
                }));
    }

    private Mono<UserEntity> savePendingKernelClient(RegisterRequest request, UUID kernelUserId,
                                                     String kernelPrincipal) {
        UserEntity user = UserEntity.builder()
                .id(UUID.randomUUID())
                .firstname(request.firstname())
                .lastname(request.lastname())
                .fullname(request.firstname() + " " + request.lastname())
                .email(request.email())
                .role("CLIENT")
                .kernelUserId(kernelUserId)
                .kernelPrincipal(kernelPrincipal)
                .isNewRecord(true)
                .build();
        return userRepository.save(Objects.requireNonNull(user))
                .doOnSuccess(saved -> eventPublisher.publishEvent(new AuditEvent("REGISTER_CLIENT", "AUTH",
                        "New client pending email verification: " + saved.getEmail())))
                .flatMap(saved -> KernelContextHolder.current()
                        .flatMap(ctx -> syncClientToKernel(saved, ctx))
                        .thenReturn(saved));
    }

    private Mono<UserEntity> applyClientProfile(UserEntity user, RegisterRequest request, UUID kernelUserId,
                                                String kernelPrincipal) {
        user.setFirstname(request.firstname());
        user.setLastname(request.lastname());
        user.setFullname(request.firstname() + " " + request.lastname());
        user.setRole("CLIENT");
        if (kernelUserId != null) {
            user.setKernelUserId(kernelUserId);
        }
        if (kernelPrincipal != null && !kernelPrincipal.isBlank()) {
            user.setKernelPrincipal(kernelPrincipal);
        }
        return userRepository.save(user)
                .doOnSuccess(saved -> eventPublisher.publishEvent(new AuditEvent("REGISTER_CLIENT", "AUTH",
                        "New client: " + saved.getEmail())))
                .flatMap(saved -> KernelContextHolder.current()
                        .flatMap(ctx -> syncClientToKernel(saved, ctx))
                        .thenReturn(saved));
    }

    private Mono<RegisterClientResponse> handleExistingClientOnKernelRegister(UserEntity existing) {
        if ("CLIENT".equalsIgnoreCase(existing.getRole()) && existing.getPassword() == null) {
            return Mono.just(new RegisterClientResponse(
                    existing,
                    true,
                    CLIENT_EMAIL_VERIFICATION_MESSAGE));
        }
        return Mono.error(new ValidationException("Email already exists"));
    }

    private Mono<RegisterClientResponse> localRegisterClient(RegisterRequest request) {
        return userRepository.findByEmail(request.email())
                .flatMap(existing -> upgradeLocalClientAccount(existing, request))
                .switchIfEmpty(Mono.defer(() -> createLocalClient(request)));
    }

    private Mono<RegisterClientResponse> upgradeLocalClientAccount(UserEntity existing, RegisterRequest request) {
        if (!"CLIENT".equalsIgnoreCase(existing.getRole()) || existing.getPassword() != null) {
            return Mono.error(new ValidationException("Email already exists"));
        }
        existing.setFirstname(request.firstname());
        existing.setLastname(request.lastname());
        existing.setFullname(request.firstname() + " " + request.lastname());
        existing.setPassword(passwordEncoder.encode(request.password()));
        return userRepository.save(existing)
                .doOnSuccess(u -> eventPublisher.publishEvent(new AuditEvent("REGISTER_CLIENT", "AUTH",
                        "Client account upgraded locally: " + u.getEmail())))
                .map(u -> new RegisterClientResponse(u, false, CLIENT_REGISTERED_MESSAGE));
    }

    private Mono<RegisterClientResponse> createLocalClient(RegisterRequest request) {
        UserEntity user = UserEntity.builder()
                .id(UUID.randomUUID())
                .firstname(request.firstname())
                .lastname(request.lastname())
                .fullname(request.firstname() + " " + request.lastname())
                .email(request.email())
                .password(passwordEncoder.encode(request.password()))
                .role("CLIENT")
                .isNewRecord(true)
                .build();
        return userRepository.save(Objects.requireNonNull(user))
                .doOnSuccess(u -> eventPublisher.publishEvent(new AuditEvent("REGISTER_CLIENT", "AUTH",
                        "New client: " + u.getEmail())))
                .flatMap(saved -> syncClientToKernel(saved, KernelRequestContext.empty()).thenReturn(saved))
                .map(u -> new RegisterClientResponse(u, false, CLIENT_REGISTERED_MESSAGE));
    }

    @Override
    // EMAIL_NOT_VERIFIED est un ValidationException utilisé pour flow control
    // (retour d'info à l'UI, pas une vraie erreur). Sans noRollbackFor, la
    // transaction rollback et le pendingUser saved est perdu — ce qui casse
    // ensuite le fix accountType='FREELANCE' du registerFreelance.
    @Transactional(noRollbackFor = {ValidationException.class, HttpStatusException.class})
    public Mono<OrganizationEntity> registerOrganization(OrgRegisterRequest request) {
        if (request.orgName() == null || request.orgName().isBlank()) {
            return Mono.error(new ValidationException("Le nom de l'organisation est obligatoire."));
        }
        Mono<OrganizationEntity> flow = kernelProperties.isIntegrationEnabled()
                ? kernelRegisterOwner(request.firstname(), request.lastname(), request.email(), request.password(),
                        OwnerKind.ORGANIZATION)
                : localRegisterOrganization(request);
        return flow
                .doOnSuccess(org -> {
                    if (org != null) {
                        auditUseCase.record(org.getOwnerId(), "SIGNUP_ORG_SUCCESS", "ORGANIZATION",
                                org.getId(), null, null, null).subscribe();
                    }
                })
                .doOnError(err -> auditUseCase.record(null, "SIGNUP_ORG_FAILED", null, null, null, null,
                        signupFailureMetadata(request.email(), err)).subscribe());
    }

    /**
     * Anciennes routes d'inscription (organisation, freelance) en mode Kernel : délèguent à
     * l'inscription propriétaire ({@code POST /auth/owner/signup}). Le Kernel ne crée plus
     * l'organisation ici : elle le sera dans l'assistant après la vérification de l'email. Le refus
     * {@code EMAIL_NOT_VERIFIED} est conservé pour les anciens écrans, qui l'affichent comme
     * « compte créé, vérifiez votre email ».
     */
    private Mono<OrganizationEntity> kernelRegisterOwner(String firstname, String lastname, String email,
                                                         String password, OwnerKind kind) {
        return ownerSignupUseCase.signup(new OwnerSignupRequest(firstname, lastname, email, password, kind.name()))
                .flatMap(created -> Mono.error(new ValidationException(
                        "EMAIL_NOT_VERIFIED: Compte créé. Cliquez sur le lien reçu par email, puis connectez-vous "
                                + "avec votre identifiant " + created.username() + " ou votre email.")));
    }

    private Mono<OrganizationEntity> localRegisterOrganization(OrgRegisterRequest request) {
        return userRepository.findByEmail(request.email())
                .flatMap(existing -> Mono.<OrganizationEntity>error(new RuntimeException("Email already exists")))
                .switchIfEmpty(Mono.defer(() ->
                        planRepository.findByName("FREE")
                                .switchIfEmpty(Mono.error(new RuntimeException("Plan FREE non configuré en base")))
                                .flatMap(freePlan -> {
                                    UserEntity user = UserEntity.builder()
                                            .id(UUID.randomUUID())
                                            .firstname(request.firstname())
                                            .lastname(request.lastname())
                                            .fullname(request.firstname() + " " + request.lastname())
                                            .email(request.email())
                                            .password(passwordEncoder.encode(request.password()))
                                            .role("ORGANIZATION")
                                            .isNewRecord(true)
                                            .build();

                                    return userRepository.save(Objects.requireNonNull(user)).flatMap(savedUser -> {
                                        OrganizationEntity org = OrganizationEntity.builder()
                                                .id(UUID.randomUUID())
                                                .name(request.orgName())
                                                .ownerId(savedUser.getId())
                                                .email(savedUser.getEmail())
                                                .country("CM")
                                                .timezone("Africa/Douala")
                                                .subscriptionPlanId(freePlan.getId())
                                                .subscriptionAutoRenew(true)
                                                .isVerified(false)
                                                .isDriverBookingRequired(false)
                                                .isNewRecord(true)
                                                .build();

                                        return orgRepository.save(Objects.requireNonNull(org))
                                                .flatMap(savedOrg ->
                                                        subscriptionService.createHistoryRecord(savedOrg.getId(),
                                                                        freePlan.getName(), null)
                                                                .thenReturn(savedOrg))
                                                .doOnSuccess(o -> eventPublisher.publishEvent(
                                                        new AuditEvent("REGISTER_ORG", "AUTH",
                                                                "New Org: " + o.getName() + " with plan FREE")));
                                    });
                                })));
    }

    @Override
    public Mono<OrganizationEntity> registerFreelance(RegisterFreelanceRequest rawRequest) {
        // Téléphone du freelance (porté par son organisation et son agence) : mobile ou fixe camerounais,
        // facultatif, enregistré en E.164 (400 si invalide).
        return Mono.fromCallable(() -> rawRequest.withPhone(PhoneNumbers.normalizeOptional(
                        rawRequest.phone(), PhoneNumbers.Kind.CM, "Téléphone")))
                .flatMap(this::registerFreelanceNormalized);
    }

    private Mono<OrganizationEntity> registerFreelanceNormalized(RegisterFreelanceRequest request) {
        Mono<OrganizationEntity> flow;
        if (kernelProperties.isIntegrationEnabled()) {
            flow = kernelRegisterOwner(request.firstname(), request.lastname(), request.email(), request.password(),
                    OwnerKind.FREELANCE);
        } else {
            String orgName = (request.firstname() + " " + request.lastname()).trim();
            OrgRegisterRequest orgReq = new OrgRegisterRequest(
                    request.firstname(),
                    request.lastname(),
                    request.email(),
                    request.password(),
                    orgName);
            flow = registerOrganization(orgReq)
                    .flatMap(org -> markAsFreelance(org, request))
                    .flatMap(org -> createDefaultFreelanceAgency(org, request).thenReturn(org));
        }
        return flow
                .doOnSuccess(o -> {
                    eventPublisher.publishEvent(new AuditEvent(
                            "REGISTER_FREELANCE", "AUTH",
                            "Nouveau freelance: " + o.getName() + " (city=" + request.city() + ")"));
                    auditUseCase.record(o.getOwnerId(), "SIGNUP_FREELANCE_SUCCESS", "ORGANIZATION",
                            o.getId(), null, null, null).subscribe();
                })
                .doOnError(err -> auditUseCase.record(null, "SIGNUP_FREELANCE_FAILED", null, null, null, null,
                        signupFailureMetadata(request.email(), err)).subscribe());
    }

    private Mono<OrganizationEntity> markAsFreelance(OrganizationEntity org, RegisterFreelanceRequest request) {
        org.setAccountType("FREELANCE");
        org.setCity(request.city());
        org.setPhone(request.phone());
        if (request.planId() != null) {
            org.setSubscriptionPlanId(request.planId());
        }
        return orgRepository.save(org);
    }

    private Mono<AgencyEntity> createDefaultFreelanceAgency(OrganizationEntity org, RegisterFreelanceRequest request) {
        String city = request.city() != null && !request.city().isBlank() ? request.city() : "Principale";
        // Freelance : l'agence porte le nom du freelance (org et agence représentent la même personne)
        String freelanceName = (request.firstname() + " " + request.lastname()).trim();
        AgencyEntity agency = AgencyEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(org.getId())
                .name(freelanceName)
                .address(city)
                .city(city)
                .country("CM")
                .phone(request.phone())
                .email(request.email())
                .managerId(org.getOwnerId())
                .isNewRecord(true)
                .build();
        return agencyRepository.save(Objects.requireNonNull(agency));
    }

    @Override
    public Mono<Void> requestEmailVerification() {
        if (!kernelProperties.isIntegrationEnabled()) {
            return Mono.empty();
        }
        return ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getName())
                .flatMap(email -> userKernelContext(email,
                        "SESSION_REQUIRED: Connectez-vous avant de demander la vérification email."))
                .flatMap(kernelAuthAdapter::requestEmailVerification)
                .then();
    }

    @Override
    public Mono<Void> confirmEmailVerification(String verificationToken) {
        if (!kernelProperties.isIntegrationEnabled()) {
            return Mono.empty();
        }
        return ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getName())
                .flatMap(email -> userKernelContext(email,
                        "SESSION_REQUIRED: Connectez-vous avant de confirmer la vérification email."))
                .flatMap(ctx -> kernelAuthAdapter.confirmEmailVerification(verificationToken, ctx))
                .then();
    }

    /** Contexte Kernel de la session de l'utilisateur (jeton renouvelé si besoin, tenant de l'espace). */
    private Mono<KernelRequestContext> userKernelContext(String email, String missingSessionMessage) {
        return kernelSessionStore.freshSession(email)
                .switchIfEmpty(Mono.error(() -> new ValidationException(missingSessionMessage)))
                .map(session -> KernelRequestContext.builder()
                        .bearerToken(Optional.of(session.accessToken()))
                        .tenantId(Optional.ofNullable(session.tenantId()))
                        .userSession(true)
                        .build());
    }

    private Mono<Void> syncClientToKernel(UserEntity savedUser, KernelRequestContext ctx) {
        if (!kernelProperties.isIntegrationEnabled()) {
            return Mono.empty();
        }
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("firstName", savedUser.getFirstname() != null ? savedUser.getFirstname() : "");
        payload.put("lastName", savedUser.getLastname() != null ? savedUser.getLastname() : "");
        payload.put("email", savedUser.getEmail());
        payload.put("thirdPartyType", "CLIENT");
        return Mono.defer(() -> kernelTpAdapter.createClient(payload, ctx))
                .flatMap(kernelData -> {
                    String id = kernelData.path("id").asText(null);
                    if (id != null) {
                        try {
                            savedUser.setKernelClientId(UUID.fromString(id));
                            return userRepository.save(savedUser).then();
                        } catch (IllegalArgumentException ex) {
                            return Mono.empty();
                        }
                    }
                    return Mono.empty();
                })
                .onErrorResume(ex -> {
                    log.warn("Kernel tp-core sync failed (best-effort): {}", ex.getMessage());
                    return Mono.empty();
                });
    }

    private UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return UUID.fromString(value);
    }
}
