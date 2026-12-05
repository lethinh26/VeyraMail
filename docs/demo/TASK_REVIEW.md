# Tài liệu Review 12 Subtask (M02, M06, M07) — Phục vụ Video Demo

> **Người thực hiện:** Lê Thanh Cường  
> **Ràng buộc kiến trúc:** Java 21, Spring Boot 3.3.5, MySQL 8.0 (Flyway V1–V10), HTTPS TLS 2 lớp, **Server không lưu nội dung mail vào DB**.  
> **Lưu ý bảo mật:** Toàn bộ JWT, `client_id`, `state`, `pollToken`, `code_challenge` và mật khẩu mẫu đều đã được che (`<REDACTED>`).

---

## MODULE M02 — Xác thực tài khoản hệ thống

### 1. M02.1 — Đăng ký tài khoản mới (`EP-A1`, `AM-4309`)
- **Mục đích:** Cho phép người dùng tạo tài khoản hệ thống mới khi `ALLOW_REGISTRATION=true` và không ở chế độ bảo trì; luôn gán `role=USER`, chuẩn hóa Unicode NFC, chống trùng username không phân biệt hoa/thường và chống spam theo IP.
- **Endpoint:** `POST /api/auth/register` (PUBLIC có điều kiện).
- **Request / Response mẫu (đã che):**
  ```json
  // Request (kể cả cố tình truyền role="ADMIN" vẫn bị bỏ qua)
  {"username":"demo_review_1796444741","email":"demo_review@example.com","password":"<REDACTED>","fullName":"Lê Thanh Cường","role":"ADMIN"}
  // Response 201 Created
  {"id":42,"username":"demo_review_1796444741","fullName":"Lê Thanh Cường","email":"demo_review@example.com","role":"USER","mustChangePassword":false,"createdAt":"2026-12-05T11:25:41"}
  ```
- **Luồng xử lý từng bước:** `AuthPayloadLimitFilter` (≤ 64 KB) → `@Valid RegisterRequest` → kiểm tra `MAINTENANCE_MODE` (503) & `ALLOW_REGISTRATION` (403) → `LoginRateLimiter` giới hạn tạo mới & chống dò trùng theo IP (429 + `Retry-After`) → chuẩn hóa NFC & chặn ký tự điều khiển trong `fullName` → `PasswordPolicy` (≥8 ký tự, ≤72 byte UTF-8, chữ + số) → kiểm tra trùng username (case-insensitive) & email + DB unique index (`uk_users_username_ci`, `uk_users_email`) → BCrypt cost 10 → `role=USER` → lưu `users` → ghi audit `REGISTER`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/service/impl/AuthServiceImpl.java:155-185`):
  ```java
  loginRateLimiter.checkFixedLimit("register-create", clientIp, maxRegistrationsPerIpWindow,
          "Bạn đã đăng ký quá nhiều tài khoản từ địa chỉ IP này.");
  String username = normalizeUnicodeNfc(request.username());
  String fullName = normalizeAndValidateFullName(request.fullName());
  validatePasswordPolicy(password);
  if (userRepository.findByUsername(username).isPresent()) {
      loginRateLimiter.recordFailedAttempt("register", clientIp);
      throw new AppException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Tên đăng nhập '" + username + "' đã được sử dụng.");
  }
  user.setRole(Role.USER); // Bỏ qua bất kỳ giá trị role nào client gửi lên
  ```
- **Bảng lỗi & ngoại lệ đã xử lý:**
  | HTTP | `errorCode` | Thông điệp / Ý nghĩa |
  |---|---|---|
  | 400 | `VALIDATION_ERROR` | JSON hỏng, email sai, password <8 hoặc >72B UTF-8, `fullName` có ký tự điều khiển |
  | 403 | `REGISTRATION_DISABLED` | Cờ `ALLOW_REGISTRATION=false` |
  | 409 | `USERNAME_TAKEN` / `EMAIL_TAKEN` | Trùng username (không phân biệt hoa/thường, kể cả race condition) hoặc trùng email |
  | 413 | `PAYLOAD_TOO_LARGE` | Payload JSON vượt 64 KB (`AuthPayloadLimitFilter`) |
  | 415 | `UNSUPPORTED_MEDIA_TYPE` | Sai `Content-Type` (không phải `application/json`) |
  | 429 | `TOO_MANY_ATTEMPTS` | Vượt rate limit đăng ký theo IP (kèm `Retry-After`) |
  | 503 | `MAINTENANCE_MODE` | Hệ thống đang bảo trì |
- **Test liên quan:** `AuthRegisterAndChangePasswordTest` (6 tests), `M02AuthAuditRegressionTest` (`M02-REG-03..07`, 5 tests), `GlobalExceptionHandlerTest` (3 tests), `FlywayUserIdentityMigrationTest` (1 test).
- **Kết quả chạy thật (Docker `https://localhost:8443`):** `201 Created` (`role="USER"`), trùng HOA/thường `409 USERNAME_TAKEN`, `text/plain` `415`, payload 70 KB `413`.

