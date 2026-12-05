# 20 Câu hỏi Giảng viên có thể hỏi khi Review (M02, M06, M07)

Tất cả câu trả lời dưới đây bám sát **mã nguồn thực tế** trong `MailManager/Mail Server` và `MailManager/Mail Client`.

---

### 1. Vì sao OAuth2 phải dùng thêm PKCE (S256) dù Server đã có `client_secret`?
- **Trả lời:** PKCE (`PkceUtil.java`, `code_verifier` 32 byte ngẫu nhiên + `code_challenge = BASE64URL(SHA256)` với `code_challenge_method=S256`) chống tấn công **authorization code interception** ngay tại trình duyệt/localhost. Kẻ tấn công dù đánh cắp được `code` trên URL redirect cũng không thể đổi lấy token nếu thiếu `code_verifier` chỉ giữ trong `OAuth2StateStore` ở RAM Server.

### 2. Vì sao cần tham số `state` trong OAuth2? Hệ thống sinh và lưu `state` như thế nào?
- **Trả lời:** `state` chống tấn công **Login/Link CSRF** (ngăn kẻ tấn công ép nạn nhân gắn hộp thư Gmail của kẻ tấn công vào tài khoản của nạn nhân) và đồng thời gắn callback không có JWT với đúng `userId`. `OAuth2StateStore.java` sinh `state` ngẫu nhiên 24 byte (192-bit `SecureRandom`), TTL 5 phút (Caffeine RAM cache) và tiêu thụ **đúng 1 lần** bằng phép `cache.asMap().remove(state)` nguyên tử (atomic).

### 3. Điều gì xảy ra nếu Server khởi động lại giữa lúc người dùng đang bấm đồng ý trên trang Google?
- **Trả lời:** Vì `OAuth2StateStore` lưu toàn bộ `state` và `pollToken` trong **RAM (Caffeine)**, khi Server restart thì các phiên đang chờ sẽ bị mất; callback trả trang HTML báo state hết hạn/không hợp lệ và Client poll nhận `410 LINK_SESSION_EXPIRED`. Đây là giới hạn kiến trúc đã ghi nhận cho mô hình single-instance; khi scale multi-node cần chuyển `OAuth2StateStore` sang Redis/DB.

### 4. Vì sao hệ thống KHÔNG lưu OAuth2 `access_token` xuống cơ sở dữ liệu?
- **Trả lời:** `access_token` có tuổi thọ ngắn (~1 giờ) và dùng trực tiếp như bearer credential để truy cập IMAP/SMTP Gmail. Lưu xuống DB vừa tăng diện tích lộ lọt nếu DB bị dump, vừa gây ghi DB không cần thiết mỗi giờ. Hệ thống chỉ mã hóa AES-256-GCM cho `refresh_token` lưu ở `gmail_accounts.refresh_token_encrypted`, còn `access_token` chỉ giữ trong **Caffeine RAM cache** (`OAuth2ServiceImpl.tokenCache`) và tự làm mới sớm 60 giây trước khi hết hạn.

### 5. Vì sao kết nối Gmail bằng IMAP/SMTP (XOAUTH2) chứ không dùng Gmail REST API cho đọc/gửi thư?
- **Trả lời:** (1) Đúng yêu cầu học phần **Lập trình mạng**: làm việc trực tiếp với giao thức chuẩn mạng **IMAPS (TCP 993, TLS 1.2/1.3)**, **SMTP + STARTTLS (TCP 587)**, SASL XOAUTH2 và phân tích MIME/RFC 6154; (2) Dùng chung một kiến trúc `MailConnectionFactory` cho cả 2 cơ chế xác thực (**OAuth2 XOAUTH2** và **App Password**) mà không phải viết 2 nhánh đọc/gửi mail hoàn toàn khác nhau. Hệ thống chỉ gọi duy nhất `GET /gmail/v1/users/me/profile` ở bước callback OAuth2 để xác minh chắc chắn danh tính hộp thư khớp với UserInfo.

