package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelUsernameGenerator;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.OwnerKind;
import com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerSignupUseCase;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpCommand;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpResult;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Inscription d'un propriétaire : sign-up Kernel (compte BUSINESS dans le tenant système) puis
 * utilisateur local (rôle ORGANIZATION, {@code kernel_principal} = identifiant retenu par le Kernel,
 * {@code account_type} selon le type déclaré).
 *
 * <p>Aucune organisation n'est créée ici : elle le sera à l'étape « Organisation » de l'assistant,
 * avec le plan par défaut du type déclaré.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OwnerSignupUseCaseImpl implements OwnerSignupUseCase {

    static final String EMAIL_VERIFICATION_REQUIRED = "EMAIL_VERIFICATION_REQUIRED";
    /** Essais supplémentaires avec un identifiant suffixé quand le Kernel répond 409. */
    static final int MAX_USERNAME_RETRIES = 2;
    private static final int MAX_USERNAME_LENGTH = 32;
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final String PASSWORD_RULE = "Le mot de passe doit contenir au moins 10 caractères, "
            + "dont une majuscule, une minuscule, un chiffre et un symbole.";

    private final OwnerOnboardingKernelPort kernelPort;
    private final UserRepositoryPort userRepository;
    private final KernelClientProperties kernelProperties;

    @Override
    public Mono<OwnerSignupResponse> signup(OwnerSignupRequest request) {
        if (!kernelProperties.isIntegrationEnabled()) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, OnboardingErrors.KERNEL_DISABLED));
        }
        OwnerKind kind;
        try {
            kind = validate(request);
        } catch (IllegalArgumentException ex) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST, ex.getMessage()));
        }
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        String firstName = request.firstName().trim();
        String lastName = request.lastName().trim();
        return userRepository.findByEmail(email)
                .flatMap(existing -> isPendingKernelSignup(existing)
                        ? signUpOnKernel(existing, email, firstName, lastName, kind, request.password())
                        : Mono.<OwnerSignupResponse>error(OnboardingErrors.of(HttpStatus.CONFLICT,
                                "Un compte existe déjà avec cet email. Connectez-vous.")))
                .switchIfEmpty(Mono.defer(
                        () -> signUpOnKernel(null, email, firstName, lastName, kind, request.password())));
    }

    /**
     * Inscription restée en attente : le Kernel n'avait pas répondu à temps (utilisateur local créé
     * sans identifiant Kernel, sans mot de passe local, sans organisation). On renvoie alors la demande
     * au Kernel au lieu de bloquer l'email : soit il crée le compte, soit il répond 409 (compte déjà
     * créé, email de vérification à valider).
     */
    static boolean isPendingKernelSignup(UserEntity user) {
        return user != null
                && "ORGANIZATION".equals(user.getRole())
                && user.getKernelUserId() == null
                && user.getPassword() == null
                && user.getOrganizationId() == null;
    }

    private Mono<OwnerSignupResponse> signUpOnKernel(UserEntity pending, String email, String firstName,
                                                     String lastName, OwnerKind kind, String password) {
        String base = KernelUsernameGenerator.sanitize(firstName + "." + lastName);
        return attemptSignUp(pending, email, firstName, lastName, kind, password, base, base, 0);
    }

    /**
     * Le Kernel répond 409 aussi bien pour un email que pour un identifiant déjà pris (deux personnes
     * nommées « Jean Dupont », ou un même nom réutilisé pour un second compte de test). Sur 409, on
     * réessaie avec un identifiant suffixé ; si un identifiant neuf est encore refusé, c'est l'email.
     */
    private Mono<OwnerSignupResponse> attemptSignUp(UserEntity pending, String email, String firstName,
                                                    String lastName, OwnerKind kind, String password,
                                                    String base, String username, int retry) {
        SignUpCommand command = new SignUpCommand(firstName, lastName, username, email, password);
        return kernelPort.signUp(command)
                .flatMap(result -> saveLocalOwner(pending, email, firstName, lastName, kind, result, username)
                        .thenReturn(toResponse(result, username)))
                .onErrorResume(KernelCallException.class, ex -> {
                    if (ex.httpStatus() == 409 && retry < MAX_USERNAME_RETRIES) {
                        String next = withSuffix(base);
                        log.info("[owner-signup] identifiant refusé (409), nouvel essai avec un suffixe");
                        return attemptSignUp(pending, email, firstName, lastName, kind, password, base, next,
                                retry + 1);
                    }
                    return onSignUpFailure(ex, pending, email, firstName, lastName, kind, username);
                });
    }

    /** {@code passo.bryan} → {@code passo.bryan482} (3 chiffres, longueur maximale Kernel respectée). */
    static String withSuffix(String base) {
        String suffix = String.valueOf(java.util.concurrent.ThreadLocalRandom.current().nextInt(100, 1000));
        String head = base.length() > MAX_USERNAME_LENGTH - suffix.length()
                ? base.substring(0, MAX_USERNAME_LENGTH - suffix.length())
                : base;
        return head + suffix;
    }

    /**
     * Valide le formulaire (mêmes règles que le Kernel pour le mot de passe).
     *
     * @throws IllegalArgumentException message pour l'utilisateur
     */
    static OwnerKind validate(OwnerSignupRequest request) {
        if (request == null || isBlank(request.firstName()) || isBlank(request.lastName())) {
            throw new IllegalArgumentException("Le prénom et le nom sont obligatoires.");
        }
        if (isBlank(request.email()) || !EMAIL.matcher(request.email().trim()).matches()) {
            throw new IllegalArgumentException("Adresse email invalide.");
        }
        if (!isStrongPassword(request.password())) {
            throw new IllegalArgumentException(PASSWORD_RULE);
        }
        try {
            return OwnerKind.parse(request.kind());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Type de compte invalide : ORGANIZATION ou FREELANCE.");
        }
    }

    static boolean isStrongPassword(String password) {
        if (password == null || password.length() < 10) {
            return false;
        }
        boolean upper = password.chars().anyMatch(Character::isUpperCase);
        boolean lower = password.chars().anyMatch(Character::isLowerCase);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        boolean symbol = password.chars().anyMatch(c -> !Character.isLetterOrDigit(c) && !Character.isWhitespace(c));
        return upper && lower && digit && symbol;
    }

    private Mono<UserEntity> saveLocalOwner(UserEntity pending, String email, String firstName, String lastName,
                                            OwnerKind kind, SignUpResult result, String suggestedUsername) {
        UserEntity user = UserEntity.builder()
                .id(pending != null ? pending.getId() : UUID.randomUUID())
                .email(email)
                .firstname(firstName)
                .lastname(lastName)
                .fullname((firstName + " " + lastName).trim())
                .role("ORGANIZATION")
                .kernelUserId(result != null ? parseUuid(result.kernelUserId()) : null)
                .kernelPrincipal(result != null && result.username() != null ? result.username() : suggestedUsername)
                .accountType(kind.accountType())
                .hiredAt(pending != null && pending.getHiredAt() != null ? pending.getHiredAt() : LocalDateTime.now())
                .isNewRecord(pending == null)
                .build();
        return userRepository.save(Objects.requireNonNull(user))
                .doOnNext(saved -> log.info("[owner-signup] propriétaire {} inscrit ({}), vérification email requise",
                        saved.getId(), kind));
    }

    private static OwnerSignupResponse toResponse(SignUpResult result, String suggestedUsername) {
        String username = result.username() != null ? result.username() : suggestedUsername;
        String status = result.status() != null ? result.status() : EMAIL_VERIFICATION_REQUIRED;
        return new OwnerSignupResponse(username, result.yowyobEmail(), status);
    }

    private Mono<OwnerSignupResponse> onSignUpFailure(KernelCallException ex, UserEntity pending, String email,
                                                      String firstName, String lastName, OwnerKind kind,
                                                      String suggested) {
        if (ex.isTimeout()) {
            // Le Kernel a pu créer le compte sans répondre à temps (envoi d'email) : l'utilisateur local
            // est créé pour que la connexion après vérification arrive bien sur l'assistant propriétaire.
            return saveLocalOwner(pending, email, firstName, lastName, kind, null, suggested)
                    .then(Mono.error(OnboardingErrors.of(HttpStatus.GATEWAY_TIMEOUT,
                            "L'inscription prend plus de temps que prévu. Si vous recevez l'email de "
                                    + "vérification, cliquez sur le lien puis connectez-vous ; sinon réessayez.")));
        }
        if (pending != null && ex.httpStatus() == 409) {
            // Le premier envoi avait bien créé le compte Kernel : il ne reste qu'à valider l'email.
            return Mono.error(OnboardingErrors.of(HttpStatus.CONFLICT,
                    "Votre compte Yowyob est déjà créé. Ouvrez l'email de vérification envoyé par Yowyob "
                            + "(pensez aux spams), cliquez sur le lien, puis connectez-vous avec cet email "
                            + "et votre mot de passe."));
        }
        return Mono.error(OnboardingErrors.map(ex, Map.of(
                409, "Un compte Yowyob existe déjà avec cet email. Connectez-vous ou utilisez un autre email.",
                400, "Inscription refusée par Yowyob : vérifiez vos informations. " + PASSWORD_RULE)));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
