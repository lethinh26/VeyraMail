package com.mailapp.controller;

import com.mailapp.dto.AuthorizeUrlResponse;
import com.mailapp.exception.AppException;
import com.mailapp.exception.ErrorResponse;
import com.mailapp.model.User;
import com.mailapp.model.LinkIntent;
import com.mailapp.oauth2.OAuth2Service;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Controller xử lý các luồng Google OAuth2 (EP-O1 và EP-O2).
 *
 * @author Lê Thanh Cường (Module M06)
 */
@RestController
@RequestMapping("/api/oauth2")
@Tag(name = "Google OAuth2", description = "Luồng ủy quyền Google OAuth2 (PKCE S256), polling và callback (EP-O1, EP-O2)")
public class OAuth2Controller {

    private final OAuth2Service oauth2Service;

    public OAuth2Controller(OAuth2Service oauth2Service) {
        this.oauth2Service = oauth2Service;
    }

    /**
     * [EP-O1] Lấy URL uỷ quyền Google OAuth2 cho người dùng đang đăng nhập.
     * Yêu cầu xác thực Bearer JWT.
     */
    @GetMapping("/authorize-url")
    @Operation(summary = "Tạo URL ủy quyền Google OAuth2 (EP-O1)",
            description = "Sinh URL ủy quyền kèm PKCE S256, state 192-bit dùng 1 lần (TTL 5 phút) và pollToken 256-bit gắn chủ sở hữu.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Sinh URL ủy quyền thành công"),
            @ApiResponse(responseCode = "400", description = "Tham số không hợp lệ (VALIDATION_ERROR)", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "OAuth2 bị tắt (FEATURE_DISABLED)", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Không tìm thấy hộp thư mục tiêu (ACCOUNT_NOT_FOUND)", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "Vượt giới hạn MAX_GMAIL_PER_USER (GMAIL_LIMIT_REACHED)", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "Thiếu cấu hình Google OAuth2 (GOOGLE_CONFIG_MISSING)", content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    public ResponseEntity<AuthorizeUrlResponse> getAuthorizeUrl(
            @RequestParam(value = "accountId", required = false) Long accountId,
            @RequestParam(value = "intent", required = false) LinkIntent intent,
            @AuthenticationPrincipal User currentUser) {
        if (currentUser == null) {
            throw new AppException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Chưa xác thực người dùng.");
        }
        AuthorizeUrlResponse response = intent != null
                ? oauth2Service.getAuthorizeUrl(currentUser.getId(), accountId, intent)
                : (accountId != null)
                ? oauth2Service.getAuthorizeUrl(currentUser.getId(), accountId)
                : oauth2Service.getAuthorizeUrl(currentUser.getId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    public ResponseEntity<AuthorizeUrlResponse> getAuthorizeUrl(User currentUser) {
        return getAuthorizeUrl(null, null, currentUser);
    }

    @GetMapping("/link/poll")
    public ResponseEntity<OAuth2Service.LinkPollResponse> pollLink(
            @RequestParam("pollToken") String pollToken,
            @AuthenticationPrincipal User currentUser) {
        if (currentUser == null) {
            throw new AppException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Chưa xác thực người dùng.");
        }
        OAuth2Service.LinkPollResponse result = oauth2Service.pollLink(pollToken, currentUser.getId());
        return ResponseEntity.status("PENDING".equals(result.status()) ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(result);
    }

    /**
     * [EP-O2] Endpoint callback do Google chuyển hướng về trình duyệt sau khi hoàn tất cấp quyền.
     * Công khai (permitAll), không nhận JWT. Bảo vệ bằng CSRF state và PKCE code_verifier.
     * Luôn trả về HTTP 200 kèm HTML thân thiện hiển thị trực tiếp cho người dùng.
     */
    @GetMapping(value = "/callback", produces = MediaType.TEXT_HTML_VALUE)
    @Operation(summary = "Callback OAuth2 từ Google (EP-O2)",
            description = "Endpoint công khai đổi code + code_verifier lấy token, xác minh scope Gmail & Gmail profile, mã hóa AES-256-GCM refresh_token và trả HTML đã thoát XSS kèm header CSP.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Trang HTML thông báo kết quả liên kết (Content-Security-Policy nghiêm ngặt)"),
            @ApiResponse(responseCode = "406", description = "Header Accept không tương thích text/html (NOT_ACCEPTABLE)")
    })
    public ResponseEntity<String> handleCallback(
            @RequestParam(value = "code", required = false) String code,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "error", required = false) String error,
            @RequestParam(value = "error_description", required = false) String errorDescription) {

        String resultHtml = oauth2Service.handleCallback(code, state, error, errorDescription);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src data:; frame-ancestors 'none'")
                .body(resultHtml);
    }
}