### 6. Tại sao mật khẩu lại bị giới hạn tối đa 72 byte UTF-8?
- **Trả lời:** Thuật toán **BCrypt** chỉ băm tối đa **72 byte** đầu vào (phần dư bị cắt âm thầm ở một số cài đặt hoặc ném `IllegalArgumentException` trong Spring Security 6). Một ký tự tiếng Việt có dấu tốn 2–3 byte UTF-8 nên 30 ký tự có thể vượt 72 byte. `PasswordPolicy.fitsBcrypt()` kiểm tra `password.getBytes(UTF_8).length <= 72` trước khi băm ở cả đăng ký (`400`), đăng nhập (`401`) và đổi mật khẩu (`400`) để không bao giờ bị cắt ngầm hoặc nổ 500.

### 7. Vì sao đăng nhập khi sai username lại chạy `BCrypt.matches(..., DUMMY_BCRYPT_HASH)`?
- **Trả lời:** Để chống **Timing Attack (User Enumeration)**. Nếu user không tồn tại mà trả 401 ngay (~2ms), còn user tồn tại phải chạy BCrypt cost 10 (~80–120ms), kẻ tấn công đo thời gian phản hồi sẽ dò được danh sách username có thật trong hệ thống. `AuthServiceImpl.java` chạy phép băm giả với `DUMMY_BCRYPT_HASH` (cùng cost 10) và luôn trả cùng mã lỗi `401 UNAUTHORIZED` (`"Sai tài khoản hoặc mật khẩu"`).

### 8. Sau khi user tự đổi mật khẩu (hoặc Admin đặt lại mật khẩu), các JWT đã cấp trước đó còn dùng được không?
- **Trả lời:** **Không — bị vô hiệu ngay lập tức (`401 UNAUTHORIZED`) trên mọi thiết bị.** Flyway V10 bổ sung cột `users.token_version` (mặc định `0`). Mọi JWT v2 nhúng claim `tv = user.getTokenVersion()`. Khi user đổi mật khẩu (`AuthServiceImpl.changePassword`) hoặc Admin đặt lại mật khẩu (`AdminServiceImpl.resetPassword`), hệ thống tăng `token_version` lên `+1`. `JwtAuthenticationFilter` đối chiếu `claims.tv == user.tokenVersion` trên mỗi request nên mọi JWT cũ đều bị từ chối ngay.

### 9. Tại sao một tài khoản Google ở chế độ OAuth Testing chỉ giữ Refresh Token được 7 ngày?
- **Trả lời:** Theo chính sách Google Cloud OAuth2, ứng dụng có **Publishing status = Testing** bị Google tự động thu hồi `refresh_token` sau **7 ngày** (khi làm mới sẽ trả HTTP 400 `invalid_grant`). Hệ thống xử lý bằng 2 lớp: (1) `OAuth2ServiceImpl.rejectGrant()` chuyển hộp thư sang `NEEDS_REAUTH` (`422 GMAIL_NEEDS_REAUTH`) và chặn refresh lặp; (2) nếu hộp thư đã gắn thêm **App Password dự phòng**, `DefaultMailConnectionFactory` tự động chuyển sang App Password để người dùng không bị gián đoạn đọc/gửi thư, đồng thời giữ cờ `NEEDS_REAUTH` + hiện dải cảnh báo màu cam để nhắc cấp lại quyền.

### 10. App Password khác gì so với OAuth2 XOAUTH2?
- **Trả lời:**
  - **OAuth2 XOAUTH2:** User cấp quyền trên màn hình Google, có scope tường minh (`https://mail.google.com/`), không phải bật/tạo mật khẩu thủ công, hỗ trợ thu hồi từng phiên qua `/revoke` và xoay vòng `access_token` ngắn hạn trong RAM.
  - **App Password:** Mật khẩu tĩnh 16 ký tự ASCII gắn với tài khoản đã bật **2-Step Verification**, không hết hạn sau 7 ngày (chỉ mất hiệu lực khi user đổi mật khẩu Google hoặc tự xóa thủ công), không có cơ chế API revoke từ phía Server. Trong hệ thống, cả hai có thể cùng tồn tại trên một hộp thư (`(user_id, email_key)`).