---

### 2. M02.2 — Đăng nhập trả JWT (`EP-A2`, `AM-4310`)
- **Mục đích:** Xác thực bằng username hoặc email + mật khẩu, chống timing attack và brute-force, phát hành JWT HS256 (24 giờ) mang claim `tv = tokenVersion`.
- **Endpoint:** `POST /api/auth/login` (PUBLIC).
- **Request / Response mẫu (đã che):**
  ```json
  // Request
  {"username":"demo_review_1796444741","password":"<REDACTED>"}
  // Response 200 OK (Cache-Control: no-store)
  {"accessToken":"<REDACTED_JWT>","tokenType":"Bearer","expiresIn":86400,"user":{"id":42,"username":"demo_review_1796444741","role":"USER","mustChangePassword":false}}
  ```
- **Luồng xử lý từng bước:** Kiểm tra payload ≤ 64 KB → `LoginRateLimiter.checkLimit(username, ip)` → kiểm tra `PasswordPolicy.fitsBcrypt` (≤ 72B) → tìm user theo username/email; nếu không thấy chạy `BCrypt.matches(password, DUMMY_BCRYPT_HASH)` → khóa dòng `lockUserById` → so BCrypt → kiểm tra `enabled=false` (403) và `MAINTENANCE_MODE` (403 với USER, 200 với ADMIN) → xóa bộ đếm sai → phát hành JWT HS256 (`sub`, `uid`, `identityVersion=2`, `tv`, `role`, `jti`, `iat`, `exp`) → ghi audit `LOGIN`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/security/JwtProvider.java:82-98`):
  ```java
  return Jwts.builder()
          .subject(user.getUsername())
          .claim("uid", user.getId())
          .claim("identityVersion", 2)
          .claim("tv", user.getTokenVersion())
          .claim("username", user.getUsername())
          .claim("role", user.getRole().name())
          .id(jti).issuedAt(Date.from(now)).expiration(Date.from(exp))
          .signWith(signingKey, Jwts.SIG.HS256)
          .compact();
  ```
- **Bảng lỗi & ngoại lệ đã xử lý:**
  | HTTP | `errorCode` | Thông điệp / Ý nghĩa |
  |---|---|---|
  | 400 | `VALIDATION_ERROR` | Thiếu field hoặc JSON hỏng |
  | 401 | `UNAUTHORIZED` | Sai tài khoản hoặc mật khẩu (không phân biệt tồn tại user), password >72B |
  | 403 | `ACCOUNT_DISABLED` | Tài khoản bị Admin khóa (`enabled=false`, chỉ lộ sau khi đúng mật khẩu) |
  | 403 | `MAINTENANCE_MODE` | USER đăng nhập khi bảo trì (ADMIN vẫn đăng nhập được) |
  | 429 | `TOO_MANY_ATTEMPTS` | Sai quá `LOGIN_MAX_FAILED_ATTEMPTS` lần / 15 phút (kèm `Retry-After`) |
- **Test liên quan:** `AuthServiceTest` (9), `AuthControllerIntegrationTest` (14), `JwtProviderTest` (6), `JwtAuthenticationFilterTest` (9), `M02AuthAuditRegressionTest` (`M02-REG-08`).
- **Kết quả chạy thật (Docker `https://localhost:8443`):** Sai mật khẩu `401`, đúng mật khẩu `200 OK` (`Bearer`, `expiresIn=86400`), 6 lần sai bật `429` + `Retry-After`.

