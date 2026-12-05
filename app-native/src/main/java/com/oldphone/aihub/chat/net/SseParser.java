package com.oldphone.aihub.chat.net;

import java.util.ArrayList;
import java.util.List;

/**
 * 手写 Server-Sent Events 解析器（不依赖任何 SSE 库）。
 *
 * 按 WHATWG 规范的核心子集实现：
 *   - 行结束符支持 \r\n / \r / \n
 *   - "data:" 后允许一个前导空格，多行 data 以 \n 拼接
 *   - "event:" 指定事件名，"id:" 记录 last-event-id
 *   - ":" 开头的行是注释（心跳）
 *   - 空行触发一次 dispatch
 *
 * 纯 Java、零 Android 依赖，可直接在 JVM 上跑单元测试。
 */
public final class SseParser {

    /** 一个已完成的 SSE 事件 */
    public static final class Event {
        public final String event;
        public final String data;
        public final String id;

        Event(String event, String data, String id) {
            this.event = event;
            this.data = data;
            this.id = id;
        }

        /** OpenAI 兼容流式响应的结束标记 */
        public boolean isDone() {
            return "[DONE]".equals(data == null ? "" : data.trim());
        }

        @Override
        public String toString() {
            return "Event{event='" + event + "', data='" + data + "'}";
        }
    }

    private final StringBuilder dataBuffer = new StringBuilder();
    private final StringBuilder lineBuffer = new StringBuilder();
    private String eventName;
    private String lastId;
    /** 上一字符是 \r 时为 true，用于吞掉 \r\n 里的 \n */
    private boolean lastWasCr;

    /** 喂入一段文本，返回其中已经完整的事件 */
    public List<Event> feed(String chunk) {
        List<Event> out = new ArrayList<>();
        if (chunk == null || chunk.isEmpty()) {
            return out;
        }
        for (int i = 0; i < chunk.length(); i++) {
            char c = chunk.charAt(i);
            if (c == '\n') {
                if (lastWasCr) {
                    lastWasCr = false;
                    continue;
                }
                handleLine(lineBuffer.toString(), out);
                lineBuffer.setLength(0);
            } else if (c == '\r') {
                handleLine(lineBuffer.toString(), out);
                lineBuffer.setLength(0);
                lastWasCr = true;
            } else {
                lastWasCr = false;
                lineBuffer.append(c);
            }
        }
        return out;
    }

    /** 流结束：派发最后残留的行与未派发的 data */
    public List<Event> flush() {
        List<Event> out = new ArrayList<>();
        if (lineBuffer.length() > 0) {
            handleLine(lineBuffer.toString(), out);
            lineBuffer.setLength(0);
        }
        if (dataBuffer.length() > 0 || eventName != null) {
            dispatch(out);
        }
        return out;
    }

    private void handleLine(String line, List<Event> out) {
        if (line.isEmpty()) {
            if (dataBuffer.length() > 0 || eventName != null) {
                dispatch(out);
            }
            return;
        }
        if (line.charAt(0) == ':') {
            return; // 注释 / 心跳
        }

        int colon = line.indexOf(':');
        String field;
        String value;
        if (colon < 0) {
            field = line;
            value = "";
        } else {
            field = line.substring(0, colon);
            value = line.substring(colon + 1);
            if (!value.isEmpty() && value.charAt(0) == ' ') {
                value = value.substring(1);
            }
        }

        if ("data".equals(field)) {
            if (dataBuffer.length() > 0) {
                dataBuffer.append('\n');
            }
            dataBuffer.append(value);
        } else if ("event".equals(field)) {
            eventName = value;
        } else if ("id".equals(field)) {
            lastId = value;
        }
        // retry 与未知字段按规范忽略
    }

    private void dispatch(List<Event> out) {
        String data = dataBuffer.toString();
        dataBuffer.setLength(0);
        String name = eventName == null ? "message" : eventName;
        eventName = null;
        if (!data.isEmpty()) {
            out.add(new Event(name, data, lastId));
        }
    }

    /** 复用于下一个请求前重置状态 */
    public void reset() {
        dataBuffer.setLength(0);
        lineBuffer.setLength(0);
        eventName = null;
        lastId = null;
        lastWasCr = false;
    }
}
