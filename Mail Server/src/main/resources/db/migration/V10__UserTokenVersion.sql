-- ==============================================================================
-- Flyway Database Migration V10: Thêm cột token_version cho bảng users
-- Vô hiệu hóa lập tức toàn bộ JWT cũ ở mọi thiết bị khi user đổi mật khẩu
-- hoặc Admin đặt lại mật khẩu.
-- ==============================================================================
ALTER TABLE users ADD COLUMN token_version BIGINT NOT NULL DEFAULT 0;

