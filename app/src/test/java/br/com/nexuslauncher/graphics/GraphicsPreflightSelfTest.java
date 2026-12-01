package br.com.nexuslauncher.graphics;

import java.util.List;

/** Host checks for the graphics blocking-reason evaluator. */
public final class GraphicsPreflightSelfTest {
    private GraphicsPreflightSelfTest() { }

    public static void main(String[] args) {
        cleanDeviceHasNoReasons();
        everyMissingFlagProducesItsReason();
        multipleDefectsReportedInOrder();
        nullReportIsRejected();
        System.out.println("GraphicsPreflightSelfTest: OK");
    }

    private static GraphicsPreflight.DeviceReport clean() {
        return new GraphicsPreflight.DeviceReport(true, true, GraphicsPreflight.EGL_API_ES2, true, true);
    }

    private static void cleanDeviceHasNoReasons() {
        List<String> reasons = GraphicsPreflight.blockingReasons(clean());
        check(reasons.isEmpty(), "clean device has no blocking reasons");
    }

    private static void everyMissingFlagProducesItsReason() {
        checkReasonContains(
                new GraphicsPreflight.DeviceReport(false, true, GraphicsPreflight.EGL_API_ES2, true, true),
                "ARM64", "missing arm64");
        checkReasonContains(
                new GraphicsPreflight.DeviceReport(true, false, GraphicsPreflight.EGL_API_ES2, true, true),
                "libgl4es_114.so", "missing gl4es");
        checkReasonContains(
                new GraphicsPreflight.DeviceReport(true, true, 0, true, true),
                "OpenGL ES 2", "missing es2 api");
        checkReasonContains(
                new GraphicsPreflight.DeviceReport(true, true, GraphicsPreflight.EGL_API_ES2, false, true),
                "configuracao EGL", "missing es2 config");
        checkReasonContains(
                new GraphicsPreflight.DeviceReport(true, true, GraphicsPreflight.EGL_API_ES2, true, false),
                "superficie", "missing surface");
    }

    private static void multipleDefectsReportedInOrder() {
        List<String> reasons = GraphicsPreflight.blockingReasons(
                new GraphicsPreflight.DeviceReport(false, false, 0, false, false));
        check(reasons.size() == 5, "five defects reported");
        check(reasons.get(0).contains("ARM64"), "order arm64 first");
        check(reasons.get(1).contains("libgl4es_114.so"), "order gl4es second");
        check(reasons.get(2).contains("OpenGL ES 2"), "order es2 third");
        check(reasons.get(3).contains("configuracao EGL"), "order config fourth");
        check(reasons.get(4).contains("superficie"), "order surface last");
    }

    private static void nullReportIsRejected() {
        try {
            GraphicsPreflight.blockingReasons(null);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Falhou: relatorio nulo deveria ser rejeitado");
    }

    private static void checkReasonContains(GraphicsPreflight.DeviceReport report, String needle, String label) {
        List<String> reasons = GraphicsPreflight.blockingReasons(report);
        check(reasons.size() == 1, label + ": single reason");
        check(reasons.get(0).contains(needle), label + ": reason mentions " + needle);
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError("Falhou: " + label);
    }
}
