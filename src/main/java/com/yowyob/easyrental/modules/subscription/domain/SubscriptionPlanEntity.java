package com.yowyob.easyrental.modules.subscription.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;

import java.math.BigDecimal;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("subscription_plans")
public class SubscriptionPlanEntity implements Persistable<UUID> {
    @Id
    private UUID id;
    private String name;
    private String description;
    private BigDecimal price;
    private Integer durationDays;
    private Integer maxVehicles;
    private Integer maxDrivers;
    private Integer maxAgencies;
    private Integer maxUsers;
    /**
     * Option obsolète : aucune règle ne la contrôle (pas de géorepérage dans l'application). Colonne gardée
     * (pas de migration), mais jamais exposée ni modifiable par l'API.
     */
    @Deprecated
    @JsonIgnore
    @Builder.Default
    private Boolean hasGeofencing = false;
    /**
     * Option obsolète : le chat de support est ouvert à tous les plans, rien ne la contrôle. Colonne gardée
     * (pas de migration), mais jamais exposée ni modifiable par l'API.
     */
    @Deprecated
    @JsonIgnore
    @Builder.Default
    private Boolean hasChat = false;
    // Target audience: COMPANY (multi-agences) or FREELANCE (individual)
    @Builder.Default
    private String targetType = "COMPANY";

    @Transient
    @Builder.Default
    @JsonIgnore
    private boolean isNewRecord = false;

    @Override
    @Transient
    public boolean isNew() {
        return isNewRecord || id == null;
    }
}