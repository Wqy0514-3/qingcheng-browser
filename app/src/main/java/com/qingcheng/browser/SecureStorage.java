package com.qingcheng.browser;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.UnrecoverableKeyException;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 敏感数据的本地加密存储（v1.1.0 安全整改新增）。
 *
 * 以前 FormBook 只是把密码做了一次异或 + Base64 —— 那只防"备份文件里直接看见明文"，
 * 拿到文件就能原样还原。这里换成正经的加密：
 *
 *   1. 密钥由 Android Keystore 生成和保管，密钥本身不出安全硬件/系统密钥库，
 *      也不在 App 的存储文件里、不参与系统备份；
 *   2. 加密算法 AES-256-GCM（带完整性校验：密文被改一个字节就解不开）；
 *   3. 每次加密由 Cipher 生成一个独立的随机 IV（12 字节），和密文拼在一起存：
 *          "v2:" + Base64( IV(12字节) + 密文 + GCM tag(16字节) )
 *   4. 解密失败会明确区分「密钥失效/不存在」和「数据损坏」，交给调用方提示用户，
 *      绝不悄悄当成"没有数据"清掉。
 */
public final class SecureStorage {

    /** 存储值前缀：带这个前缀的才是新格式密文 */
    public static final String PREFIX = "v2:";

    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String KEY_ALIAS = "qc_forms_aes_key";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private SecureStorage() {
    }

    /** 加密 / 解密失败。keyInvalid 为 true 表示密钥失效或不存在，false 表示数据损坏等其它原因 */
    public static final class StorageException extends Exception {
        public final boolean keyInvalid;

        StorageException(String message, boolean keyInvalid, Throwable cause) {
            super(message, cause);
            this.keyInvalid = keyInvalid;
        }
    }

    /** 加密一段文本，返回带 "v2:" 前缀的密文串 */
    public static String encrypt(String plaintext) throws StorageException {
        if (plaintext == null) {
            plaintext = "";
        }
        try {
            SecretKey key = getOrCreateKey();
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key);
            // Android 的 GCM Cipher 在 init 时自动生成 12 字节随机 IV，每次都不一样
            byte[] iv = cipher.getIV();
            byte[] body = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            if (iv == null || iv.length != IV_LENGTH) {
                throw new StorageException("加密失败：IV 异常", false, null);
            }
            byte[] out = new byte[iv.length + body.length];
            System.arraycopy(iv, 0, out, 0, iv.length);
            System.arraycopy(body, 0, out, iv.length, body.length);
            return PREFIX + Base64.encodeToString(out, Base64.NO_WRAP);
        } catch (StorageException e) {
            throw e;
        } catch (Throwable t) {
            throw new StorageException("加密失败", isKeyProblem(t), t);
        }
    }

    /**
     * 解密 {@link #encrypt(String)} 产出的密文串。
     * 只使用已存在的密钥，不会在密钥丢失时偷偷新建一把（那样只会得到一把解不开旧数据的钥匙）。
     */
    public static String decrypt(String stored) throws StorageException {
        if (stored == null || !stored.startsWith(PREFIX)) {
            throw new StorageException("密文格式不正确", false, null);
        }
        byte[] all;
        try {
            all = Base64.decode(stored.substring(PREFIX.length()), Base64.NO_WRAP);
        } catch (Throwable t) {
            throw new StorageException("密文格式不正确", false, t);
        }
        if (all == null || all.length < IV_LENGTH + TAG_BITS / 8) {
            throw new StorageException("密文长度不正确", false, null);
        }
        try {
            SecretKey key = getExistingKey();
            if (key == null) {
                // 密钥不在了（例如只恢复了数据文件、或者系统清空了密钥库）
                throw new StorageException("加密密钥不存在或已失效", true, null);
            }
            GCMParameterSpec spec = new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, spec);
            byte[] plain = cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (StorageException e) {
            throw e;
        } catch (Throwable t) {
            throw new StorageException(isKeyProblem(t) ? "加密密钥不存在或已失效" : "数据已损坏，无法解密",
                    isKeyProblem(t), t);
        }
    }

    // ------------------------------------------------------------
    //  Android Keystore 密钥管理
    // ------------------------------------------------------------

    private static SecretKey getExistingKey() throws Exception {
        KeyStore ks = KeyStore.getInstance(KEYSTORE);
        ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            return null;
        }
        KeyStore.Entry entry = ks.getEntry(KEY_ALIAS, null);
        if (entry instanceof KeyStore.SecretKeyEntry) {
            return ((KeyStore.SecretKeyEntry) entry).getSecretKey();
        }
        return null;
    }

    private static SecretKey getOrCreateKey() throws Exception {
        try {
            SecretKey existing = getExistingKey();
            if (existing != null) {
                return existing;
            }
        } catch (UnrecoverableKeyException | KeyStoreException e) {
            // 已有密钥已经损坏/失效：删掉它再重新生成一把（旧密文本来就解不开了，
            // 但这次是新保存的数据，应该能正常加密）
            try {
                KeyStore ks = KeyStore.getInstance(KEYSTORE);
                ks.load(null);
                if (ks.containsAlias(KEY_ALIAS)) {
                    ks.deleteEntry(KEY_ALIAS);
                }
            } catch (Throwable ignored) {
            }
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        KeyGenParameterSpec spec = new KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .build();
        generator.init(spec);
        return generator.generateKey();
    }

    /** 判断异常链里是不是"密钥失效 / 丢失"这一类问题 */
    private static boolean isKeyProblem(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 8) {
            if (cur instanceof KeyPermanentlyInvalidatedException
                    || cur instanceof UnrecoverableKeyException
                    || cur instanceof KeyStoreException
                    || cur instanceof java.security.InvalidKeyException
                    || cur instanceof java.security.KeyException) {
                return true;
            }
            if (cur instanceof IOException && cur.getMessage() != null
                    && cur.getMessage().toLowerCase(java.util.Locale.ROOT).contains("keystore")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }
}