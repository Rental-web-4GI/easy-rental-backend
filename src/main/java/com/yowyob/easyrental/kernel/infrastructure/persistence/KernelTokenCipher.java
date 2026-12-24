package com.yowyob.easyrental.kernel.infrastructure.persistence;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Chiffrement au repos des jetons Kernel des propriétaires (AES-256-GCM, IV aléatoire de 96 bits).
 *
 * <p>Clé : dérivée (HMAC-SHA256, libellé dédié) de {@code kernel.owner-session.encryption-key} si
 * elle est définie, sinon de {@code jwt.secret}. Ce repli n'élargit pas la surface d'attaque : qui
 * détient {@code jwt.secret} peut déjà forger le JWT Rental d'un propriétaire et agir avec sa session
 * Kernel. Changer la clé rend les sessions persistées illisibles : elles sont alors effacées et les
 * propriétaires se reconnectent (comme après une rotation de {@code jwt.secret}).</p>
 *
 * <p>Format : {@code v1:} + Base64(IV ‖ texte chiffré ‖ tag). L'email sert de donnée associée : une
 * valeur recopiée sur la ligne d'un autre propriétaire ne se déchiffre pas.</p>
 */
@Component
public class KernelTokenCipher {

    private static final String PREFIX = "v1:";
    private static final String KEY_LABEL = "easy-rental/kernel-owner-session/v1";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public KernelTokenCipher(@Value("${kernel.owner-session.encryption-key:}") String dedicatedKey,
                             @Value("${jwt.secret}") String jwtSecret) {
        String material = dedicatedKey != null && !dedicatedKey.isBlank() ? dedicatedKey : jwtSecret;
        if (material == null || material.isBlank()) {
            throw new IllegalStateException("Aucune clé disponible pour chiffrer les sessions Kernel");
        }
        this.key = new SecretKeySpec(derive(material), "AES");
    }

    /** Chiffre {@code plain} ; {@code associated} (l'email) doit être identique au déchiffrement. */
    public String encrypt(String plain, String associated) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(associated.getBytes(StandardCharsets.UTF_8));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] out = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(encrypted, 0, out, iv.length, encrypted.length);
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Chiffrement de la session Kernel impossible", ex);
        }
    }

    /**
     * Déchiffre une valeur produite par {@link #encrypt}.
     *
     * @throws IllegalArgumentException valeur illisible (format inconnu, clé changée, donnée altérée)
     */
    public String decrypt(String stored, String associated) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new IllegalArgumentException("format de jeton chiffré inconnu");
        }
        try {
            byte[] raw = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (raw.length <= IV_BYTES) {
                throw new IllegalArgumentException("jeton chiffré tronqué");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, Arrays.copyOf(raw, IV_BYTES)));
            cipher.updateAAD(associated.getBytes(StandardCharsets.UTF_8));
            byte[] plain = cipher.doFinal(raw, IV_BYTES, raw.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalArgumentException("jeton chiffré illisible", ex);
        }
    }

    private static byte[] derive(String material) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(material.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(KEY_LABEL.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Dérivation de la clé de session Kernel impossible", ex);
        }
    }
}
