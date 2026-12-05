package com.mailapp.exception;

/**
 * Ngoại lệ chuyên biệt khi giải mã AES-256-GCM thất bại
 * (ví dụ: AES_KEY đã bị xoay vòng/thay đổi hoặc ciphertext trong DB bị hỏng).
 * Được dùng để chuyển trạng thái GmailAccount sang NEEDS_REAUTH (422) thay vì ném 500.
 */
public class AesDecryptionException extends RuntimeException {

    public AesDecryptionException(String message, Throwable cause) {
        super(message, cause);
    }
}