---

### 3. M02.3 — Lấy thông tin user hiện tại (`EP-A3`, `AM-4311`)
- **Mục đích:** Trả về 7 trường hồ sơ người dùng đang đăng nhập (`UserDto`) dựa trên trạng thái DB mới nhất, không bao giờ lộ `passwordHash`.
- **Endpoint:** `GET /api/auth/me` (AUTHENTICATED; cho phép cả khi `mustChangePassword=true`).
- **Response mẫu:** `200 OK`:
  ```json
  {"id":42,"username":"demo_review_1796444741","fullName":"Lê Thanh Cường","email":"demo_review@example.com","role":"USER","mustChangePassword":false,"createdAt":"2026-12-05T11:25:42"}
  ```
- **Luồng xử lý từng bước:** `JwtAuthenticationFilter` đọc header `Authorization: Bearer` → `parseClaims` (bắt buộc `HS256` + `exp`) → kiểm tra `JtiDenylistService` → truy vấn `userRepository.findById(uid)` → xác minh `enabled=true`, `subject == username`, và **`claims.tv == user.tokenVersion`** → kiểm tra `MAINTENANCE_MODE` (503 cho USER) → đặt `SecurityContext` → `AuthController.getCurrentUser` trả `UserDto.from(currentUser)`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/security/JwtAuthenticationFilter.java:83-95`):
  ```java
  boolean subjectMatches = claims.get("identityVersion") == null
          || user.getUsername().equals(claims.getSubject());
  boolean tokenVersionMatches = false;
  try {
      tokenVersionMatches = jwtProvider.getTokenVersion(claims) == user.getTokenVersion();
  } catch (IllegalArgumentException ignored) {}
  if (user.isEnabled() && subjectMatches && tokenVersionMatches) { ... }
  ```
- **Bảng lỗi & ngoại lệ đã xử lý:** `401 UNAUTHORIZED` (thiếu/giả/hết hạn/`alg=none`/sửa payload/user bị khóa hoặc đã xóa/token cũ sau đổi mật khẩu); `503 MAINTENANCE_MODE` (USER khi bảo trì).
- **Test liên quan:** `AuthRegisterAndChangePasswordTest#testGetAuthMe`, `JwtAuthenticationFilterTest` (9), `M02AuthAuditRegressionTest#M02-REG-01,02,08,10`, `AdminIntegrationTest`.
- **Kết quả chạy thật (Docker `https://localhost:8443`):** Không token `401`, token hợp lệ `200 OK` (đúng 7 trường, không `passwordHash`).

---

### 4. M02.4 — User tự đổi mật khẩu (`EP-A4`, `AM-4312`)
- **Mục đích:** Cho phép user đổi mật khẩu, gỡ cờ `mustChangePassword`, **vô hiệu hóa ngay mọi JWT cũ ở tất cả thiết bị** (`token_version++`) và cấp JWT mới.
- **Endpoint:** `POST /api/auth/change-password` (AUTHENTICATED; miễn trừ khỏi `MustChangePasswordFilter`).
- **Request / Response mẫu (đã che):**
  ```json
  // Request
  {"currentPassword":"<REDACTED_OLD>","newPassword":"<REDACTED_NEW>"}
  // Response 200 OK (Cache-Control: no-store)
  {"message":"Đổi mật khẩu thành công.","accessToken":"<REDACTED_NEW_JWT>","tokenType":"Bearer","expiresIn":86400,"user":{"id":42,"mustChangePassword":false}}
  ```
