package com.yowyob.easyrental.modules.onboarding.domain;

/**
 * Échec d'un appel Kernel de l'inscription propriétaire. Ne porte que le code HTTP et le code
 * d'erreur Kernel ({@code errorCode}) : jamais le corps de réponse, qui peut contenir des jetons
 * ou des codes ({@code codePreview}).
 *
 * <p>{@code httpStatus = 0} : pas de réponse (délai dépassé ou Kernel injoignable).</p>
 */
public class KernelCallException extends RuntimeException {

    private final String operation;
    private final int httpStatus;
    private final String errorCode;

    public KernelCallException(String operation, int httpStatus, String errorCode) {
        super("KERNEL_" + operation + "_FAILED: HTTP " + httpStatus + (errorCode != null ? " " + errorCode : ""));
        this.operation = operation;
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public String operation() {
        return operation;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String errorCode() {
        return errorCode;
    }

    /** Pas de réponse du Kernel (délai dépassé). */
    public boolean isTimeout() {
        return httpStatus == 0 && "TIMEOUT".equals(errorCode);
    }

    /** Le code d'erreur Kernel contient l'un de ces fragments (insensible à la casse). */
    public boolean errorCodeContains(String... fragments) {
        if (errorCode == null) {
            return false;
        }
        String upper = errorCode.toUpperCase(java.util.Locale.ROOT);
        for (String fragment : fragments) {
            if (upper.contains(fragment)) {
                return true;
            }
        }
        return false;
    }
}
