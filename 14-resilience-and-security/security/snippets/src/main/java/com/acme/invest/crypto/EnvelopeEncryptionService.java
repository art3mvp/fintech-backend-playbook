package com.acme.invest.crypto;

import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.DataKeySpec;
import software.amazon.awssdk.services.kms.model.DecryptRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyRequest;
import software.amazon.awssdk.services.kms.model.GenerateDataKeyResponse;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Envelope encryption of a sensitive field (e.g. a customer's tax identification number) with AWS KMS (SDK v2).
 *
 *   1. KMS GenerateDataKey -> a fresh 256-bit data key, returned twice: plaintext and encrypted under the KMS key.
 *   2. Encrypt the data locally with AES-GCM using the plaintext data key; then wipe that key from memory.
 *   3. Store ciphertext + IV + ENCRYPTED data key together. The KMS key itself never leaves KMS.
 *   To decrypt: KMS Decrypt the data key (IAM-authorised, CloudTrail-logged), then AES-GCM decrypt locally.
 *
 * Why not KMS Encrypt directly: it is limited to small payloads (4096 bytes for symmetric keys), every operation
 * is a network call with a request quota, and you pay per request. Envelope encryption does bulk crypto locally.
 *
 * Encryption context: non-secret key/value pairs bound to the ciphertext. KMS refuses to decrypt if the context
 * differs, it appears in CloudTrail, and IAM policies can condition on it (see iam/order-service-kms-policy.json).
 * We also use it as AES-GCM AAD, so a ciphertext copied onto another customer's row fails to decrypt.
 *
 * Production notes: the AWS Encryption SDK implements this format (plus data-key caching and key commitment)
 * and is usually the better choice than hand-rolling. This class shows the mechanics you must be able to explain.
 */
public class EnvelopeEncryptionService {

    private static final String AES_GCM = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;       // 96-bit IV: the recommended size for GCM
    private static final int TAG_BITS = 128;

    private final KmsClient kms;
    private final String kmsKeyArn;
    private final SecureRandom random = new SecureRandom();

    public EnvelopeEncryptionService(KmsClient kms, String kmsKeyArn) {
        this.kms = kms;
        this.kmsKeyArn = kmsKeyArn;
    }

    /** Everything needed to decrypt later, except access to KMS. Stored as columns or one serialised blob. */
    public record EncryptedValue(byte[] encryptedDataKey, byte[] iv, byte[] ciphertext, String kmsKeyArn) { }

    public EncryptedValue encrypt(byte[] plaintext, Map<String, String> context) {
        GenerateDataKeyResponse dataKey = kms.generateDataKey(GenerateDataKeyRequest.builder()
                .keyId(kmsKeyArn)
                .keySpec(DataKeySpec.AES_256)
                .encryptionContext(context)
                .build());

        byte[] keyBytes = dataKey.plaintext().asByteArray();
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);                         // never reuse an IV with the same key in GCM
            Cipher cipher = Cipher.getInstance(AES_GCM);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(context));
            byte[] ciphertext = cipher.doFinal(plaintext);
            return new EncryptedValue(dataKey.ciphertextBlob().asByteArray(), iv, ciphertext, kmsKeyArn);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("local encryption failed", e);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);              // best effort: shorten the plaintext key's life in memory
        }
    }

    public byte[] decrypt(EncryptedValue value, Map<String, String> context) {
        byte[] keyBytes = kms.decrypt(DecryptRequest.builder()
                        .keyId(value.kmsKeyArn())         // pin the expected key: do not trust whatever the blob says
                        .ciphertextBlob(SdkBytes.fromByteArray(value.encryptedDataKey()))
                        .encryptionContext(context)      // must match exactly, or KMS rejects the call
                        .build())
                .plaintext().asByteArray();
        try {
            Cipher cipher = Cipher.getInstance(AES_GCM);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes, "AES"), new GCMParameterSpec(TAG_BITS, value.iv()));
            cipher.updateAAD(aad(context));
            return cipher.doFinal(value.ciphertext());   // AEADBadTagException if ciphertext, IV or AAD was tampered with
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("decryption failed (tampered data or wrong context)", e);
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    /** Deterministic serialisation of the context so encrypt and decrypt compute identical AAD. */
    private static byte[] aad(Map<String, String> context) {
        return new TreeMap<>(context).entrySet().stream()
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"))
                .getBytes(StandardCharsets.UTF_8);
    }
}
