package com.yowyob.easyrental.modules.onboarding.domain;

import java.util.Locale;

/**
 * Type de propriétaire déclaré à l'inscription. Il ne fait que choisir le plan par défaut
 * (FREE ou FREELANCE_FREE) : ce sont les limites du plan qui comptent, pas la déclaration.
 *
 * <p>Mémorisé dans {@code users.account_type} avec la convention existante
 * ({@code COMPANY} / {@code FREELANCE}).</p>
 */
public enum OwnerKind {
    ORGANIZATION("COMPANY"),
    FREELANCE("FREELANCE");

    private final String accountType;

    OwnerKind(String accountType) {
        this.accountType = accountType;
    }

    /** Valeur stockée dans {@code users.account_type} et {@code organizations.account_type}. */
    public String accountType() {
        return accountType;
    }

    /** Lit le type déclaré dans une requête ({@code null} ou vide → ORGANIZATION). */
    public static OwnerKind parse(String value) {
        if (value == null || value.isBlank()) {
            return ORGANIZATION;
        }
        return OwnerKind.valueOf(value.trim().toUpperCase(Locale.ROOT));
    }

    /** Type d'un utilisateur à partir de {@code users.account_type}. */
    public static OwnerKind fromAccountType(String accountType) {
        return "FREELANCE".equalsIgnoreCase(accountType) ? FREELANCE : ORGANIZATION;
    }
}
