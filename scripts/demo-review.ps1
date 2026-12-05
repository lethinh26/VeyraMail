<#
.SYNOPSIS
    Kịch bản chạy demo từng bước phục vụ quay video review 3 module: M02, M06, M07.
    Tương thích Windows PowerShell 5.1. Tự động che JWT/mật khẩu/client_id/state.

.USAGE
    powershell -ExecutionPolicy Bypass -File .\scripts\demo-review.ps1
    powershell -ExecutionPolicy Bypass -File .\scripts\demo-review.ps1 -BaseUrl https://localhost:8443
#>
param(
    [string]$BaseUrl = "https://localhost:8443",
    [switch]$SkipPause
)

$ErrorActionPreference = 'Continue'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

function Pause-Step([string]$Prompt = "Nhấn Enter để tiếp tục bước kế tiếp...") {
    if (-not $SkipPause) {
        Write-Host ""
        Read-Host $Prompt | Out-Null
    }
}

function Show-Banner([string]$Title) {
    Write-Host ""
    Write-Host ("=" * 76) -ForegroundColor Cyan
    Write-Host "  $Title" -ForegroundColor Yellow
    Write-Host ("=" * 76) -ForegroundColor Cyan
}

function Mask-Secrets([string]$Text) {
    if ([string]::IsNullOrEmpty($Text)) { return $Text }
    $masked = $Text `
        -replace '("accessToken"\s*:\s*")[^"]+', '$1<REDACTED_JWT>' `
        -replace '("pollToken"\s*:\s*")[^"]+', '$1<REDACTED_POLL_TOKEN>' `
        -replace '(client_id=)[^&"]+', '$1<REDACTED_CLIENT_ID>' `
        -replace '(state=)[^&"]+', '$1<REDACTED_STATE>' `
        -replace '(code_challenge=)[^&"]+', '$1<REDACTED_PKCE>'
    return $masked
}

function Invoke-Api {
    param(
        [string]$Method = "GET",
        [string]$Path,
        [hashtable]$Body = $null,
        [string]$Bearer = $null,
        [string]$ContentType = "application/json",
        [string]$RawBody = $null
    )
    $url = "$BaseUrl$Path"
    $tmpFile = $null
    try {
        $curlArgs = @('-s', '-k', '-w', "`nHTTP_STATUS:%{http_code}", '-X', $Method)
        if ($Bearer) { $curlArgs += @('-H', "Authorization: Bearer $Bearer") }
        if ($null -ne $Body -or -not [string]::IsNullOrEmpty($RawBody)) {
            $tmpFile = Join-Path ([System.IO.Path]::GetTempPath()) ("demo-req-" + [guid]::NewGuid().ToString("N") + ".tmp")
            $payload = if (-not [string]::IsNullOrEmpty($RawBody)) { $RawBody } else { ($Body | ConvertTo-Json -Compress -Depth 6) }
            [System.IO.File]::WriteAllText($tmpFile, $payload, [System.Text.UTF8Encoding]::new($false))
            $curlArgs += @('-H', "Content-Type: $ContentType", '--data-binary', "@$tmpFile")
        }
        $curlArgs += $url
        $raw = ((& curl.exe @curlArgs) -join "`n")
        $parts = $raw -split "HTTP_STATUS:"
        $bodyText = $parts[0].TrimEnd()
        $statusCode = if ($parts.Length -gt 1) { [int]$parts[$parts.Length - 1].Trim() } else { 0 }
        return [pscustomobject]@{
            Status = $statusCode
            Body   = $bodyText
        }
    } finally {
        if ($tmpFile) { Remove-Item $tmpFile -Force -ErrorAction SilentlyContinue }
    }
}

$ts = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$demoUser = "demo_review_$ts"
$demoEmail = "$demoUser@example.com"
$pass1 = "DemoPass1!$ts"
$pass2 = "DemoPass2@$ts"

Show-Banner "BƯỚC 0: KIỂM TRA SỨC KHỎE SERVER & CẤU HÌNH CÔNG KHAI"
$health = Invoke-Api -Method GET -Path "/actuator/health"
Write-Host "[GET /actuator/health] HTTP $($health.Status) => $($health.Body)" -ForegroundColor Green
$pubCfg = Invoke-Api -Method GET -Path "/api/public/config"
Write-Host "[GET /api/public/config] HTTP $($pubCfg.Status) => $($pubCfg.Body)" -ForegroundColor Green
if ($health.Status -ne 200) {
    Write-Host "Server chưa sẵn sàng tại $BaseUrl. Hãy chạy 'docker compose up -d --build' trước." -ForegroundColor Red
    exit 1
}
Pause-Step

