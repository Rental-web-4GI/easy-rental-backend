package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.application.OnboardingChallengeStore.Purpose;
import com.yowyob.easyrental.modules.onboarding.domain.OnboardingStep;
import com.yowyob.easyrental.modules.onboarding.domain.OwnerKind;
import com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerOnboardingUseCase;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest;
import com.yowyob.easyrental.modules.onboarding.dto.ChallengeResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OrganizationCreationResponse;
import com.yowyob.easyrental.modules.onboarding.dto.PhoneVerificationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.VerificationCodeRequest;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Assistant d'inscription du propriétaire connecté (tâche 2.4 bis) :
 * Téléphone → Profil professionnel → Organisation → Double authentification.
 *
 * <p>Les jetons Kernel restent côté serveur ({@link OwnerKernelSessions}) ; les
 * {@code challengeToken} des codes SMS / email aussi ({@link OnboardingChallengeStore}).</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OwnerOnboardingUseCaseImpl implements OwnerOnboardingUseCase {

    /** Borne de chaque lecture Kernel du calcul de l'état (l'état reste calculable sans elles). */
    static final Duration STATUS_CALL_TIMEOUT = Duration.ofSeconds(10);
    private static final String CODE_INVALID = "Code invalide ou expiré.";
    private static final String CODE_EXPIRED = "Code expiré : demandez un nouveau code.";

    private final OwnerOnboardingKernelPort kernelPort;
    private final OwnerKernelSessions sessions;
    private final OnboardingChallengeStore challenges;
    private final OwnerOrganizationOnboardingService organizationService;
    private final KernelOwnerOrganizationSyncService syncService;
    private final UserRepositoryPort userRepository;
    private final OrganizationRepositoryPort organizationRepository;
    private final KernelClientProperties kernelProperties;

    // ------------------------------------------------------------------ état

    @Override
    public Mono<OnboardingStatusResponse> status() {
        return currentOwner().flatMap(this::statusOf);
    }

    Mono<OnboardingStatusResponse> statusOf(UserEntity user) {
        if (!kernelProperties.isIntegrationEnabled()) {
            return localStatus(user);
        }
        String email = user.getEmail();
        return sessions.system(email)
                .onErrorReturn(Optional.empty())
                .flatMap(system -> Mono.zip(
                        optional(system, kernelPort::currentAccount),
                        optional(system, kernelPort::businessActorReview),
                        organizationOf(user)))
                .map(tuple -> OnboardingStatusAssembler.assemble(new OnboardingStatusAssembler.Inputs(
                        user,
                        tuple.getT3().orElse(null),
                        tuple.getT1().orElse(null),
                        tuple.getT2().orElse(null),
                        sessions.space(email).isPresent(),
                        challenges.recentlyConfirmed(email, Purpose.MFA),
                        challenges.isPending(email, Purpose.PHONE),
                        challenges.isPending(email, Purpose.MFA),
                        kernelProperties.getPortalUrl())));
    }

    /** Appel Kernel facultatif : toute erreur ou lenteur donne « inconnu ». */
    private <T> Mono<Optional<T>> optional(Optional<Session> session, Function<Session, Mono<T>> call) {
        if (session.isEmpty()) {
            return Mono.just(Optional.empty());
        }
        return call.apply(session.get())
                .timeout(STATUS_CALL_TIMEOUT)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .onErrorResume(ex -> {
                    log.info("[owner-onboarding] lecture Kernel ignorée pour l'état : {}", ex.getMessage());
                    return Mono.just(Optional.empty());
                });
    }

    /**
     * Organisation locale ; si elle n'est pas liée au Kernel et que le propriétaire est dans son
     * espace, synchronise d'abord ses organisations ({@code /api/organizations/my}).
     */
    private Mono<Optional<OrganizationEntity>> organizationOf(UserEntity user) {
        Mono<Optional<OrganizationEntity>> local = Mono.defer(() -> organizationRepository.findByOwnerId(user.getId())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .onErrorReturn(Optional.empty()));
        return local.flatMap(org -> {
            Optional<Session> space = sessions.space(user.getEmail());
            if ((org.isPresent() && org.get().getKernelOrganizationId() != null) || space.isEmpty()) {
                return Mono.just(org);
            }
            return syncService.syncOwnerOrganizations(user, space.get().accessToken(), space.get().tenantId())
                    .then(local);
        });
    }

    /** Intégration Kernel désactivée : rien à faire côté Yowyob. */
    private Mono<OnboardingStatusResponse> localStatus(UserEntity user) {
        return organizationRepository.findByOwnerId(user.getId())
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .map(org -> new OnboardingStatusResponse(
                        OwnerKind.fromAccountType(user.getAccountType()).name(),
                        OnboardingStep.DONE.name(), true, true, List.of(), true,
                        org.map(OnboardingStatusAssembler::summary).orElse(null),
                        null, kernelProperties.getPortalUrl(), false, false));
    }

    // ------------------------------------------------------------------ téléphone

    @Override
    public Mono<ChallengeResponse> requestPhoneCode(PhoneVerificationRequest request) {
        // Le code part par SMS : seul un mobile camerounais est accepté, envoyé au Kernel en E.164.
        String raw = request != null ? request.phone() : null;
        Optional<String> invalid = PhoneNumbers.validate(raw, PhoneNumbers.Kind.MOBILE_CM);
        if (invalid.isPresent()) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST,
                    "Numéro de mobile invalide : " + invalid.get()));
        }
        String phone = PhoneNumbers.normalize(raw, PhoneNumbers.Kind.MOBILE_CM).orElseThrow();
        return kernelReady().then(currentOwner())
                .flatMap(user -> requireSystem(user)
                        .flatMap(session -> kernelPort.requestPhoneVerification(session, phone))
                        .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of(
                                400, "Numéro de téléphone refusé : vérifiez-le et réessayez.",
                                409, "Ce numéro est déjà utilisé par un autre compte.")))
                        .map(challenge -> {
                            challenges.put(user.getEmail(), Purpose.PHONE, challenge.challengeToken(), phone,
                                    challenge.expiresInSeconds());
                            log.info("[owner-onboarding] code SMS envoyé au {} pour le propriétaire {}",
                                    PhoneNumbers.mask(phone), user.getId());
                            return new ChallengeResponse(challenge.expiresInSeconds());
                        }));
    }

    @Override
    public Mono<OnboardingStatusResponse> confirmPhone(VerificationCodeRequest request) {
        String code = cleanCode(request);
        if (code == null) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, "Saisissez le code reçu."));
        }
        return kernelReady().then(currentOwner())
                .flatMap(user -> {
                    Optional<OnboardingChallengeStore.Challenge> challenge = challenges.get(user.getEmail(),
                            Purpose.PHONE);
                    if (challenge.isEmpty()) {
                        return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, CODE_EXPIRED));
                    }
                    return requireSystem(user)
                            .flatMap(session -> kernelPort.confirmPhoneVerification(session,
                                    challenge.get().token(), code))
                            .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of(
                                    400, CODE_INVALID, 422, CODE_INVALID, 404, CODE_EXPIRED,
                                    409, "Ce numéro est déjà utilisé par un autre compte.")))
                            .then(Mono.defer(() -> {
                                challenges.markConfirmed(user.getEmail(), Purpose.PHONE);
                                user.setPhone(challenge.get().phone());
                                return userRepository.save(user).defaultIfEmpty(user);
                            }))
                            .flatMap(this::statusOf);
                });
    }

    // ------------------------------------------------------------------ profil professionnel

    @Override
    public Mono<OnboardingStatusResponse> saveBusinessProfile(BusinessProfileRequest request) {
        String tradeName = request != null ? trimToNull(request.tradeName()) : null;
        if (tradeName == null) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, "Le nom commercial est obligatoire."));
        }
        String invalid = businessProfileError(request);
        if (invalid != null) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, invalid));
        }
        return kernelReady().then(currentOwner())
                .flatMap(user -> requireSystem(user)
                        .flatMap(session -> kernelPort.myBusinessActor(session)
                                .flatMap(existing -> existing.isPresent()
                                        ? updateProfile(user, session, existing.get(), request, tradeName)
                                        : createProfile(user, session, request, tradeName)))
                        .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of(
                                428, "Vérifiez d'abord votre numéro de téléphone.",
                                409, "Ces informations (NIU ou RCCM) sont déjà utilisées par un autre compte.",
                                400, "Profil refusé par Yowyob : vérifiez les informations saisies.")))
                        .flatMap(this::statusOf));
    }

    /**
     * NIU, RCCM et adresse professionnelle sont exigés par Yowyob pour tout business actor : un profil
     * incomplet reçoit un avertissement puis est bloqué à l'échéance. On les demande donc dès l'assistant.
     *
     * @return message pour l'utilisateur, ou {@code null} si le profil est complet
     */
    static String businessProfileError(BusinessProfileRequest request) {
        String niu = trimToNull(request.niu());
        String rccm = trimToNull(request.rccm());
        String address = trimToNull(request.businessAddress());
        if (niu == null || rccm == null || address == null) {
            return "Le NIU, le RCCM et l'adresse professionnelle sont obligatoires : Yowyob bloque les comptes "
                    + "professionnels dont le profil est incomplet.";
        }
        if (!niu.matches("[A-Za-z0-9]{8,20}")) {
            return "NIU invalide : 8 à 20 lettres et chiffres, sans espace (ex. M000123456789A).";
        }
        if (rccm.length() > 50 || !rccm.matches("[A-Za-z0-9/ .\\-]{5,50}")) {
            return "RCCM invalide : lettres, chiffres, « / », « - » ou « . » (ex. RC/DLA/2020/B/1234).";
        }
        if (address.length() < 5 || address.length() > 255) {
            return "Adresse professionnelle invalide : entre 5 et 255 caractères (rue, quartier, ville).";
        }
        return null;
    }

    private Mono<UserEntity> createProfile(UserEntity user, Session session, BusinessProfileRequest request,
                                           String tradeName) {
        return contactPhone(user, session, null)
                .flatMap(phone -> {
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("name", tradeName);
                    payload.put("businessId", "ER-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
                    putProfileFields(payload, user, phone.orElse(null), request);
                    return kernelPort.createBusinessActor(session, payload);
                })
                .flatMap(id -> {
                    log.info("[owner-onboarding] profil business actor {} créé pour le propriétaire {}",
                            id, user.getId());
                    return rememberBusinessActor(user, id);
                });
    }

    private Mono<UserEntity> updateProfile(UserEntity user, Session session, BusinessActorProfile existing,
                                           BusinessProfileRequest request, String tradeName) {
        return contactPhone(user, session, existing.contactPhone())
                .flatMap(phone -> {
                    // PUT /api/actors/me : ré-envoyer les champs existants avec les nouveaux.
                    Map<String, Object> payload = new HashMap<>();
                    payload.put("name", tradeName);
                    payload.put("businessId", existing.businessId() != null
                            ? existing.businessId()
                            : "ER-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
                    putIfText(payload, "niu", existing.niu());
                    putIfText(payload, "tradeRegistryNumber", existing.tradeRegistryNumber());
                    putIfText(payload, "businessAddress", existing.businessAddress());
                    putProfileFields(payload, user, phone.orElse(null), request);
                    return kernelPort.updateBusinessActor(session, payload);
                })
                .then(Mono.defer(() -> user.getKernelBusinessActorId() == null && existing.id() != null
                        ? rememberBusinessActor(user, existing.id())
                        : Mono.just(user)));
    }

    private void putProfileFields(Map<String, Object> payload, UserEntity user, String phone,
                                  BusinessProfileRequest request) {
        payload.put("role", "OWNER");
        payload.put("type", "BUSINESS");
        payload.put("isIndividual", OwnerKind.fromAccountType(user.getAccountType()) == OwnerKind.FREELANCE);
        payload.put("isActive", true);
        // Format international attendu par le Kernel (+237…).
        putIfText(payload, "contactPhone", PhoneNumbers.toE164OrRaw(phone));
        putIfText(payload, "niu", request.niu());
        putIfText(payload, "tradeRegistryNumber", request.rccm());
        putIfText(payload, "businessAddress", request.businessAddress());
    }

    /** Numéro vérifié : base locale, sinon profil existant, sinon compte Kernel. */
    private Mono<Optional<String>> contactPhone(UserEntity user, Session session, String existing) {
        if (trimToNull(user.getPhone()) != null) {
            return Mono.just(Optional.of(user.getPhone()));
        }
        if (trimToNull(existing) != null) {
            return Mono.just(Optional.of(existing));
        }
        return kernelPort.currentAccount(session)
                .map(account -> Optional.ofNullable(trimToNull(account.phoneNumber())))
                .onErrorReturn(Optional.empty())
                .defaultIfEmpty(Optional.empty());
    }

    private Mono<UserEntity> rememberBusinessActor(UserEntity user, String id) {
        try {
            user.setKernelBusinessActorId(UUID.fromString(id));
        } catch (IllegalArgumentException ex) {
            return Mono.just(user);
        }
        return userRepository.save(user).defaultIfEmpty(user);
    }

    // ------------------------------------------------------------------ organisation

    @Override
    public Mono<OrganizationCreationResponse> createOrganization(OnboardingOrganizationRequest request) {
        return kernelReady().then(currentOwner())
                .flatMap(user -> organizationService.create(user,
                        request != null ? request : new OnboardingOrganizationRequest(null, null)));
    }

    // ------------------------------------------------------------------ double authentification

    @Override
    public Mono<ChallengeResponse> requestMfaCode() {
        return kernelReady().then(currentOwner())
                .flatMap(user -> requireAccountLevel(user)
                        .flatMap(session -> kernelPort.enableMfa(session, "EMAIL"))
                        .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of(
                                409, "La double authentification est déjà activée.")))
                        .map(challenge -> {
                            challenges.put(user.getEmail(), Purpose.MFA, challenge.challengeToken(), null,
                                    challenge.expiresInSeconds());
                            log.info("[owner-onboarding] code MFA envoyé par email au propriétaire {}", user.getId());
                            return new ChallengeResponse(challenge.expiresInSeconds());
                        }));
    }

    @Override
    public Mono<OnboardingStatusResponse> confirmMfa(VerificationCodeRequest request) {
        String code = cleanCode(request);
        if (code == null) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, "Saisissez le code reçu."));
        }
        return kernelReady().then(currentOwner())
                .flatMap(user -> {
                    Optional<OnboardingChallengeStore.Challenge> challenge = challenges.get(user.getEmail(),
                            Purpose.MFA);
                    if (challenge.isEmpty()) {
                        return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, CODE_EXPIRED));
                    }
                    return requireAccountLevel(user)
                            .flatMap(session -> kernelPort.confirmMfa(session, challenge.get().token(), code))
                            .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of(
                                    400, CODE_INVALID, 422, CODE_INVALID, 404, CODE_EXPIRED)))
                            .then(Mono.defer(() -> {
                                challenges.markConfirmed(user.getEmail(), Purpose.MFA);
                                log.info("[owner-onboarding] double authentification activée pour le propriétaire {}",
                                        user.getId());
                                return statusOf(user);
                            }));
                });
    }

    // ------------------------------------------------------------------ utilitaires

    private Mono<Void> kernelReady() {
        return kernelProperties.isIntegrationEnabled()
                ? Mono.empty()
                : Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, OnboardingErrors.KERNEL_DISABLED));
    }

    private Mono<UserEntity> currentOwner() {
        return ReactiveSecurityContextHolder.getContext()
                .map(ctx -> ctx.getAuthentication().getName())
                .flatMap(userRepository::findByEmail)
                .switchIfEmpty(Mono.error(OnboardingErrors.sessionExpired()));
    }

    /** Jeton de l'espace système, exigé (jamais de jeton d'espace pour le profil ou le téléphone). */
    private Mono<Session> requireSystem(UserEntity user) {
        return sessions.system(user.getEmail())
                .flatMap(session -> session.map(Mono::just)
                        .orElseGet(() -> Mono.error(OnboardingErrors.sessionExpired())));
    }

    private Mono<Session> requireAccountLevel(UserEntity user) {
        return sessions.accountLevel(user.getEmail())
                .flatMap(session -> session.map(Mono::just)
                        .orElseGet(() -> Mono.error(OnboardingErrors.sessionExpired())));
    }

    private static String cleanCode(VerificationCodeRequest request) {
        if (request == null) {
            return null;
        }
        String code = trimToNull(request.code());
        return code != null ? code.replaceAll("\\s", "") : null;
    }

    private static void putIfText(Map<String, Object> payload, String key, String value) {
        String text = trimToNull(value);
        if (text != null) {
            payload.put(key, text);
        }
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
