package br.com.nexuslauncher.game.launch;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Bounded in-memory tail of captured output lines; safe for concurrent producers.
 * Used by the JLI output capture so diagnostics can show the last real lines
 * written by the launched JVM without reading the log file.
 */
public final class OutputRing {

    private static final int MAX_LINE_CHARS = 2000;

    private final Deque<String> lines;
    private final int capacity;
    private long dropped;

    public OutputRing(int capacity) {
        if (capacity < 1 || capacity > 100000) {
            throw new IllegalArgumentException("Capacidade do anel fora dos limites.");
        }
        this.capacity = capacity;
        this.lines = new ArrayDeque<String>(capacity);
    }

    /** Adds one line; null is ignored and over-long lines are truncated. */
    public synchronized void add(String line) {
        if (line == null) return;
        if (line.length() > MAX_LINE_CHARS) line = line.substring(0, MAX_LINE_CHARS) + "…";
        if (lines.size() == capacity) {
            lines.pollFirst();
            dropped++;
        }
        lines.addLast(line);
    }

    /** Snapshot copy of the retained lines, oldest first. */
    public synchronized List<String> tail() {
        return new ArrayList<String>(lines);
    }

    public synchronized long droppedLines() {
        return dropped;
    }

    public synchronized void clear() {
        lines.clear();
        dropped = 0;
    }
}