# ==============================================================================
# PHẦN 1: MODULE M02 — XÁC THỰC TÀI KHOẢN HỆ THỐNG (CHẠY TỰ ĐỘNG 100%)
# ==============================================================================

Show-Banner "BƯỚC 1 [M02 / EP-A1]: ĐĂNG KÝ TÀI KHOẢN MỚI + KIỂM TRA BIÊN (409 / 415 / 413)"
Write-Host "-> Đăng ký user '$demoUser' (cố tình gửi role='ADMIN' để chứng minh chống Mass Assignment):"
$reg = Invoke-Api -Method POST -Path "/api/auth/register" -Body @{
    username = $demoUser
    email    = $demoEmail
    password = $pass1
    fullName = "Lê Thanh Cường (Demo)"
    role     = "ADMIN"
}
Write-Host "   HTTP $($reg.Status) => $($reg.Body)" -ForegroundColor Green

Write-Host "-> Đăng ký trùng username khác HOA/THƯỜNG ('$($demoUser.ToUpper())') phải trả 409:"
$regDup = Invoke-Api -Method POST -Path "/api/auth/register" -Body @{
    username = $demoUser.ToUpper()
    email    = "${demoUser}_dup@example.com"
    password = $pass1
    fullName = "Duplicate Case"
}
Write-Host "   HTTP $($regDup.Status) => $($regDup.Body)" -ForegroundColor Cyan

Write-Host "-> Gửi sai Content-Type (text/plain) phải trả 415:"
$reg415 = Invoke-Api -Method POST -Path "/api/auth/register" -ContentType "text/plain" -RawBody "username=abc"
Write-Host "   HTTP $($reg415.Status) => $($reg415.Body)" -ForegroundColor Cyan

Write-Host "-> Gửi payload JSON > 64 KB phải trả 413:"
$bigJson = '{"username":"big","password":"Pass1234!","email":"big@a.com","fullName":"' + ('A' * 70000) + '"}'
$reg413 = Invoke-Api -Method POST -Path "/api/auth/register" -RawBody $bigJson
Write-Host "   HTTP $($reg413.Status) => $($reg413.Body)" -ForegroundColor Cyan
Pause-Step

Show-Banner "BƯỚC 2 [M02 / EP-A2]: ĐĂNG NHẬP SAI (401) VÀ ĐÚNG (200 + JWT)"
Write-Host "-> Đăng nhập sai mật khẩu (phải trả 401 chung, không lộ tài khoản):"
$badLogin = Invoke-Api -Method POST -Path "/api/auth/login" -Body @{
    username = $demoUser
    password = "WrongPassword999!"
}
Write-Host "   HTTP $($badLogin.Status) => $($badLogin.Body)" -ForegroundColor Cyan

Write-Host "-> Đăng nhập đúng mật khẩu:"
$okLogin = Invoke-Api -Method POST -Path "/api/auth/login" -Body @{
    username = $demoUser
    password = $pass1
}
$loginObj = $okLogin.Body | ConvertFrom-Json
$oldJwt = $loginObj.accessToken
$demoUserId = $loginObj.user.id
Write-Host "   HTTP $($okLogin.Status) => $(Mask-Secrets $okLogin.Body)" -ForegroundColor Green
Pause-Step

Show-Banner "BƯỚC 3 [M02 / EP-A3]: LẤY THÔNG TIN USER HIỆN TẠI (GET /api/auth/me)"
$meNoTok = Invoke-Api -Method GET -Path "/api/auth/me"
Write-Host "-> Không có Bearer token: HTTP $($meNoTok.Status) => $($meNoTok.Body)" -ForegroundColor Cyan

$meOk = Invoke-Api -Method GET -Path "/api/auth/me" -Bearer $oldJwt
Write-Host "-> Có Bearer token hợp lệ (không lộ passwordHash): HTTP $($meOk.Status) => $($meOk.Body)" -ForegroundColor Green
Pause-Step

Show-Banner "BƯỚC 4 [M02 / EP-A4]: ĐỔI MẬT KHẨU & CHỨNG MINH JWT CŨ BỊ VÔ HIỆU (401)"
Write-Host "-> Gửi POST /api/auth/change-password:"
$cp = Invoke-Api -Method POST -Path "/api/auth/change-password" -Bearer $oldJwt -Body @{
    currentPassword = $pass1
    newPassword     = $pass2
}
$cpObj = $cp.Body | ConvertFrom-Json
$newJwt = $cpObj.accessToken
Write-Host "   HTTP $($cp.Status) => $(Mask-Secrets $cp.Body)" -ForegroundColor Green

