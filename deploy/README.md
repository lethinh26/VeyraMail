# CI/CD production và phát hành Windows

## 1. Workflow

- **Server CI and deploy** (.github/workflows/server-deploy.yml): push lên main sẽ chạy test Server, build Docker image theo commit SHA, chạy thử MySQL và HTTPS trong runner, kiểm tra lần deploy thứ hai không đổi khóa/chứng chỉ, sau đó chuyển đúng image đã test qua SSH lên VPS. Pull request thay đổi Server/deploy chỉ chạy CI, không deploy.
- **Release Windows client** (.github/workflows/windows-release.yml): push tag dạng vMAJOR.MINOR.PATCH trên main sẽ lấy URL và chứng chỉ công khai của production qua SSH đã xác thực, kiểm tra HTTPS, chạy test Client, đóng gói EXE Windows x64 với Java 21 runtime, rồi đưa installer và checksum SHA-256 lên GitHub Releases. Không cần cài Java trên máy người dùng.

Hai workflow có thể chạy lại từ tab Actions. Deploy dùng đúng hai service mysql và mail-server; Client không được triển khai lên VPS.

## 2. Chuẩn bị VPS lần đầu

Môi trường mặc định: Linux x86_64, Docker Engine, Docker Compose v2 hỗ trợ up --wait, Bash, tar, openssl, flock (util-linux) và SSH server có host key ED25519. Tài khoản SSH cần quyền chạy Docker và ghi vào thư mục triển khai riêng. Quyền Docker tương đương quyền quản trị máy.

Ví dụ trên VPS, thay tên user và đường dẫn cho đúng:

    sudo install -d -m 700 -o deploy -g deploy /opt/veyramail
    docker version
    docker compose version

Mở cổng SSH đã chọn và cổng HTTPS của ứng dụng (mặc định TCP 8443) trên firewall/cloud security group. MySQL chỉ có mạng nội bộ Docker, không mở cổng 3306 ra internet.

Đảm bảo còn ít nhất 2 GiB trên filesystem chứa Docker/containerd và thư mục triển khai. Job preflight hiển thị df và docker system df để chẩn đoán, không tự prune image, container hoặc volume của dự án khác. Có thể chạy Server CI and deploy thủ công với diagnostics_only=true để chỉ kiểm tra VPS, không build hoặc deploy.

Production dùng MySQL 8.0.46 Debian (amd64), cố định digest để CI và VPS chạy cùng image. Bản Oracle Linux 9 mặc định của mysql:8.0 yêu cầu CPU x86-64-v2 và không chạy được trên VPS hiện tại; không xóa volume database để xử lý lỗi tương thích CPU.

GitHub repository → Settings → Secrets and variables → Actions → Secrets:

| Secret | Giá trị |
| --- | --- |
| VPS_HOST | IP hoặc hostname SSH |
| VPS_PORT | Cổng SSH (ví dụ 22) |
| VPS_USER | User SSH có quyền deploy |
| VPS_SSH_KEY | Nội dung private key SSH không yêu cầu passphrase, dùng riêng cho deploy |
| VPS_WORKDIR | Đường dẫn tuyệt đối riêng, ví dụ /opt/veyramail (không có khoảng trắng) |

**Thêm VPS_SSH_HOST_FINGERPRINT vào repository Secrets hoặc Variables.** Lấy fingerprint ED25519 trực tiếp trên VPS qua phiên SSH đã tin cậy hoặc console của nhà cung cấp:

    sudo ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub -E sha256

Sao chép chuỗi SHA256:... (hoặc toàn bộ dòng kết quả ssh-keygen) vào tab Secrets hoặc Variables. Nếu có cả hai, workflow ưu tiên Secret. Workflow từ chối host key khác fingerprint; không bỏ qua SSH host verification.

Repository variable VPS_PUBLIC_URL của production: https://veyramail.lethinh.tech. URL phải là HTTPS origin, không kèm path. Hỗ trợ reverse proxy/Cloudflare dùng CA công khai và kết nối trực tiếp với chứng chỉ tự ký. Nếu bỏ trống, workflow lấy https://VPS_HOST:8443. SERVER_PORT trong .env là cổng origin trên VPS, không cần đổi sang 443 khi reverse proxy đã chuyển tiếp tới cổng origin hiện có. GOOGLE_REDIRECT_URI dùng URL public: https://veyramail.lethinh.tech/api/oauth2/callback.

