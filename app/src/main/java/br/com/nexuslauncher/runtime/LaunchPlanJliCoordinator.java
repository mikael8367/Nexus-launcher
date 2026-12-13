package br.com.nexuslauncher.runtime;

import br.com.nexuslauncher.game.launch.LaunchPlan;
import br.com.nexuslauncher.game.runtime.RuntimeDependencyManifest;
import br.com.nexuslauncher.game.runtime.RuntimeRegistry;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Host-testable adapter joining a prepared game invocation to the independently gated JLI path.
 * It only creates a validated handoff description; it never starts a process or loads a library.
 * A manifest is an inventory, not proof of origin, and the JLI digest must be supplied separately
 * from an independently trusted source. This class does not establish either source's trust.
 */
final class LaunchPlanJliCoordinator {
    private LaunchPlanJliCoordinator() { }

    /**
     * Convert one immutable preparation result to the exact argv consumed by the JLI gate.
     * No arguments or runtime facts are synthesized: the vector is executable + plan arguments.
     */
    static String[] composeArgv(LaunchPlan plan) throws IOException {
        if (plan == null) throw new IOException("Plano de invocação ausente.");
        if (plan.requiredJavaMajor != 8 && plan.requiredJavaMajor != 17
                && plan.requiredJavaMajor != 21 && plan.requiredJavaMajor != 25) {
            throw new IOException("A versão Java do plano não é permitida.");
        }
        if (plan.javaExecutable == null || !plan.javaExecutable.isAbsolute()) {
            throw new IOException("O executável selecionado pelo plano é inválido.");
        }
        File executable = plan.javaExecutable.getCanonicalFile();
        if (!plan.javaExecutable.getAbsoluteFile().equals(executable)
                || !executable.isFile() || executable.length() <= 0 || !executable.canExecute()) {
            throw new IOException("O executável do plano não é um arquivo regular canônico executável.");
        }

        List<String> arguments = plan.toArgumentVector();
        // Gate limit is 256 total argv values, including argv[0]. Check before allocating/copying.
        if (arguments == null || arguments.size() > 255) {
            throw new IOException("O plano excede o limite de argumentos JLI.");
        }
        String[] argv = new String[arguments.size() + 1];
        argv[0] = executable.getPath();
        long totalLength = argv[0].length();
        for (int i = 0; i < arguments.size(); i++) {
            String value = arguments.get(i);
            if (value == null || value.indexOf('\u0000') >= 0 || value.contains("${")) {
                throw new IOException("O plano contém argumento inválido ou placeholder não resolvido.");
            }
            totalLength += value.length();
            if (totalLength > 65536L) {
                throw new IOException("Os argumentos do plano excedem o limite JLI.");
            }
            argv[i + 1] = value;
        }
        return argv;
    }

    /**
     * Validates plan/runtime identity and delegates all registry, manifest and independent-JLI
     * digest checks to the existing fail-closed gate. The returned spec is inert until a separate
     * caller explicitly hands it to the native bridge; this adapter never does that.
     */
    static RegisteredJliLaunchGate.LaunchSpec prepare(LaunchPlan plan, RuntimeRegistry registry,
            String runtimeId, String independentlyTrustedLibJliSha256,
            RuntimeDependencyManifest manifest) throws IOException {
        if (plan == null) throw new IOException("Plano de invocação ausente.");
        String[] argv = composeArgv(plan);
        return RegisteredJliLaunchGate.prepare(registry, runtimeId, plan.requiredJavaMajor,
                independentlyTrustedLibJliSha256, argv, manifest);
    }
}