Write-Host "-> Thử gọi lại GET /api/auth/me bằng JWT CŨ (phải trả 401 do token_version đã tăng):"
$meOld = Invoke-Api -Method GET -Path "/api/auth/me" -Bearer $oldJwt
Write-Host "   HTTP $($meOld.Status) => $($meOld.Body)" -ForegroundColor Yellow

Write-Host "-> Gọi GET /api/auth/me bằng JWT MỚI (phải trả 200 OK):"
$meNew = Invoke-Api -Method GET -Path "/api/auth/me" -Bearer $newJwt
Write-Host "   HTTP $($meNew.Status) => $($meNew.Body)" -ForegroundColor Green
Pause-Step

Show-Banner "BƯỚC 5 [M02 / RATE LIMIT]: KÍCH HOẠT KHÓA TẠM 429 + RETRY-AFTER"
$rlUser = "rl_demo_$ts"
Write-Host "-> Gửi 6 lần đăng nhập sai liên tiếp cho '$rlUser' để bật 429:"
for ($i = 1; $i -le 6; $i++) {
    $attempt = Invoke-Api -Method POST -Path "/api/auth/login" -Body @{
        username = $rlUser
        password = "WrongPassword$i!"
    }
    Write-Host "   Lần $i => HTTP $($attempt.Status) | $($attempt.Body)"
}
Pause-Step

# ==============================================================================
# PHẦN 2: MODULE M06 & M07 — PHẦN CẦN GMAIL THẬT & TRÌNH DUYỆT (TÁCH RIÊNG RÕ)
# ==============================================================================

Show-Banner "BƯỚC 6 [M06 / EP-O1 & EP-O2]: BẮT ĐẦU OAUTH2 PKCE + KIỂM TRA CHỐNG XSS CALLBACK"
Write-Host "-> Kiểm tra callback với payload XSS (<script>alert(1)</script>) và header CSP:"
$cbHeaders = & curl.exe -s -k -D - -o NUL "$BaseUrl/api/oauth2/callback?error=%3Cscript%3Ealert(1)%3C/script%3E&state=invalid"
$csp = ($cbHeaders -split "`r?`n" | Where-Object { $_ -match '^Content-Security-Policy:' }) -join '; '
Write-Host "   Header bảo vệ: $csp" -ForegroundColor Green

Write-Host "-> Gọi GET /api/oauth2/authorize-url:"
$o1 = Invoke-Api -Method GET -Path "/api/oauth2/authorize-url" -Bearer $newJwt
Write-Host "   HTTP $($o1.Status) => $(Mask-Secrets $o1.Body)" -ForegroundColor Green

Write-Host ""
Write-Host ">>> [PHẦN CẦN NGƯỜI DÙNG + GMAIL THẬT + TRÌNH DUYỆT] <<<" -ForegroundColor Magenta
$doRealOAuth = if ($SkipPause) { "N" } else { Read-Host "Bạn có muốn mở trình duyệt để liên kết Gmail test thật ngay bây giờ không? (Y/N)" }
$linkedGmailId = $null
if ($doRealOAuth -match '^[Yy]$' -and $o1.Status -eq 200) {
    $o1Obj = $o1.Body | ConvertFrom-Json
    Write-Host "-> Đang mở trình duyệt mặc định tới màn hình cấp quyền Google OAuth2 (PKCE S256)..." -ForegroundColor Yellow
    Start-Process $o1Obj.authorizeUrl
    Pause-Step "Hoàn tất đồng ý cấp quyền trên trình duyệt (thấy trang 'Liên kết thành công'), sau đó nhấn Enter..."

    Show-Banner "BƯỚC 7 [M06]: XEM DANH SÁCH GMAIL ĐÃ LIÊN KẾT & KIỂM TRA KẾT NỐI (M07)"
    $listGmail = Invoke-Api -Method GET -Path "/api/gmail-accounts" -Bearer $newJwt
    Write-Host "-> GET /api/gmail-accounts: HTTP $($listGmail.Status)" -ForegroundColor Green
    Write-Host "   $($listGmail.Body)"
    $gmailArr = $listGmail.Body | ConvertFrom-Json
    if ($gmailArr -and $gmailArr.Count -gt 0) {
        $linkedGmailId = $gmailArr[0].id
        Write-Host "-> Kiểm tra kết nối IMAP/SMTP thật (GET /api/gmail-accounts/$linkedGmailId/oauth2-selftest):"
        $selftest = Invoke-Api -Method GET -Path "/api/gmail-accounts/$linkedGmailId/oauth2-selftest" -Bearer $newJwt
        Write-Host "   HTTP $($selftest.Status) => $($selftest.Body)" -ForegroundColor Green
    }
    Pause-Step
}

