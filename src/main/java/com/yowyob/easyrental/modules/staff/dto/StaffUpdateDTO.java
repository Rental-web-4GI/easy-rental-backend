package com.yowyob.easyrental.modules.staff.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.util.UUID;

/**
 * Modification d'un employé. Le JSON attendu est en snake_case ({@code agency_id}, {@code poste_id}) ;
 * les alias camelCase sont acceptés pour les anciens clients qui les envoyaient tels quels.
 */
public record StaffUpdateDTO(
    String firstname,
    String lastname,
    @JsonAlias("agencyId") UUID agencyId,
    @JsonAlias("posteId") UUID posteId,
    String status
) {}