- **Luồng xử lý từng bước:** `LoginRateLimiter` theo `userId` → khóa dòng DB `lockUserById` (tuần tự hóa 2 request đổi mật khẩu đồng thời) → so BCrypt `currentPassword` (sai ghi audit `CHANGE_PASSWORD_FAILED` không rollback) → kiểm tra `newPassword != currentPassword` và `validatePasswordPolicy` (≥8, ≤72B UTF-8, chữ + số) → cập nhật `passwordHash`, `mustChangePassword=false`, **`user.incrementTokenVersion()`** → lưu DB → audit `CHANGE_PASSWORD` → cấp JWT mới (`tv` mới).
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/service/impl/AuthServiceImpl.java:240-255`):
  ```java
  user.setPasswordHash(passwordEncoder.encode(newPassword));
  user.setMustChangePassword(false);
  user.incrementTokenVersion();
  userRepository.save(user);
  loginRateLimiter.recordSuccess("change-password", userKey);
  auditLogService.log(user.getId(), "CHANGE_PASSWORD", "Đổi mật khẩu tài khoản thành công", clientIp);
  String newAccessToken = jwtProvider.generateToken(user);
  ```
- **Bảng lỗi & ngoại lệ đã xử lý:** `400 VALIDATION_ERROR` (sai mật khẩu hiện tại, trùng mật khẩu cũ, yếu / >72B UTF-8); `401 UNAUTHORIZED` (token cũ/invalid); `429 TOO_MANY_ATTEMPTS` + `Retry-After`; `503 MAINTENANCE_MODE`.
- **Test liên quan:** `AuthRegisterAndChangePasswordTest` (4), `M02AuthAuditRegressionTest` (`M02-REG-01,02,09`), `AdminIntegrationTest` (2).
- **Kết quả chạy thật (Docker `https://localhost:8443`):** Đổi mật khẩu `200 OK` → gọi lại `/api/auth/me` bằng **JWT cũ trả `401 UNAUTHORIZED`**, bằng **JWT mới trả `200 OK`**.

---

## MODULE M06 — Liên kết Gmail bằng OAuth2

### 5. M06.1 — Tạo URL ủy quyền Google (`EP-O1`, `AM-4316`)
- **Mục đích:** Tạo URL ủy quyền Google OAuth2 kèm PKCE S256, `state` 192-bit dùng một lần (TTL 5 phút) và `pollToken` 256-bit gắn đúng chủ sở hữu.
- **Endpoint:** `GET /api/oauth2/authorize-url[?accountId=&intent=CREATE|UPSERT]` và `GET /api/oauth2/link/poll?pollToken=` (AUTHENTICATED).
- **Response mẫu (đã che):**
  ```json
  {"authorizeUrl":"https://accounts.google.com/o/oauth2/v2/auth?client_id=<REDACTED>&redirect_uri=https%3A%2F%2Flocalhost%3A8443%2Fapi%2Foauth2%2Fcallback&response_type=code&scope=https%3A%2F%2Fmail.google.com%2F+openid+email+profile&access_type=offline&prompt=consent&include_granted_scopes=true&state=<REDACTED>&code_challenge=<REDACTED>&code_challenge_method=S256","pollToken":"<REDACTED>"}
  ```
- **Luồng xử lý từng bước:** Kiểm tra `ALLOW_OAUTH2_LINK` (403) → `oAuthConfig.validateConfig()` kiểm tra đủ `clientId`, `clientSecret`, `redirectUri` hợp lệ (503 `GOOGLE_CONFIG_MISSING`) → kiểm tra quyền sở hữu `accountId` (404) hoặc quota `MAX_GMAIL_PER_USER` với `CREATE` (409) → sinh PKCE S256 (`PkceUtil`) → lưu `OAuth2StateStore` (TTL 5 phút) → trả `200 OK` + `Cache-Control: no-store`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/config/GoogleOAuthConfig.java:51-72`):
  ```java
  public void validateConfig() {
      if (clientId == null || clientId.isBlank() || clientSecret == null || clientSecret.isBlank()) {
          throw new AppException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_CONFIG_MISSING", "...");
      }
      if (redirectUri == null || redirectUri.isBlank()) {
          throw new AppException(HttpStatus.SERVICE_UNAVAILABLE, "GOOGLE_CONFIG_MISSING", "...");
      }
      URI parsed = URI.create(redirectUri.trim()); // kiểm tra http/https và host hợp lệ
  }
  ```
- **Bảng lỗi & ngoại lệ:** `400 VALIDATION_ERROR` (`CREATE` + `accountId`), `401 UNAUTHORIZED`, `403 FEATURE_DISABLED`, `404 ACCOUNT_NOT_FOUND`, `409 GMAIL_LIMIT_REACHED`, `503 GOOGLE_CONFIG_MISSING`.
- **Test liên quan:** `OAuth2ControllerTest` (1), `OAuth2ServiceTest` (3), `OAuth2StateStoreTest` (3), `M06OAuth2AuditRegressionTest` (`M06-REG-02`).
- **Kết quả chạy thật (Docker `https://localhost:8443`):** `200 OK` với URL đầy đủ `PKCE S256`, `access_type=offline`, `prompt=consent`, scope Gmail.