Show-Banner "BƯỚC 8 [M06 / EP-G3]: XÓA LIÊN KẾT GMAIL OAUTH2 (KÈM THU HỒI TOKEN)"
if ($linkedGmailId) {
    $delGmail = Invoke-Api -Method DELETE -Path "/api/gmail-accounts/$linkedGmailId" -Bearer $newJwt
    Write-Host "-> DELETE /api/gmail-accounts/$linkedGmailId => HTTP $($delGmail.Status) (204 No Content = thành công)" -ForegroundColor Green
} else {
    Write-Host "-> Chưa liên kết Gmail thật trong phiên này -> demo chống IDOR / missing ID (404):"
    $del404 = Invoke-Api -Method DELETE -Path "/api/gmail-accounts/999999" -Bearer $newJwt
    Write-Host "   DELETE /api/gmail-accounts/999999 => HTTP $($del404.Status) => $($del404.Body)" -ForegroundColor Cyan
}
Pause-Step

Show-Banner "BƯỚC 9 [M06 / EP-AD8]: ADMIN XÓA USER '$demoUser' (id=$demoUserId)"
Write-Host "-> Thử gọi bằng tài khoản USER thường trước (phải bị chặn 403 FORBIDDEN):"
$ad403 = Invoke-Api -Method DELETE -Path "/api/admin/users/$demoUserId" -Bearer $newJwt
Write-Host "   HTTP $($ad403.Status) => $($ad403.Body)" -ForegroundColor Cyan

Write-Host ""
Write-Host ">>> [PHẦN TÙY CHỌN: ĐĂNG NHẬP ADMIN ĐỂ XÓA USER DEMO VỪA TẠO] <<<" -ForegroundColor Magenta
$doAdminDel = if ($SkipPause) { "N" } else { Read-Host "Bạn có muốn nhập tài khoản ADMIN để thực hiện EP-AD8 xóa user demo (id=$demoUserId) không? (Y/N)" }
if ($doAdminDel -match '^[Yy]$') {
    $adminUser = Read-Host "Nhập username Admin (mặc định: admin)"
    if ([string]::IsNullOrWhiteSpace($adminUser)) { $adminUser = "admin" }
    $secPass = Read-Host "Nhập mật khẩu Admin (ẩn khi gõ)" -AsSecureString
    $bstr = [System.Runtime.InteropServices.Marshal]::SecureStringToBSTR($secPass)
    try {
        $adminPassPlain = [System.Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
        $adLogin = Invoke-Api -Method POST -Path "/api/auth/login" -Body @{
            username = $adminUser
            password = $adminPassPlain
        }
        $adminPassPlain = $null
    } finally {
        [System.Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }

    if ($adLogin.Status -eq 200) {
        $adminJwt = ($adLogin.Body | ConvertFrom-Json).accessToken
        Write-Host "-> Đăng nhập Admin thành công (token đã che)." -ForegroundColor Green
        $adDel = Invoke-Api -Method DELETE -Path "/api/admin/users/$demoUserId" -Bearer $adminJwt
        Write-Host "-> DELETE /api/admin/users/$demoUserId => HTTP $($adDel.Status) (204 No Content)" -ForegroundColor Green
        $checkDeletedJwt = Invoke-Api -Method GET -Path "/api/auth/me" -Bearer $newJwt
        Write-Host "-> Kiểm tra JWT cũ của user đã bị xóa trên /api/auth/me => HTTP $($checkDeletedJwt.Status) (401)" -ForegroundColor Yellow
    } else {
        Write-Host "-> Đăng nhập Admin thất bại: HTTP $($adLogin.Status) => $($adLogin.Body)" -ForegroundColor Red
    }
}

Show-Banner "HOÀN TẤT KỊCH BẢN DEMO REVIEW M02 / M06 / M07"
Write-Host "Gợi ý chạy test kết nối Gmail thật (M07 - AM-4361): .\Mail Server\scripts\test-real-gmail.ps1" -ForegroundColor Gray