### 11. Vì sao phải có cột `email_key` chuẩn hóa và `UNIQUE(user_id, email_key)` ở Flyway V3?
- **Trả lời:** Gmail coi `le.cuong+work@gmail.com`, `LECUONG@googlemail.com` và `lecuong@gmail.com` là **cùng một hộp thư**. Nếu chỉ đặt `UNIQUE(user_id, email)` thô, cùng một user có thể liên kết trùng 1 hộp thư dưới 2 biến thể khác nhau, gây rối đồng bộ và vượt quota. `EmailNormalizer.normalizeKey()` chuẩn hóa domain `gmail.com`/`googlemail.com` (hạ chữ thường, bỏ dấu `.` ở local-part, bỏ hậu tố `+tag`, giữ nguyên cho domain Workspace khác) và Flyway V3 gộp sạch bản ghi cũ + gắn `uk_user_gmail_key`.

### 12. Vì sao Gmail giới hạn kết nối IMAP đồng thời và hệ thống phòng tránh như thế nào?
- **Trả lời:** Gmail áp dụng giới hạn cứng khoảng **15 kết nối IMAP đồng thời mỗi tài khoản**; vượt ngưỡng sẽ bị ngắt với lỗi `Too many simultaneous connections`. `DefaultMailConnectionFactory` dùng **`Semaphore` theo từng tài khoản** (`mail.gmail.imap.max-concurrent-per-account=10`, luôn dưới ngưỡng 15) kết hợp **IMAP Connection Pool** (`max-per-account=2` idle, `idle-seconds=180`). Permit được cấp trước khi mở/mượn và chắc chắn giải phóng trong `releaseCallback` khi `ImapConnection.close()` hoặc khi kết nối lỗi.

### 13. Vì sao Server TUYỆT ĐỐI không lưu/cache nội dung email vào cơ sở dữ liệu?
- **Trả lời:** (1) Bảo vệ quyền riêng tư tuyệt đối (ngay cả Admin hay người có quyền truy cập DB cũng không đọc được nội dung thư của người dùng); (2) Giảm bề mặt rủi ro rò rỉ dữ liệu nhạy cảm; (3) Đảm bảo tính nhất quán theo thời gian thực với Gmail IMAP (trạng thái đọc/sao/xóa luôn phản ánh nguồn gốc). Server chỉ giữ tối đa metadata đếm thư mục tạm trong RAM 120s (`folderRamCache`), không lưu subject/body/attachment vào DB.

### 14. Chuyện gì xảy ra nếu `AES_KEY` trên Server bị thay đổi hoặc ciphertext trong DB bị hỏng?
- **Trả lời:** `AesCipher.decrypt()` ném `AesDecryptionException` chuyên biệt.
  - Với OAuth2 (`OAuth2ServiceImpl.getFreshAccessToken`): bắt `AesDecryptionException`, chuyển `status = NEEDS_REAUTH`, ghi audit `GMAIL_NEEDS_REAUTH` và trả **`422 GMAIL_NEEDS_REAUTH`** (nếu có App Password giải mã được thì tự fallback) thay vì nổ `500`.
  - Với App Password (`MailCredentials.forMethod`): ném `ReauthRequiredException` (**`422`**) hướng dẫn người dùng cập nhật lại App Password, tuyệt đối không nổ `500`.

### 15. Vì sao mỗi lần mã hóa AES-256-GCM phải sinh IV (nonce) 12 byte mới?
- **Trả lời:** Trong chế độ **AES-GCM**, tái sử dụng cùng một `(Key, IV)` cho 2 bản rõ khác nhau sẽ làm lộ XOR của hai bản rõ và phá vỡ hoàn toàn khóa xác thực GHASH (cho phép giả mạo ciphertext). `AesCipher.encrypt()` luôn tạo `byte[12]` mới bằng `SecureRandom` cho mỗi lần mã hóa và ghép `[IV (12B) || ciphertext || GCM tag (16B)]` trước khi Base64.

### 16. Hệ thống chống XSS ở trang HTML callback OAuth2 bằng cách nào?
- **Trả lời:** Có 3 lớp phòng thủ: (1) Không bao giờ phản chiếu thô query `error` hay `error_description` từ Google; (2) `OAuth2ServiceImpl.renderHtmlResult()` thoát toàn bộ 5 ký tự HTML đặc biệt (`& < > " '`) theo chuẩn OWASP cho mọi chuỗi động (`title`, `maskedEmail`, `message`); (3) `OAuth2Controller` gắn header `Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'none'` cùng `Cache-Control: no-store`.

