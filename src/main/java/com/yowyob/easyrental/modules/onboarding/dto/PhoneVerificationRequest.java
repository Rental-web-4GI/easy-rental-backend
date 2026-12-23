package com.yowyob.easyrental.modules.onboarding.dto;

/** Demande de code SMS : {@code { "phone": "+2376XXXXXXXX" }}. */
public record PhoneVerificationRequest(String phone) {

    @Override
    public String toString() {
        return "PhoneVerificationRequest[phone=***]";
    }
}
