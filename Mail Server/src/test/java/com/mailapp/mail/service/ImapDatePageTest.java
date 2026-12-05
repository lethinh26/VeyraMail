package com.mailapp.mail.service;

import org.eclipse.angus.mail.iap.ProtocolException;
import org.eclipse.angus.mail.iap.Response;
import org.eclipse.angus.mail.imap.protocol.FetchResponse;
import org.eclipse.angus.mail.imap.protocol.IMAPProtocol;
import org.eclipse.angus.mail.imap.protocol.IMAPResponse;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ImapDatePageTest {
    @Test
    void batchesUseOnlyUidAndInternalDateAndOrderByInstantThenUid() throws Exception {
        IMAPProtocol protocol = capableProtocol();
        when(protocol.fetch(1, 2000, "UID INTERNALDATE")).thenReturn(firstBatch());
        when(protocol.fetch(2001, 2001, "UID INTERNALDATE")).thenReturn(new Response[]{
                row(2001, "1-Dec-2026 19:00:00 -0500"), ok()});

        ImapDatePage.Selection first = ImapDatePage.scan(protocol, 2001, 0, 2);
        assertNotNull(first);
        assertEquals(2001, first.total());
        assertEquals(2001, first.scanned());
        assertEquals(List.of(2001L, 1L), first.rows().stream().map(ImapDatePage.Row::uid).toList());
        assertEquals(Date.from(Instant.parse("2026-12-02T00:00:00Z")), first.rows().getFirst().date());
        assertEquals(first.rows().getFirst().date(), first.rows().getLast().date());
        verify(protocol).fetch(1, 2000, "UID INTERNALDATE");
        verify(protocol).fetch(2001, 2001, "UID INTERNALDATE");
        verify(protocol, times(2)).notifyResponseHandlers(any(Response[].class));
        verify(protocol, times(2)).handleResult(any(Response.class));

        ImapDatePage.Selection second = ImapDatePage.scan(protocol, 2001, 2, 2);
        assertEquals(List.of(2L, 2000L), second.rows().stream().map(ImapDatePage.Row::uid).toList());
        ImapDatePage.Selection beyond = ImapDatePage.scan(protocol, 2001, 10_000_000_000L, 20);
        assertEquals(2001, beyond.total());
        assertEquals(0, beyond.scanned());
        assertTrue(beyond.rows().isEmpty());
        verify(protocol, times(2)).fetch(1, 2000, "UID INTERNALDATE");
    }

    @Test
    void unsupportedOrIncompleteMetadataAndMailboxChangesRequestExactFallback() throws Exception {
        IMAPProtocol protocol = mock(IMAPProtocol.class);
        assertNull(ImapDatePage.scan(protocol, 2, 0, 1));
        verify(protocol, never()).fetch(anyInt(), anyInt(), anyString());
        when(protocol.isREV1()).thenReturn(true);
        when(protocol.fetch(1, 2, "UID INTERNALDATE")).thenReturn(
                new Response[]{row(1, "1-Dec-2026 00:00:00 +0000"),
                        new FetchResponse(new IMAPResponse("* 2 FETCH (UID 2)")), ok()},
                new Response[]{row(1, "1-Dec-2026 00:00:00 +0000"),
                        row(1, "1-Dec-2026 00:00:00 +0000"), ok()},
                new Response[]{row(1, "1-Dec-2026 00:00:00 +0000"),
                        new IMAPResponse("* 3 EXISTS"),
                        row(2, "1-Dec-2026 00:00:00 +0000"), ok()},
                new Response[]{new IMAPResponse("A1 NO Unsupported")});
        for (int i = 0; i < 4; i++) {
            assertNull(ImapDatePage.scan(protocol, 2, 0, 1));
        }
        verify(protocol, times(4)).notifyResponseHandlers(any(Response[].class));
    }

    @Test
    void failedProtocolConnectionDoesNotTriggerAnExtraFullScan() throws Exception {
        IMAPProtocol protocol = capableProtocol();
        Response bye = new IMAPResponse("* BYE fixture disconnected");
        when(protocol.fetch(1, 2, "UID INTERNALDATE")).thenReturn(new Response[]{bye});
        doThrow(new ProtocolException("fixture disconnected")).when(protocol).handleResult(bye);
        assertThrows(ProtocolException.class, () -> ImapDatePage.scan(protocol, 2, 0, 1));
    }

    static IMAPProtocol capableProtocol() {
        IMAPProtocol protocol = mock(IMAPProtocol.class);
        when(protocol.isREV1()).thenReturn(true);
        return protocol;
    }

    static Response[] firstBatch() throws Exception {
        Response[] responses = new Response[2001];
        responses[0] = row(1, "2-Dec-2026 03:00:00 +0300");
        responses[1] = row(2, "1-Dec-2026 23:59:59 +0000");
        for (int i = 3; i <= 2000; i++) {
            responses[i - 1] = row(i, "1-Nov-2026 00:00:00 +0000");
        }
        responses[2000] = ok();
        return responses;
    }

    static FetchResponse row(int number, String date) throws Exception {
        return new FetchResponse(new IMAPResponse("* " + number + " FETCH (UID " + number
                + " INTERNALDATE \"" + date + "\")"));
    }

    static Response ok() throws Exception {
        return new IMAPResponse("A1 OK FETCH completed");
    }
}
