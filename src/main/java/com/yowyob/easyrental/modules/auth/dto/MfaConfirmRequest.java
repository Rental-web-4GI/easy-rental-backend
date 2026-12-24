package com.yowyob.easyrental.modules.auth.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.NotBlank;

/**
 * MFA confirmation request for kernel login step 2.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
public record MfaConfirmRequest(
        @JsonAlias("mfaToken") @NotBlank String mfaToken,
        @NotBlank String code
) {
}
