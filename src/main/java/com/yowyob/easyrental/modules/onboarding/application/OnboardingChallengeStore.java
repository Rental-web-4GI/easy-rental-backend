package com.yowyob.easyrental.modules.onboarding.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Défis OTP en cours (code SMS du téléphone, code email du MFA), en mémoire et par utilisateur.
 * Le {@code challengeToken} Kernel ne quitte jamais le serveur et n'est jamais journalisé.
 *
 * <p>Garde aussi, une heure, la trace d'une confirmation réussie : si le Kernel ne répond pas au
 * calcul de l'état juste après, l'étape n'est pas redemandée.</p>
 */
@Component
public class OnboardingChallengeStore {

    /** Nature du défi. */
    public enum Purpose {
        PHONE,
        MFA
    }

    static final Duration CONFIRMATION_MEMORY = Duration.ofHours(1);

    /**
     * Défi en attente.
     *
     * @param token     challengeToken Kernel
     * @param phone     numéro concerné (défi téléphone), sinon {@code null}
     * @param expiresAt fin de validité
     */
    public record Challenge(String token, String phone, Instant expiresAt) {
        @Override
        public String toString() {
            return "Challenge[expiresAt=" + expiresAt + "]";
        }
    }

    private final Clock clock;
    private final Map<String, Challenge> challenges = new ConcurrentHashMap<>();
    private final Map<String, Instant> confirmations = new ConcurrentHashMap<>();

    @Autowired
    public OnboardingChallengeStore() {
        this(Clock.systemUTC());
    }

    OnboardingChallengeStore(Clock clock) {
        this.clock = clock;
    }

    public void put(String email, Purpose purpose, String token, String phone, long ttlSeconds) {
        purgeExpired();
        challenges.put(key(email, purpose), new Challenge(token, phone, clock.instant().plusSeconds(ttlSeconds)));
    }

    /** Défi non expiré (sans le consommer : un code mal saisi peut être corrigé). */
    public Optional<Challenge> get(String email, Purpose purpose) {
        String key = key(email, purpose);
        Challenge challenge = challenges.get(key);
        if (challenge == null) {
            return Optional.empty();
        }
        if (!challenge.expiresAt().isAfter(clock.instant())) {
            challenges.remove(key);
            return Optional.empty();
        }
        return Optional.of(challenge);
    }

    public boolean isPending(String email, Purpose purpose) {
        return get(email, purpose).isPresent();
    }

    /** Défi réussi : le retire et mémorise la confirmation. */
    public void markConfirmed(String email, Purpose purpose) {
        String key = key(email, purpose);
        challenges.remove(key);
        confirmations.put(key, clock.instant().plus(CONFIRMATION_MEMORY));
    }

    public boolean recentlyConfirmed(String email, Purpose purpose) {
        Instant until = confirmations.get(key(email, purpose));
        return until != null && until.isAfter(clock.instant());
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        challenges.values().removeIf(challenge -> !challenge.expiresAt().isAfter(now));
        confirmations.values().removeIf(until -> !until.isAfter(now));
    }

    private static String key(String email, Purpose purpose) {
        return purpose + ":" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
    }
}
