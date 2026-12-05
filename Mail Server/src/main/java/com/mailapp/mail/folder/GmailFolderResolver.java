package com.mailapp.mail.folder;

import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Phân giải thư mục Gmail theo chuẩn RFC 6154 (Special-Use Attributes).
 * Hỗ trợ nhận diện các thư mục đặc biệt (\Sent, \Trash, \Drafts, \Junk, \All, \Flagged)
 * bất kể ngôn ngữ giao diện của tài khoản Gmail (tiếng Anh, tiếng Việt, v.v.).
 * Cung cấp cơ chế fallback theo danh sách tên phổ biến nếu server không trả thuộc tính.
 *
 * @author Lê Thanh Cường (Module M07)
 */
@Component
public class GmailFolderResolver {

    private static final Logger log = LoggerFactory.getLogger(GmailFolderResolver.class);

    public static final class MissingSpecialFolderException extends MessagingException {
        public MissingSpecialFolderException(SpecialFolder folder) {
            super("Không thể phân giải thư mục Gmail: " + folder);
        }
    }

    public enum SpecialFolder {
        INBOX("\\Inbox"),
        SENT("\\Sent"),
        DRAFTS("\\Drafts"),
        TRASH("\\Trash"),
        SPAM("\\Junk"),
        STARRED("\\Flagged"),
        ALL_MAIL("\\All");

        private final String rfcAttribute;

        SpecialFolder(String rfcAttribute) {
            this.rfcAttribute = rfcAttribute;
        }

        public String getRfcAttribute() {
            return rfcAttribute;
        }
    }

    private static final Map<SpecialFolder, List<String>> FALLBACK_NAMES = new EnumMap<>(SpecialFolder.class);

    static {
        FALLBACK_NAMES.put(SpecialFolder.INBOX, List.of("INBOX", "Inbox", "Hộp thư đến", "Posteingang", "Boîte de réception"));
        FALLBACK_NAMES.put(SpecialFolder.SENT, List.of(
                "[Gmail]/Sent Mail", "[Gmail]/Thư đã gửi", "[Google Mail]/Sent Mail",
                "[Gmail]/Messages envoyés", "[Gmail]/Gesendet", "[Google Mail]/Gesendet",
                "[Gmail]/Enviados", "[Gmail]/送信済みメール", "[Gmail]/已发邮件", "[Gmail]/보낸편지함",
                "Sent", "Sent Mail", "Sent Messages"));
        FALLBACK_NAMES.put(SpecialFolder.DRAFTS, List.of(
                "[Gmail]/Drafts", "[Gmail]/Thư nháp", "[Google Mail]/Drafts",
                "[Gmail]/Brouillons", "[Gmail]/Entwürfe", "[Google Mail]/Entwürfe",
                "[Gmail]/Borradores", "[Gmail]/下書き", "[Gmail]/草稿", "[Gmail]/임시보관함",
                "Drafts"));
        FALLBACK_NAMES.put(SpecialFolder.TRASH, List.of(
                "[Gmail]/Trash", "[Gmail]/Thùng rác", "[Gmail]/Bin",
                "[Google Mail]/Trash", "[Google Mail]/Bin",
                "[Gmail]/Corbeille", "[Gmail]/Papierkorb", "[Google Mail]/Papierkorb",
                "[Gmail]/Papelera", "[Gmail]/Lixeira", "[Gmail]/ゴミ箱", "[Google Mail]/ゴミ箱",
                "[Gmail]/已删除邮件", "[Gmail]/휴지통",
                "Trash", "Deleted Messages"));
        FALLBACK_NAMES.put(SpecialFolder.SPAM, List.of(
                "[Gmail]/Spam", "[Gmail]/Thư rác", "[Google Mail]/Spam",
                "[Gmail]/迷惑メール", "[Gmail]/垃圾邮件", "[Gmail]/스팸함",
                "Spam", "Junk"));
        FALLBACK_NAMES.put(SpecialFolder.STARRED, List.of(
                "[Gmail]/Starred", "[Gmail]/Có gắn dấu sao", "[Google Mail]/Starred",
                "[Gmail]/Suivis", "[Gmail]/Markiert", "[Gmail]/Destacados", "[Gmail]/スター付き",
                "Starred"));
        FALLBACK_NAMES.put(SpecialFolder.ALL_MAIL, List.of(
                "[Gmail]/All Mail", "[Gmail]/Tất cả thư", "[Google Mail]/All Mail",
                "[Gmail]/Tous les messages", "[Gmail]/Alle Nachrichten", "[Google Mail]/Alle Nachrichten",
                "[Gmail]/Todos", "[Gmail]/すべてのメール", "[Gmail]/所有邮件", "[Gmail]/전체보관함",
                "All Mail", "Archive"));
    }

