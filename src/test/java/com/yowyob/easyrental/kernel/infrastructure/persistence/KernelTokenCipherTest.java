package com.yowyob.easyrental.kernel.infrastructure.persistence;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Chiffrement au repos des refresh tokens Kernel.
 */
class KernelTokenCipherTest {

    private final KernelTokenCipher cipher = new KernelTokenCipher("", "jwt-secret-de-test");

    @Test
    void allerRetour_etTexteChiffreSansLeJetonEnClair() {
        String stored = cipher.encrypt("refresh-token-secret", "owner@kmer-auto.cm");

        assertThat(stored).startsWith("v1:").doesNotContain("refresh-token-secret");
        assertThat(cipher.encrypt("refresh-token-secret", "owner@kmer-auto.cm")).isNotEqualTo(stored);
        assertThat(cipher.decrypt(stored, "owner@kmer-auto.cm")).isEqualTo("refresh-token-secret");
    }

    @Test
    void autreEmailOuAutreCle_illisible() {
        String stored = cipher.encrypt("refresh-token-secret", "owner@kmer-auto.cm");

        assertThatThrownBy(() -> cipher.decrypt(stored, "autre@kmer-auto.cm"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new KernelTokenCipher("cle-dediee", "jwt-secret-de-test")
                .decrypt(stored, "owner@kmer-auto.cm"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.decrypt("en-clair", "owner@kmer-auto.cm"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
