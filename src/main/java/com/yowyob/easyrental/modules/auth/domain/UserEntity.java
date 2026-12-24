package com.yowyob.easyrental.modules.auth.domain;

import java.time.LocalDateTime;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Transient;
import org.springframework.data.domain.Persistable;
import org.springframework.data.relational.core.mapping.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.NonNull;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Table("users")
public class UserEntity implements Persistable<UUID> {
    @Id
    @NonNull
    private UUID id;
    private String firstname;
    private String lastname;
    private String fullname;
    private String email;
    /** Hash du mot de passe : jamais renvoyé dans une réponse JSON. */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String password;
    private String role;

    // Nouveaux champs Staff
    private UUID organizationId;
    private UUID agencyId;
    private UUID posteId;
    private String status;
    private LocalDateTime hiredAt;

    private UUID kernelUserId;
    private UUID kernelActorId;
    private UUID kernelClientId;

    /**
     * Identifiant de connexion Kernel effectif (username généré côté Kernel).
     * Différent de l'email affiché : c'est ce champ qui est envoyé à Kernel
     * lors du login. Vide pour les vieux comptes (fallback sur email).
     */
    private String kernelPrincipal;

    /**
     * Type de compte prévu pour l'organisation à créer (FREELANCE, COMPANY).
     * Set au signup freelance et lu au moment de la création effective de
     * l'organisation (à l'onboarding) pour appliquer le bon accountType.
     * Reste null pour les signups classiques (COMPANY par défaut).
     */
    private String accountType;

    /** Numéro de téléphone vérifié par SMS auprès du Kernel (inscription propriétaire). */
    private String phone;

    /**
     * Id du profil business actor du propriétaire dans le tenant système du Kernel
     * ({@code businessActorId} des créations d'organisation). Différent de {@code kernelActorId}.
     */
    private UUID kernelBusinessActorId;

    // Champ technique pour indiquer à R2DBC si c'est un INSERT ou UPDATE
    @Transient
    @Builder.Default
    @JsonIgnore
    private boolean isNewRecord = false;

    @Override
    @Transient
    public boolean isNew() {
        // Si isNewRecord est true OU si l'id est null, c'est un INSERT
        return isNewRecord || id == null;
    }
}