---

### 6. M06.2 — Callback đổi code lấy token (`EP-O2`, `AM-4317`)
- **Mục đích:** Nhận chuyển hướng công khai từ Google, tiêu thụ `state` một lần, đổi `code + code_verifier`, kiểm tra scope Gmail + `email_verified=true` + Gmail REST profile khớp `email_key`, mã hóa AES-256-GCM cho `refresh_token`, giữ `access_token` chỉ trong RAM và trả trang HTML an toàn chống XSS.
- **Endpoint:** `GET /api/oauth2/callback?code=&state=&error=&error_description=` (PUBLIC, `produces = text/html`).
- **Luồng xử lý từng bước:** Nếu có `error` → không phản chiếu thô, trả HTML an toàn → tiêu thụ `state` nguyên tử (1 lần) → kiểm tra `ALLOW_OAUTH2_LINK` & `validateConfig()` → POST `/token` (phân biệt `400 invalid_grant`) → kiểm tra scope `https://mail.google.com/` → GET `/userinfo` (`email_verified=true`) → GET `/gmail/v1/users/me/profile` khớp `EmailNormalizer.normalizeKey` → mã hóa `refresh_token` bằng `AesCipher` (IV 12B mới) → `GmailAccountLinkService.upsertOAuth2` (khóa user + race retry `uk_user_gmail_key`) → lưu `access_token` vào RAM cache → trả HTML đã thoát OWASP + header `Content-Security-Policy: default-src 'none'`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/controller/OAuth2Controller.java:72-84`):
  ```java
  @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> handleCallback(...) {
      String resultHtml = oauth2Service.handleCallback(code, state, error, errorDescription);
      return ResponseEntity.ok()
              .cacheControl(CacheControl.noStore())
              .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'none'")
              .body(resultHtml);
  }
  ```
- **Bảng lỗi & ngoại lệ:** `406 NOT_ACCEPTABLE` (Accept không tương thích, không tiêu thụ state); trong HTML + poll: `OAUTH2_DENIED`, `MISSING_CODE`, `GOOGLE_TOKEN_ERROR` (gồm `invalid_grant`), `MISSING_GMAIL_SCOPE` (audit `LINK_GMAIL_DENIED_SCOPE`), `EMAIL_NOT_VERIFIED`, `GOOGLE_PROFILE_ERROR`, `ACCOUNT_MISMATCH`, `MISSING_REFRESH_TOKEN`, `GMAIL_DUPLICATE`, `GMAIL_LIMIT_REACHED`.
- **Test liên quan:** `OAuth2MockWebServerTest` (21), `OAuth2ControllerTest` (3), `OAuth2ServiceTest` (3), `M06OAuth2AuditRegressionTest` (`M06-REG-01,03..07`), `GmailMultiAuthIntegrationTest` (9).
- **Kết quả chạy thật:**
  - Docker `https://localhost:8443`: `GET /api/oauth2/callback?error=<script>alert(1)</script>&state=invalid` trả `200 OK`, header `Content-Security-Policy: default-src 'none'; ...`, `containsRawScript=False`.
  - Hoàn tất consent với tài khoản Google thật trên trình duyệt: **CHỜ NGƯỜI DÙNG** (dùng `scripts/demo-review.ps1`).

---