    /**
     * Phân giải và tìm Folder tương ứng trên Gmail Store.
     *
     * @param store Store IMAP đã kết nối
     * @param target thư mục đặc biệt cần tìm
     * @return Folder tương ứng
     * @throws MessagingException khi không tìm thấy hoặc xảy ra lỗi kết nối
     */
    public Folder resolve(Store store, SpecialFolder target) throws MessagingException {
        Objects.requireNonNull(store, "Store không được null");
        Objects.requireNonNull(target, "SpecialFolder không được null");

        // Inbox luôn chuẩn theo giao thức IMAP, không cần LIST
        if (target == SpecialFolder.INBOX) {
            return store.getFolder("INBOX");
        }

        // Mỗi lần gọi resolve() riêng lẻ phải LIST một lần. listFolders() dùng overload
        // bên dưới để tái dùng cùng một kết quả LIST cho toàn bộ thư mục đặc biệt.
        Folder[] allFolders = store.getDefaultFolder().list("*");
        return resolve(store, allFolders, target);
    }

    /**
     * Phân giải thư mục đặc biệt từ danh sách folder đã lấy sẵn bằng một lệnh LIST("*").
     *
     * @param store      Store IMAP, chỉ dùng cho INBOX và fallback theo tên
     * @param allFolders kết quả LIST("*") của store.getDefaultFolder()
     * @param target     thư mục đặc biệt cần tìm
     */
    public Folder resolve(Store store, Folder[] allFolders, SpecialFolder target) throws MessagingException {
        Objects.requireNonNull(store, "Store không được null");
        Objects.requireNonNull(target, "SpecialFolder không được null");

        // 1. Inbox luôn chuẩn theo giao thức IMAP
        if (target == SpecialFolder.INBOX) {
            return store.getFolder("INBOX");
        }

        // 2. Phân giải theo thuộc tính RFC 6154 từ danh sách có sẵn (không LIST lại)
        if (allFolders != null) {
            for (Folder folder : allFolders) {
                if (hasAttribute(folder, target.getRfcAttribute())) {
                    log.debug("Phân giải thư mục {} theo RFC 6154 thành công: {}", target, folder.getFullName());
                    return folder;
                }
            }
        }

        // 3. Fallback: Ưu tiên tìm khớp ngay trong allFolders đã prefetch (0 round-trip mạng),
        // rồi mới gọi store.getFolder(candidate).exists() nếu cần.
        List<String> candidates = FALLBACK_NAMES.getOrDefault(target, Collections.emptyList());
        if (allFolders != null) {
            for (String candidate : candidates) {
                for (Folder folder : allFolders) {
                    if (folder != null && folder.getFullName() != null
                            && folder.getFullName().equalsIgnoreCase(candidate)) {
                        log.debug("Phân giải thư mục {} theo fallback prefetched thành công: {}", target, candidate);
                        return folder;
                    }
                }
            }
        }
        for (String candidate : candidates) {
            Folder folder = store.getFolder(candidate);
            if (folder != null && folder.exists()) {
                log.debug("Phân giải thư mục {} theo fallback name thành công: {}", target, candidate);
                return folder;
            }
        }

        throw new MissingSpecialFolderException(target);
    }

    private boolean hasAttribute(Folder folder, String expectedAttribute) throws MessagingException {
        if (folder == null) return false;
        try {
            java.lang.reflect.Method method = folder.getClass().getMethod("getAttributes");
            String[] attributes = (String[]) method.invoke(folder);
            if (attributes != null) {
                for (String attr : attributes) {
                    if (attr != null && attr.equalsIgnoreCase(expectedAttribute)) {
                        return true;
                    }
                }
            }
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof MessagingException mailError) throw mailError;
            throw new MessagingException("Không thể đọc thuộc tính thư mục", e);
        } catch (ReflectiveOperationException ignored) {
            // Non-IMAP adapters may not expose RFC 6154 attributes.
        }
        return false;
    }
}
