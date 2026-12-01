package br.com.nexuslauncher.game.launch;

import java.util.List;

/** Host checks for the bounded output tail ring. */
public final class OutputRingSelfTest {
    private OutputRingSelfTest() { }

    public static void main(String[] args) {
        OutputRing ring = new OutputRing(3);
        ring.add(null);
        check(ring.tail().isEmpty(), "null ignored");
        ring.add("a");
        ring.add("b");
        ring.add("c");
        ring.add("d");
        List<String> tail = ring.tail();
        check(tail.size() == 3, "capacity bounded");
        check("b".equals(tail.get(0)) && "d".equals(tail.get(2)), "oldest evicted");
        check(ring.droppedLines() == 1, "drop counted");
        StringBuilder longLine = new StringBuilder();
        for (int i = 0; i < 3000; i++) longLine.append('x');
        ring.add(longLine.toString());
        check(ring.tail().get(2).length() == 2001, "over-long line truncated");
        ring.clear();
        check(ring.tail().isEmpty() && ring.droppedLines() == 0, "clear resets");
        boolean rejected = false;
        try { new OutputRing(0); } catch (IllegalArgumentException expected) { rejected = true; }
        check(rejected, "invalid capacity rejected");
        System.out.println("OutputRingSelfTest: OK");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