### 7. M06.3 — Xóa liên kết Gmail OAuth2 (`EP-G3`, `AM-4318`)
- **Mục đích:** Gỡ liên kết Gmail khỏi tài khoản người dùng (chống IDOR), thu hồi token Google best-effort, xóa RAM cache + đóng kết nối IMAP idle pool, không xóa mail trên Gmail.
- **Endpoint:** `DELETE /api/gmail-accounts/{id}` (và `DELETE /api/gmail-accounts/{id}/methods/OAUTH2[?confirmUnlink=true]`) (AUTHENTICATED + Owner).
- **Luồng xử lý từng bước:** Tìm theo `findByIdAndUserId(id, currentUser.id)` (sai chủ/không tồn tại cùng trả `404 NOT_FOUND`) → nếu có OAuth2 gọi `oauth2Service.revokeToken(account)` (xóa `tokenCache`, `avatarCache` trước rồi POST Google `/revoke`; lỗi mạng hoặc Google 400 ghi audit `REVOKE_TOKEN_FAILED` và tiếp tục) → xóa bản ghi `gmail_accounts` → `mailConnectionFactory.evictAccountConnections(id)` → ghi audit `UNLINK_GMAIL` → trả `204 No Content`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/controller/GmailAccountController.java:471-489`):
  ```java
  GmailAccount account = gmailAccountRepository.findByIdAndUserId(id, currentUser.getId())
          .orElseThrow(() -> new AppException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tài khoản Gmail."));
  if (account.hasOAuth() || account.getAuthType() == AuthType.OAUTH2) {
      revokeBestEffort(account, currentUser.getId(), maskedEmail, clientIp);
  }
  gmailAccountRepository.delete(account);
  mailConnectionFactory.evictAccountConnections(account.getId());
  return ResponseEntity.noContent().build();
  ```
- **Bảng lỗi & ngoại lệ:** `401 UNAUTHORIZED`, `404 NOT_FOUND` (IDOR / không tồn tại), `409 CONFIRM_UNLINK_REQUIRED` (khi gọi `/methods/{method}` gỡ phương thức cuối), `409 GMAIL_ACCOUNT_CHANGED`.
- **Test liên quan:** `GmailAccountControllerTest` (4 tests xóa & revoke fail), `GmailMultiAuthIntegrationTest` (3), `OAuth2MockWebServerTest#testRevokeTokenSuccess`.
- **Kết quả chạy thật (Docker `https://localhost:8443`):** `DELETE /api/gmail-accounts/999999` trả `404 NOT_FOUND`; E2E xóa hộp thư thật của user trên Server mới build PASS (`ClientLiveServerE2ETest`).

---

### 8. M06.4 — Admin xóa user có Gmail OAuth2 (`EP-AD8`, `AM-4319` + `AM-4332`)
- **Mục đích:** Admin xóa tài khoản người dùng an toàn: thu hồi best-effort toàn bộ OAuth2 token của user, xóa cascade `gmail_accounts`, tách FK `audit_logs` & `system_settings.updated_by` (không dữ liệu mồ côi), bảo vệ Admin cuối cùng và chống tự xóa.
- **Endpoint:** `DELETE /api/admin/users/{id}` (`ROLE_ADMIN`).
- **Luồng xử lý từng bước:** Chặn tự xóa (`400 SELF_ACTION_FORBIDDEN`) → `lockActiveAdminIds()` (`FOR UPDATE`) kiểm tra không xóa Admin hoạt động cuối (`400 LAST_ADMIN`) → duyệt `gmailAccountRepository.findByUserId(id)` thu hồi từng OAuth2 token best-effort (lỗi ghi `REVOKE_TOKEN_FAILED`) → `deleteAll` `gmail_accounts` + `flush` → `auditLogRepository.detachUser(id)` & `systemSettingRepository.detachUpdatedBy(id)` → xóa `users` → ghi audit `ADMIN_DELETE_USER` → trả `204 No Content`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/service/impl/AdminServiceImpl.java:314-336`):
  ```java
  List<GmailAccount> linkedGmails = gmailAccountRepository.findByUserId(targetUserId);
  for (GmailAccount acc : linkedGmails) {
      if (acc.hasOAuth() || acc.getAuthType() == AuthType.OAUTH2) {
          try { oauth2Service.revokeToken(acc); }
          catch (Exception e) { auditLogService.log(adminActor.getId(), "REVOKE_TOKEN_FAILED", ..., clientIp); }
      }
  }
  gmailAccountRepository.deleteAll(linkedGmails); gmailAccountRepository.flush();
  auditLogRepository.detachUser(targetUserId);
  systemSettingRepository.detachUpdatedBy(targetUserId);
  userRepository.delete(target);
  ```
- **Bảng lỗi & ngoại lệ:** `400 SELF_ACTION_FORBIDDEN`, `400 LAST_ADMIN`, `401 UNAUTHORIZED`, `403 FORBIDDEN` (USER thường), `404 USER_NOT_FOUND`.
- **Test liên quan:** `AdminIntegrationTest` (`testResetPasswordAndCascadeDeleteWithOAuthRevoke`, `testAdminSelfProtectionAndLastAdminProtection`, `simultaneousAdminLocksCannotDisableEveryAdmin`), `ClientLiveServerE2ETest`.
- **Kết quả chạy thật:** Docker `https://localhost:8443` với USER trả `403 FORBIDDEN`; Client E2E với ADMIN thực hiện xóa user thành công `204` (`ClientLiveServerE2ETest` PASS).

---

## MODULE M07 — `MailConnectionFactory` & Dự phòng đa phương thức

### 9. M07.1 — Interface `MailConnectionFactory` (`AM-4358`)
- **Mục đích:** Cung cấp hợp đồng thống nhất, dễ mock cho toàn bộ module đọc/gửi/liên kết Gmail: cả API wrapper `AutoCloseable` (`openImap`, `openSmtp`, `testImap`, `evictAccountConnections`) lẫn adapter tương thích (`createImapStore`, `createSmtpTransport`, `createSession`).
- **Tệp cài đặt:** `MailConnectionFactory.java:18-81`, `ImapConnection.java:20-98`, `SmtpConnection.java:22-91`, `DefaultMailConnectionFactory.java:67-935`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/mail/ImapConnection.java:83-97`):
  ```java
  @Override
  public void close() {
      if (!closed.compareAndSet(false, true)) return;
      if (releaseCallback != null) {
          try { releaseCallback.accept(this); return; }
          catch (Exception e) { log.debug("Lỗi trả IMAP Store về pool cho {}: {}", maskedEmail, e.getClass().getSimpleName()); }
      }
      forceCloseStore();
  }
  ```
- **Độ bền đã xác minh:** `close()` idempotent và không bao giờ ném exception; `Session.getInstance` mới mỗi lần (`debug=false`); TLS `checkserveridentity=true`, TLSv1.2/1.3; timeout 10s/15s/30s; `Semaphore` tối đa 10 kết nối IMAP đồng thời / tài khoản; dọn `MDC` trong `finally`; Micrometer tags không chứa email.
- **Test liên quan:** `MailConnectionFactoryTest` (5), `DefaultMailConnectionFactoryGreenMailTest` (10), `M07MailFactoryAuditRegressionTest` (`M07-REG-01,05,09`), `SecretMaskingTest` (6).

---

### 10. M07.2 — Kết nối bằng App Password (`AM-4359`)
- **Mục đích:** Giải mã AES-256-GCM App Password (bắt lỗi giải mã -> 422 `ReauthRequiredException`), kết nối IMAPS 993 / SMTP 587 STARTTLS, tự loại bỏ khoảng trắng, chặn ký tự không phải ASCII, phân biệt rõ lỗi IMAP tắt / chưa bật 2FA / sai hoặc bị thu hồi mật khẩu.
- **Tệp cài đặt:** `MailCredentials.java:39-99`, `DefaultMailConnectionFactory.java:208-290,410-490,850-925`, `GmailAccountController.java:132-166`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/mail/model/MailCredentials.java:48-57`):
  ```java
  if (method == AuthType.APP_PASSWORD) {
      try {
          secret = aesCipher.decrypt(account.getAppPasswordEncrypted());
      } catch (AesDecryptionException e) {
          throw new ReauthRequiredException("Không thể giải mã App Password của Gmail ("
                  + maskEmail(account.getEmail()) + ") do khóa mã hóa hệ thống đã thay đổi hoặc dữ liệu lỗi.", e);
      }
  }
  ```
