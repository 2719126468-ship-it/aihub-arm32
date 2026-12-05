package com.oldphone.aihub.chat.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

/**
 * SseParser 的纯 JVM 单元测试（不依赖 Android，可在 CI 上直接跑 :app-native:testDebugUnitTest）。
 */
public class SseParserTest {

    @Test
    public void singleEvent() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed("data: hello\n\n");
        assertEquals(1, events.size());
        assertEquals("hello", events.get(0).data);
        assertEquals("message", events.get(0).event);
    }

    @Test
    public void multipleDataLinesAreJoinedWithNewline() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed("data: a\ndata: b\n\n");
        assertEquals(1, events.size());
        assertEquals("a\nb", events.get(0).data);
    }

    @Test
    public void crlfLineEndings() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed("data: x\r\n\r\n");
        assertEquals(1, events.size());
        assertEquals("x", events.get(0).data);
    }

    @Test
    public void chunkedFeedAcrossBoundaries() {
        SseParser p = new SseParser();
        assertTrue(p.feed("da").isEmpty());
        assertTrue(p.feed("ta: par").isEmpty());
        assertTrue(p.feed("tial\n").isEmpty());
        List<SseParser.Event> events = p.feed("\n");
        assertEquals(1, events.size());
        assertEquals("partial", events.get(0).data);
    }

    @Test
    public void commentAndHeartbeatIgnored() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed(": ping\n\ndata: real\n\n");
        assertEquals(1, events.size());
        assertEquals("real", events.get(0).data);
    }

    @Test
    public void doneMarkerDetected() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed("data: [DONE]\n\n");
        assertEquals(1, events.size());
        assertTrue(events.get(0).isDone());
    }

    @Test
    public void namedEvent() {
        SseParser p = new SseParser();
        List<SseParser.Event> events = p.feed("event: delta\ndata: y\n\n");
        assertEquals(1, events.size());
        assertEquals("delta", events.get(0).event);
    }

    @Test
    public void flushEmitsTrailingUnterminatedEvent() {
        SseParser p = new SseParser();
        assertTrue(p.feed("data: tail").isEmpty());
        List<SseParser.Event> events = p.flush();
        assertEquals(1, events.size());
        assertEquals("tail", events.get(0).data);
    }

    @Test
    public void resetClearsState() {
        SseParser p = new SseParser();
        p.feed("data: leftover");
        p.reset();
        assertTrue(p.flush().isEmpty());
    }
}
