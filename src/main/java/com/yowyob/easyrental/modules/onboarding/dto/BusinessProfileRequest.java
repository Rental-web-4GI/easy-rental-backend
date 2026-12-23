package com.yowyob.easyrental.modules.onboarding.dto;

/**
 * Profil professionnel : seul {@code trade_name} est obligatoire, les autres champs peuvent être
 * complétés plus tard (avant {@code profile_deadline}).
 */
public record BusinessProfileRequest(String tradeName, String niu, String rccm, String businessAddress) {
}