- **Bảng lỗi & ngoại lệ:** `400 VALIDATION_ERROR` (non-ASCII / <8 ký tự sau strip space), `422 GMAIL_AUTH_FAILED` (sai/thu hồi App Password), `422 IMAP_DISABLED`, `422 TWO_STEP_VERIFICATION_REQUIRED`, `422 GMAIL_NEEDS_REAUTH` (lỗi AES decrypt), `429 SMTP_DAILY_LIMIT_EXCEEDED` (SMTP 550 5.4.5), `413 PAYLOAD_TOO_LARGE` (SMTP 552), `422 SMTP_REJECTED` (SMTP 554), `502/504 GMAIL_CONNECTION_ERROR` (mạng/timeout/`[UNAVAILABLE]`/vượt giới hạn kết nối đồng thời).
- **Test liên quan:** `DefaultMailConnectionFactoryGreenMailTest` (10), `MailConnectionFaultAndRetryTest` (4), `GmailAccountControllerTest` (15), `M07MailFactoryAuditRegressionTest` (`M07-REG-02..08`).

---

### 11. M07.3 — Kết nối bằng OAuth2 XOAUTH2 + Dự phòng App Password (`AM-4360`)
- **Mục đích:** Nạp `access_token` từ RAM cache / refresh bằng `refresh_token` (`ReentrantLock[256]`, không ghim Virtual Threads), cấu hình SASL `XOAUTH2` cho IMAPS & SMTP (tắt LOGIN/PLAIN), tự làm mới 1 lần nếu token hết hạn giữa chừng lúc `connect()`, không retry lỗi xác thực, và tự chuyển dự phòng sang App Password (có audit `FALLBACK_TO_APP_PASSWORD`, giữ nguyên `NEEDS_REAUTH`) khi OAuth2 hết hạn.
- **Tệp cài đặt:** `DefaultAccessTokenProvider.java:18-41`, `OAuth2ServiceImpl.java:481-630`, `DefaultMailConnectionFactory.java:295-405,470-480,670-690`.
- **Đoạn code then chốt** (`Mail Server/src/main/java/com/mailapp/mail/DefaultMailConnectionFactory.java:305-322`):
  ```java
  try {
      connection = opener.apply(oauthCreds);
  } catch (ReauthRequiredException connectAuthEx) {
      if (accessTokenProvider != null && account.getStatus() != AccountStatus.NEEDS_REAUTH) {
          accessTokenProvider.invalidateToken(account);
          MailCredentials refreshed = MailCredentials.forMethod(account, AuthType.OAUTH2, aesCipher, accessTokenProvider);
          if (!Objects.equals(refreshed.secret(), oauthCreds.secret())) {
              connection = opener.apply(refreshed);
          } else { throw connectAuthEx; }
      } else { throw connectAuthEx; }
  }
  ```