### 17. Hệ thống chống brute-force và spam đăng ký như thế nào? Có ảnh hưởng tới `users.enabled` không?
- **Trả lời:** `LoginRateLimiter` (Caffeine RAM) khóa tạm ứng dụng theo 3 phạm vi: (1) Đăng nhập theo `(username, IP)` với ngưỡng động `LOGIN_MAX_FAILED_ATTEMPTS` (mặc định 5 lần / 15 phút); (2) Đổi mật khẩu sai mật khẩu cũ theo `userId`; (3) Đăng ký mới theo IP (`register-create`, tối đa `mailapp.auth.register-rate-limit.max-attempts` / 15 phút, không bị reset khi đăng ký thành công). Khi vượt ngưỡng trả **`429 TOO_MANY_ATTEMPTS`** kèm header `Retry-After` và **không** thay đổi cột `users.enabled` trong DB.

### 18. Khi Admin xóa một User có nhiều Gmail OAuth2 (`EP-AD8`), hệ thống đảm bảo toàn vẹn dữ liệu ra sao?
- **Trả lời:** `AdminServiceImpl.deleteUser()` thực hiện theo trình tự chặt chẽ trong transaction: (1) Chặn tự xóa (`400 SELF_ACTION_FORBIDDEN`); (2) Khóa `FOR UPDATE` toàn bộ active Admin để chắc chắn không xóa Admin hoạt động cuối cùng (`400 LAST_ADMIN`); (3) Duyệt mọi `GmailAccount` có OAuth2 gọi `revokeToken` **best-effort** (lỗi mạng/Google 400 chỉ ghi audit `REVOKE_TOKEN_FAILED`, không chặn xóa); (4) Xóa cascade `gmail_accounts`, tách FK (`SET NULL`) ở `audit_logs.user_id` và `system_settings.updated_by` để không để dữ liệu mồ côi nhưng vẫn giữ lịch sử audit; (5) Xóa `users` và ghi `ADMIN_DELETE_USER`. JWT cũ của user bị xóa lập tức trả `401`.

### 19. Vì sao `MailConnectionFactory` KHÔNG retry lỗi xác thực nhưng lại retry lỗi mạng?
- **Trả lời:** Thử lại mật khẩu/token sai nhiều lần trong vài trăm ms sẽ khiến Google đánh dấu bất thường và tạm khóa tài khoản Gmail. Do đó Resilience4j `Retry` trong `DefaultMailConnectionFactory` chỉ retry tối đa 2 lần (backoff 300ms) với `MailNetworkException` (gồm timeout, DNS, kết nối mạng và lỗi tạm thời `[UNAVAILABLE]`), đồng thời `.ignoreExceptions(MailAuthException, ReauthRequiredException, ImapDisabledException, AuthenticationFailedException)`. Riêng trường hợp access token trong RAM hết hạn giữa chừng lúc `connect()`, factory chỉ evict cache và thử làm mới **đúng 1 lần** bằng `refresh_token`.

### 20. Java 21 Virtual Threads kết hợp với Jakarta Mail (Angus Mail) có vấn đề pinning không? Đã kiểm tra ra sao?
- **Trả lời:** Java 21 bật `spring.threads.virtual.enabled=true` rất hiệu quả cho tác vụ blocking socket I/O (IMAP/SMTP), nhưng `synchronized` bao quanh I/O sẽ gây **pin carrier thread** trên Java 21 (trước JEP 491 của Java 24).
  - Trong mã dự án, ta đã thay toàn bộ `synchronized` quanh HTTP/DB I/O (`OAuth2ServiceImpl.accountLocks`) và pool (`DefaultMailConnectionFactory.poolLock`) sang **`ReentrantLock`** nên mã dự án **không gây pinning**.
  - Với phần `synchronized` nội bộ của thư viện `angus-mail 2.0.3`, đã đo thực nghiệm bằng `-Djdk.tracePinnedThreads=short` trên 4 kết nối IMAPS song song bằng Virtual Threads (`M07MailFactoryAuditRegressionTest#M07-REG-09`): cả 4 luồng hoàn tất đồng thời trong **360ms**, không deadlock và không có pinning trong mã ứng dụng.

