package com.bench.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

@Component
class CredentialVault {
    private static final byte[] VERIFIER_CONTEXT = "STRESSAR credential vault v1".getBytes(StandardCharsets.UTF_8);
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    CredentialVault(@Value("${stressar.credentials.master-key:}") String configuredKey) {
        if (configuredKey.isEmpty()) {
            key = null;
        } else {
            byte[] decoded;
            try {
                decoded = Base64.getDecoder().decode(configuredKey);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Credential master key must be base64-encoded 32-byte random key");
            }
            if (decoded.length != 32) {
                java.util.Arrays.fill(decoded, (byte) 0);
                throw new IllegalStateException("Credential master key must be base64-encoded 32-byte random key");
            }
            key = new SecretKeySpec(decoded, "AES");
            java.util.Arrays.fill(decoded, (byte) 0);
        }
    }

    boolean available() { return key != null; }
    record Sealed(byte[] nonce, byte[] ciphertext) {}

    byte[] verifier() {
        requireKey();
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            return mac.doFinal(VERIFIER_CONTEXT);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Credential key verification unavailable", e);
        }
    }

    Sealed seal(UUID machine, String kind, byte[] plaintext) {
        requireKey();
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(associatedData(machine, kind));
            return new Sealed(nonce, cipher.doFinal(plaintext));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Credential encryption failed", e);
        }
    }

    byte[] open(UUID machine, String kind, Sealed sealed) throws GeneralSecurityException {
        requireKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, sealed.nonce()));
        cipher.updateAAD(associatedData(machine, kind));
        return cipher.doFinal(sealed.ciphertext());
    }

    private void requireKey() {
        if (key == null) throw new IllegalStateException("Credential master key is not configured");
    }

    private byte[] associatedData(UUID machine, String kind) {
        return (machine.toString() + "\0" + kind).getBytes(StandardCharsets.UTF_8);
    }
}
