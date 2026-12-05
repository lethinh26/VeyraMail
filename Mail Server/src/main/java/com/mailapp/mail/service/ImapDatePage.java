package com.mailapp.mail.service;

import jakarta.mail.MessagingException;
import org.eclipse.angus.mail.iap.ProtocolException;
import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.eclipse.angus.mail.imap.protocol.INTERNALDATE;
import org.eclipse.angus.mail.imap.protocol.UID;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Select a page of an unfiltered folder without fetching ENVELOPE for every
 * message. A server without complete, consistent INTERNALDATE data falls back
 * to the caller's exact date (including sent-date fallback) ordering.
 */
final class ImapDatePage {
    // These rows contain two small protocol fields, not message envelopes.
    // Larger bounded batches cut round trips for long-distance Gmail access.
    private static final int BATCH_SIZE = 2_000;
    private static final Comparator<Row> NEWEST_FIRST =
            Comparator.comparing(Row::date, Comparator.reverseOrder())
                    .thenComparing(Comparator.comparingLong(Row::uid).reversed());

    record Row(long uid, Date date) {}
    record Selection(int total, List<Row> rows, int scanned) {}

    private ImapDatePage() {}

    static Selection select(IMAPFolder folder, long offset, int size) throws MessagingException {
        int total = folder.getMessageCount();
        if (total < 0) return null;
        Selection selected = (Selection) folder.doCommand(protocol -> scan(protocol, total, offset, size));
        // Detect folder changes seen by the provider between EXAMINE, FETCH and
        // page selection. Unsolicited changes during FETCH are checked below.
        return selected != null && folder.getMessageCount() == total ? selected : null;
    }

    static Selection scan(IMAPProtocol protocol, int total, long offset, int size) throws ProtocolException {
        if (!protocol.isREV1() && !protocol.hasCapability("IMAP4rev2")) return null;
        if (offset >= total) return new Selection(total, List.of(), 0);
        int wanted = (int) Math.min(offset + size, total);
        // Keep only the requested prefix. For page zero this stores at most
        // pageSize rows, regardless of the mailbox size.
        PriorityQueue<Row> candidates = new PriorityQueue<>(Math.min(wanted, 500), NEWEST_FIRST.reversed());
        long previousUid = 0;
        for (int first = 1; first <= total; ) {
            int last = (int) Math.min((long) first + BATCH_SIZE - 1, total);
            Response[] responses = protocol.fetch(first, last, "UID INTERNALDATE");
            if (responses == null || responses.length == 0) {
                throw new ProtocolException("IMAP metadata FETCH returned no response");
            }
            // Pass all responses to Angus so its sequence/flag state stays
            // synchronized even if this optimization has to fall back.
            protocol.notifyResponseHandlers(responses);
            for (Response response : responses) {
                if (response != null && response.isBYE()) protocol.handleResult(response);
            }
            Response completion = responses[responses.length - 1];
            if (completion == null) return null;
            if (completion.isNO() || completion.isBAD()) return null;
            protocol.handleResult(completion);
            if (!completion.isTagged() || !completion.isOK()) return null;

            Row[] rows = new Row[last - first + 1];
            for (Response response : responses) {
                if (response instanceof IMAPResponse event
                        && (event.keyEquals("EXPUNGE") || event.keyEquals("EXISTS")
                        || event.keyEquals("VANISHED"))) return null;
                if (!(response instanceof FetchResponse fetched)) continue;
                UID uid = fetched.getItem(UID.class);
                INTERNALDATE date = fetched.getItem(INTERNALDATE.class);
                // Unsolicited flag changes may accompany FETCH; they do not
                // stand in for a requested UID/date pair.
                if (uid == null && date == null) continue;
                int index = fetched.getNumber() - first;
                if (index < 0 || index >= rows.length || uid == null || uid.uid <= 0
                        || date == null || date.getDate() == null || rows[index] != null) return null;
                rows[index] = new Row(uid.uid, date.getDate());
            }
            for (Row row : rows) {
                // UIDs increase in sequence order. A gap in the response,
                // duplicate or missing date means the scan cannot prove the
                // exact page and must use the regular envelope path.
                if (row == null || row.uid() <= previousUid) return null;
                previousUid = row.uid();
                if (candidates.size() < wanted) {
                    candidates.add(row);
                } else if (NEWEST_FIRST.compare(row, candidates.element()) < 0) {
                    candidates.remove();
                    candidates.add(row);
                }
            }
            if (last == total) break;
            first = last + 1;
        }
        List<Row> ordered = new ArrayList<>(candidates);
        ordered.sort(NEWEST_FIRST);
        return new Selection(total, List.copyOf(ordered.subList((int) offset, wanted)), total);
    }
}
