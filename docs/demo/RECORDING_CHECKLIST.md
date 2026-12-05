# Checklist chuẩn bị trước khi quay video review (M02, M06, M07)

Tài liệu này giúp bạn chuẩn bị sạch sẽ, an toàn và không bao giờ lộ bí mật trên màn hình khi quay video review 3 module **M02 (Xác thực hệ thống)**, **M06 (Liên kết Gmail OAuth2)** và **M07 (`MailConnectionFactory` + dự phòng đa phương thức)**.

---

## 1. Biến môi trường & Tệp cấu hình (KHÔNG mở `.env` khi đang quay)
- [ ] Kiểm tra tệp `Mail Server/.env` đã có đủ (không in giá trị lên màn hình):
  - `DB_PASSWORD` (khác trống)
  - `JWT_SECRET` (tối thiểu 32 bytes / 256 bits)
  - `AES_KEY` (Base64 giải mã đúng 32 bytes)
  - `KEYSTORE_PASSWORD` (khớp `Mail Server/certs/keystore.p12`)
  - `ADMIN_INITIAL_PASSWORD` (mật khẩu Admin khởi tạo)
  - `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI=https://localhost:8443/api/oauth2/callback`
- [ ] Kiểm tra Google Cloud Console:
  - OAuth Consent Screen ở chế độ Testing đã thêm email Gmail test vào danh sách **Test users**.
  - Authorized redirect URI có đúng `https://localhost:8443/api/oauth2/callback`.
  - Đã bật **Gmail API** (để `GET /gmail/v1/users/me/profile` xác minh hộp thư ở callback).
- [ ] Đóng toàn bộ tab `.env`, `.env.local`, Google Cloud Console phần Client Secret và Password Manager **trước khi bấm Record**.

## 2. Khởi chạy Docker & kiểm tra sức khỏe Server
Chạy trước khi quay (tại `MailManager/Mail Server`):
```powershell
docker compose up -d --build
docker ps --filter "name=mailapp-"
curl.exe -s -k https://localhost:8443/actuator/health
curl.exe -s -k https://localhost:8443/api/public/config
```
- [ ] `mailapp-mysql` và `mailapp-server` đều ở trạng thái `(healthy)`.
- [ ] `/actuator/health` trả `{"status":"UP"}`.
- [ ] Kiểm tra DB đã migrate đủ tới **Flyway V10** (`V10__UserTokenVersion.sql`).

## 3. Tài khoản Gmail test & Người dùng mẫu
- [ ] Dùng **tài khoản Gmail test riêng** (KHÔNG dùng Gmail cá nhân/ngân hàng/trường học).
- [ ] Tài khoản Gmail test đã:
  - Bật **2-Step Verification** và tạo sẵn 1 **App Password 16 ký tự** (dùng khi demo dự phòng đa phương thức & test kết nối thật).
  - Bật **IMAP** trong Gmail Web (`Cài đặt -> Chuyển tiếp và POP/IMAP -> Bật IMAP`).
- [ ] Chuẩn bị 1 tài khoản **ADMIN** đã đăng nhập/đổi mật khẩu lần đầu (nếu quay bước Admin xóa user EP-AD8).
- [ ] Không dùng username trùng với user đã có sẵn trong DB; script `scripts/demo-review.ps1` tự sinh username theo timestamp (`demo_review_<ts>`).

## 4. Quy tắc che màn hình & bảo mật khi quay video
- [ ] Dùng script `scripts/demo-review.ps1` — script đã tự động:
  - Nhập mật khẩu ẩn bằng `Read-Host -AsSecureString`.
  - Che toàn bộ `accessToken` (`<REDACTED_JWT>`), `client_id`, `state`, `code_challenge`, `pollToken` khi in ra console.
- [ ] **Khi mở trình duyệt ở bước OAuth2**:
  - Lưu ý thanh địa chỉ trình duyệt khi Google redirect về `/api/oauth2/callback?code=...&state=...` sẽ hiện `code` và `state` — không dừng chuột/zoom vào thanh URL, hoặc blur thanh URL khi hậu kỳ (dù `code` và `state` đều là one-time use và đã hết hiệu lực ngay sau khi trang HTML hiển thị).
- [ ] **Khi mở Swing Client**:
  - Không bấm nút "Hiện mật khẩu" khi nhập App Password thật.
  - Chuẩn bị hộp thư Gmail test chỉ chứa các email thử nghiệm (không có thông tin cá nhân nhạy cảm).
- [ ] Tắt thông báo Desktop (Do Not Disturb / Focus Assist trên Windows) để tránh pop-up tin nhắn/OTP cá nhân khi đang quay.

## 5. Trình tự quay gợi ý (10–15 phút)
1. **Kiến trúc & Health** (1 phút): `docker ps`, `/actuator/health`, `/api/public/config`.
2. **M02 — Xác thực hệ thống** (3–4 phút): Chạy phần 1 của `scripts/demo-review.ps1`: đăng ký (`201`, chống mass assignment `role=ADMIN -> USER`), trùng hoa/thường (`409`), sai Content-Type (`415`), payload >64KB (`413`), đăng nhập sai (`401`) & đúng (`200`), `/me` (`200`), đổi mật khẩu (`200`) rồi chứng minh **JWT cũ bị `401`** ngay lập tức, kích hoạt rate limit `429 + Retry-After`.
3. **M06 — OAuth2 & Quản lý liên kết** (4–5 phút): Chạy phần 2 của `scripts/demo-review.ps1`: `GET /api/oauth2/authorize-url` (mở trình duyệt cấp quyền Gmail test thật), kiểm tra callback HTML (chống XSS + CSP), xem `GET /api/gmail-accounts`, chạy selftest kết nối, xóa liên kết `DELETE /api/gmail-accounts/{id}` (`204`), và Admin xóa user `DELETE /api/admin/users/{id}` (`204`).
4. **M07 — `MailConnectionFactory` & Dự phòng đa phương thức** (3–4 phút): Giới thiệu interface + sơ đồ `docs/demo/diagrams/05-mail-connection-factory.mmd`, chạy bộ test tự động `M07MailFactoryAuditRegressionTest` + `MailFallbackConnectionTest` (và tùy chọn `test-real-gmail.ps1` cho kết nối thật tới `imap.gmail.com:993` & `smtp.gmail.com:587`).

