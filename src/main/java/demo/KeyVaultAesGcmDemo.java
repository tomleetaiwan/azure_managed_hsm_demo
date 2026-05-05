package demo;

import com.azure.identity.DefaultAzureCredential;
import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.security.keyvault.keys.KeyClient;
import com.azure.security.keyvault.keys.KeyClientBuilder;
import com.azure.security.keyvault.keys.cryptography.CryptographyClient;
import com.azure.security.keyvault.keys.cryptography.CryptographyClientBuilder;
import com.azure.security.keyvault.keys.cryptography.models.DecryptParameters;
import com.azure.security.keyvault.keys.cryptography.models.DecryptResult;
import com.azure.security.keyvault.keys.cryptography.models.EncryptParameters;
import com.azure.security.keyvault.keys.cryptography.models.EncryptResult;
import com.azure.security.keyvault.keys.cryptography.models.EncryptionAlgorithm;
import com.azure.security.keyvault.keys.models.CreateOctKeyOptions;
import com.azure.security.keyvault.keys.models.KeyOperation;
import com.azure.security.keyvault.keys.models.KeyVaultKey;
import com.azure.core.util.Context;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

public class KeyVaultAesGcmDemo {
    public static void main(String[] args) {
        String vaultUrl = requireEnv("KEY_VAULT_URL");

        DefaultAzureCredential credential = new DefaultAzureCredentialBuilder().build();

        KeyClient keyClient = new KeyClientBuilder()
            .vaultUrl(vaultUrl)
            .credential(credential)
            .buildClient();

        String keyName = "aes256gcm-demo-" + UUID.randomUUID().toString().substring(0, 8);
        KeyVaultKey key = keyClient.createOctKey(new CreateOctKeyOptions(keyName)
            .setKeySize(256)
            .setKeyOperations(KeyOperation.ENCRYPT, KeyOperation.DECRYPT));

        CryptographyClient cryptoClient = new CryptographyClientBuilder()
            .keyIdentifier(key.getId())
            .credential(credential)
            .buildClient();

        // 需要加密之明文內容            
        byte[] plaintext = "Hello from Azure Key Vault Managed HSM AES-256-GCM".getBytes(StandardCharsets.UTF_8);

        // ── 方式一：簡單寫法（無 Additional Authenticated Data） ─────────────
        System.out.println("=== Method 1: Simple (without Additional Authenticated Data) ===");
        // EncryptParameters 寫法的簡化版本，適用於不使用 Additional Authenticated Data 的情境
        EncryptResult encrypted1 = cryptoClient.encrypt(EncryptionAlgorithm.A256GCM, plaintext);
        // DecryptParameters 寫法的簡化版本，適用於不使用 Additional Authenticated Data 的情境
        DecryptResult decrypted1 = cryptoClient.decrypt(
            DecryptParameters.createA256GcmParameters(
                encrypted1.getCipherText(),
                encrypted1.getIv(),
                encrypted1.getAuthenticationTag(),
                null),   // 無 Additional Authenticated Data
            Context.NONE);

        System.out.println("Key id       : " + key.getId());
        System.out.println("IV           : " + Base64.getEncoder().encodeToString(encrypted1.getIv()));
        System.out.println("Ciphertext   : " + Base64.getEncoder().encodeToString(encrypted1.getCipherText()));
        System.out.println("Auth tag     : " + Base64.getEncoder().encodeToString(encrypted1.getAuthenticationTag()));
        System.out.println("Plaintext OK : " + Arrays.equals(plaintext, decrypted1.getPlainText()));
        System.out.println("Decrypted    : " + new String(decrypted1.getPlainText(), StandardCharsets.UTF_8));

        // ── 方式二：EncryptParameters 寫法（含 Additional Authenticated Data） ─
        System.out.println("\n=== Method 2: EncryptParameters (with Additional Authenticated Data) ===");
        byte[] additionalAuthenticatedData = "demo-aad".getBytes(StandardCharsets.UTF_8);

        // EncryptParameters 寫法，適用於需要使用 Additional Authenticated Data 的情境
        EncryptResult encrypted2 = cryptoClient.encrypt(
            EncryptParameters.createA256GcmParameters(plaintext, additionalAuthenticatedData),
            Context.NONE);

        // DecryptParameters 寫法，適用於需要使用 Additional Authenticated Data 的情境    
        DecryptResult decrypted2 = cryptoClient.decrypt(
            DecryptParameters.createA256GcmParameters(
                encrypted2.getCipherText(),
                encrypted2.getIv(),
                encrypted2.getAuthenticationTag(),
                additionalAuthenticatedData),   // 解密時必須傳入相同的 Additional Authenticated Data
            Context.NONE);

        System.out.println("Key id       : " + key.getId());
        System.out.println("IV           : " + Base64.getEncoder().encodeToString(encrypted2.getIv()));
        System.out.println("Ciphertext   : " + Base64.getEncoder().encodeToString(encrypted2.getCipherText()));
        System.out.println("Auth tag     : " + Base64.getEncoder().encodeToString(encrypted2.getAuthenticationTag()));
        System.out.println("Plaintext OK : " + Arrays.equals(plaintext, decrypted2.getPlainText()));
        System.out.println("Decrypted    : " + new String(decrypted2.getPlainText(), StandardCharsets.UTF_8));
    }

    private static String requireEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable: " + name);
        }
        return value;
    }
}