## 3. Triển khai

Merge thay đổi vào main, push lên GitHub; hoặc vào Actions → Server CI and deploy → Run workflow (chọn main).

Lần đầu workflow tạo .env ngay trên VPS với mật khẩu MySQL, JWT secret, AES key, keystore password, mật khẩu admin ngẫu nhiên và cấu hình HTTPS. Các lần sau dùng lại file đó. Không tải .env, private key TLS hay dữ liệu database lên GitHub.

Các thành phần bền vững:

- .env (quyền 600): các bí mật và cấu hình runtime.
- compose.yml, deployment.env và current-image: cấu hình và image SHA của lần deploy thành công.
- public/mailapp.cer và public/server-url.txt: thông tin kết nối công khai dùng để đóng gói installer.
- Docker volumes veyramail_mysql_data, veyramail_server_certs và veyramail_mail_audit_receipts.

Kiểm tra trạng thái tại VPS:

    cd /opt/veyramail
    docker compose -p veyramail --env-file .env --env-file deployment.env -f compose.yml ps
    docker compose -p veyramail --env-file .env --env-file deployment.env -f compose.yml logs --tail 100 mail-server

Lấy mật khẩu admin ban đầu qua SSH đáng tin cậy (không dán vào GitHub/log/chat):

    grep '^ADMIN_INITIAL_PASSWORD=' /opt/veyramail/.env

Đăng nhập admin và đổi mật khẩu ngay. Nếu dùng Google OAuth2, cấu hình GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET và GOOGLE_REDIRECT_URI trong .env trên VPS, khai báo redirect URI tương ứng tại Google Cloud Console, rồi chạy lại workflow deploy. Không thay DB_PASSWORD, AES_KEY, JWT_SECRET hoặc KEYSTORE_PASSWORD tùy tiện sau khi có dữ liệu.

**Backup/rollback:** giữ bản sao an toàn của .env và các volume, đặc biệt database và keystore; không chạy docker compose down -v trên production. Workflow thử quay lại image server thành công trước đó nếu deploy mới không healthy. Flyway migration đã áp dụng không được tự đảo ngược, vì vậy rollback image có thể không đủ nếu schema không tương thích. Cần backup trước thay đổi schema phá vỡ tương thích. Đây là thiết lập cho một stack production mới; không tự nhập dữ liệu từ stack MySQL cũ có tên/project volume khác.

Chứng chỉ tự ký được tạo một lần, có SAN đúng hostname/IP và có hạn 365 ngày. Phải chủ động gia hạn/thay chứng chỉ, cập nhật thông tin pin của client và phát hành bản client mới trước khi hết hạn. Workflow không tự thay keystore, tránh làm client đã cài mất kết nối.

## 4. Phát hành Windows

Sau khi server deploy thành công và endpoint HTTPS truy cập được từ internet:

    git switch main
    git pull --ff-only
    git tag -a v1.0.0 -m "Release v1.0.0"
    git push origin v1.0.0

Chọn số phiên bản mới cho từng bản, theo dạng v1.2.3 (major/minor tối đa 255, patch tối đa 65535). Tag phải trỏ tới commit thuộc main.

Vào GitHub → Releases → v1.0.0 để tải VeyraMail-1.0.0-windows-x64.exe và file .sha256 tương ứng. Có thể tải cùng file từ artifact của Actions trong 14 ngày. EXE có shortcut Start Menu/Desktop, cài theo user và upgrade UUID cố định. Bộ cài chưa ký Authenticode; Windows có thể hiển thị cảnh báo SmartScreen.

Installer chứa JAR, dependencies, Java runtime, URL mặc định và chứng chỉ origin công khai. Client tin CA chuẩn của Java và chứng chỉ origin bổ sung; vẫn kiểm tra hostname, không bật insecure. Cấu hình kết nối đã lưu từ phiên bản cũ vẫn được ưu tiên; nếu chuyển server, cập nhật server.url/cert.path trong cấu hình Client. Đổi IP nhưng giữ domain hoặc gia hạn chứng chỉ CA công khai không cần build lại EXE.

Nếu chưa deploy, endpoint sai, host key SSH không khớp hoặc TLS không hợp lệ, release workflow dừng thay vì phát hành bộ cài sai cấu hình. Sau khi sửa nguyên nhân, rerun workflow của tag đó.
