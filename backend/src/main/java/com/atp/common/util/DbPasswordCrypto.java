package com.atp.common.util;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 环境数据库配置密码的对称加解密（AES-256-GCM）。
 *
 * <p>密文格式：{@code ENC(v1:<base64 IV>:<base64 密文>)}。带前缀是为了
 * <b>兼容存量明文数据</b>：{@link #decrypt(String)} 遇到不以 {@code ENC(} 开头的值会原样返回，
 * 因此升级后已有的明文密码仍可正常执行，在用户下次保存该环境时自动转为密文，无需停机刷数。
 *
 * <p>密钥来自配置 {@code atp.security.db-password-key}（建议用环境变量
 * {@code ATP_DB_PASSWORD_KEY} 注入，不要写进仓库）。任意长度字符串经 SHA-256 派生为 32 字节 AES 密钥。
 * 未配置时回退到内置开发密钥并打印 WARN——本地开发可用，生产必须显式配置。
 *
 * <p><b>更换密钥前必须先用旧密钥解密存量数据</b>，否则旧密文将无法解开。
 */
@Slf4j
@Component
public class DbPasswordCrypto {

    private static final String PREFIX = "ENC(";
    private static final String SUFFIX = ")";
    private static final String VERSION = "v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final String DEV_FALLBACK_KEY = "atp-local-dev-db-password-key-change-me";

    private final SecretKeySpec keySpec;
    private final SecureRandom random = new SecureRandom();

    public DbPasswordCrypto(@Value("${atp.security.db-password-key:}") String configuredKey) {
        String raw = StringUtils.hasText(configuredKey) ? configuredKey.trim() : DEV_FALLBACK_KEY;
        if (!StringUtils.hasText(configuredKey)) {
            log.warn("未配置 atp.security.db-password-key / ATP_DB_PASSWORD_KEY，"
                    + "数据库密码加密使用内置开发密钥；生产环境请显式配置，且更换密钥前需先解密存量数据");
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            this.keySpec = new SecretKeySpec(digest, "AES");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用，无法初始化数据库密码加密", e);
        }
    }

    /**
     * 加密明文密码。空值原样返回（表示「未配置密码」）；已是密文时原样返回，保证幂等。
     */
    public String encrypt(String plain) {
        if (!StringUtils.hasText(plain) || isEncrypted(plain)) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + VERSION + ":"
                    + Base64.getEncoder().encodeToString(iv) + ":"
                    + Base64.getEncoder().encodeToString(ciphertext) + SUFFIX;
        } catch (Exception e) {
            throw new BizException(ResultCode.BAD_REQUEST, "数据库密码加密失败：" + e.getMessage());
        }
    }

    /**
     * 解密存储的密码；存量明文（无 {@code ENC(} 前缀）原样返回，实现平滑迁移。
     */
    public String decrypt(String stored) {
        if (!StringUtils.hasText(stored) || !isEncrypted(stored)) {
            return stored;
        }
        try {
            String body = stored.substring(PREFIX.length(), stored.length() - SUFFIX.length());
            String[] parts = body.split(":", 3);
            if (parts.length != 3 || !VERSION.equals(parts[0])) {
                throw new IllegalArgumentException("密文版本不支持：" + parts[0]);
            }
            byte[] iv = Base64.getDecoder().decode(parts[1]);
            byte[] ciphertext = Base64.getDecoder().decode(parts[2]);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new BizException(ResultCode.BAD_REQUEST,
                    "数据库密码解密失败（密钥是否与加密时一致？）：" + e.getMessage());
        }
    }

    public boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX) && value.endsWith(SUFFIX);
    }
}
