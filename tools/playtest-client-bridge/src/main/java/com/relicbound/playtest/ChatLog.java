package com.relicbound.playtest;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Bounded rolling buffer of the most recent client game/chat messages. */
final class ChatLog {
    static final int MAX_LINES = 60;

    record Line(long time, String type, String text, String command) {
    }

    private final ArrayDeque<Line> lines = new ArrayDeque<>(MAX_LINES);

    synchronized void add(String type, String text) {
        add(type, text, null);
    }

    synchronized void add(String type, String text, String command) {
        if (text == null || text.isBlank()) {
            return;
        }
        lines.addLast(new Line(System.currentTimeMillis(), type, text, command));
        while (lines.size() > MAX_LINES) {
            lines.removeFirst();
        }
    }

    synchronized List<Line> snapshot() {
        return new ArrayList<>(lines);
    }
}
