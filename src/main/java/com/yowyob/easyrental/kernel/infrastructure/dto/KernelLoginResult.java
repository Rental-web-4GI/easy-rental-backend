package com.yowyob.easyrental.kernel.infrastructure.dto;

/**
 * Result of a kernel login attempt.
 *
 * <p>{@code refreshToken}, {@code username} et {@code email} sont renseignés quand le Kernel
 * les renvoie (login, select-context, confirmation MFA) ; ils peuvent être {@code null}.</p>
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
public record KernelLoginResult(
        boolean mfaRequired,
        String accessToken,
        String mfaToken,
        String mfaChannel,
        String refreshToken,
        String username,
        String email
) {

    public static KernelLoginResult authenticated(String accessToken) {
        return new KernelLoginResult(false, accessToken, null, null, null, null, null);
    }

    public static KernelLoginResult authenticated(
            String accessToken, String refreshToken, String username, String email) {
        return new KernelLoginResult(false, accessToken, null, null, refreshToken, username, email);
    }

    public static KernelLoginResult mfaRequired(String mfaToken, String channel) {
        return new KernelLoginResult(true, null, mfaToken, channel, null, null, null);
    }

    /** Jamais de jeton dans les journaux. */
    @Override
    public String toString() {
        return "KernelLoginResult[mfaRequired=" + mfaRequired + ", mfaChannel=" + mfaChannel
                + ", username=" + username + "]";
    }
}