- **Test liên quan:** `XOAuth2IntegrationTest` (3), `AccessTokenProviderTest` (2), `MailFallbackConnectionTest` (3), `MailboxRevisionChainIntegrationTest` (2), `M07MailFactoryAuditRegressionTest#M07-REG-10`, `GmailMultiAuthClientTest` (5).

---

### 12. M07.4 — Test factory kết nối thật (`AM-4361`)
- **Mục đích:** Xác minh kết nối thực tế tới `imap.gmail.com:993` (IMAPS TLS) và `smtp.gmail.com:587` (STARTTLS) cho cả App Password & XOAUTH2, kiểm tra thư mục đặc biệt (`GmailFolderResolver`), tự gửi đính kèm + đối chiếu SHA-256 + dọn đúng UID qua UIDPLUS, kiểm tra log không lộ secret.
- **Tệp cài đặt:** `RealGmailIntegrationTest.java:41-315`, `RealGmailXOAuth2IntegrationTest.java:11-32`, `RealGmailMimeFixturesTest.java:46-75`, `Mail Server/scripts/test-real-gmail.ps1`.
- **Kết quả thực tế:**
  - Local GreenMail + MockWebServer + Client E2E: **PASS 100%** (Server 307/307 non-live, Client 131/131 gồm 16/16 Live E2E).
  - Live Gmail (`imap.gmail.com:993` / `smtp.gmail.com:587`): **CHỜ NGƯỜI DÙNG** (5/5 test được bảo vệ bằng `@EnabledIfEnvironmentVariable`, tự động SKIP khi không có tài khoản `TEST-ACCOUNT`). Lệnh chạy:
    ```powershell
    cd "MailManager\Mail Server"
    .\scripts\test-real-gmail.ps1
    ```

