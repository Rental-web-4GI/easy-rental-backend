package com.yowyob.easyrental.modules.onboarding.dto;

/** Code reçu par SMS ou par email : {@code { "code": "123456" }}. */
public record VerificationCodeRequest(String code) {

    @Override
    public String toString() {
        return "VerificationCodeRequest[code=***]";
    }
}
