package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.util.Collections;

/** Host-side regression tests for strict ELF64 header validation. */
public final class AndroidRuntimeInspectorElfHeaderSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File temp = Files.createTempDirectory("android-runtime-inspector-elf-test").toFile();
        try {
            File javaHome = new File(temp, "runtime");
            File jvm = new File(javaHome, "lib/server/libjvm.so");
            File bridge = new File(temp, "libnexusbridge.so");
            File dependency = new File(temp, "libdependency.so");
            writeElf(jvm, 64, 64);
            writeElf(bridge, 64, 64);
            writeElf(dependency, 64, 64);

            check(inspect(javaHome, bridge, dependency).artifactsPassBasicChecks,
                    "complete ELF64 header with e_ehsize=64 accepted");
            check(inspectMajor(javaHome, bridge, dependency, 25).artifactsPassBasicChecks,
                    "Java 25 metadata is accepted with a valid ELF64 ARM64 runtime");

            writeElf(bridge, 24, 64);
            check(!inspect(javaHome, bridge, dependency).artifactsPassBasicChecks,
                    "24-byte truncated ELF header rejected");

            writeElf(bridge, 63, 64);
            check(!inspect(javaHome, bridge, dependency).artifactsPassBasicChecks,
                    "63-byte truncated ELF header rejected");

            writeElf(bridge, 64, 0);
            check(!inspect(javaHome, bridge, dependency).artifactsPassBasicChecks,
                    "ELF header declaring e_ehsize=0 rejected");

            writeElf(bridge, 64, 63);
            check(!inspect(javaHome, bridge, dependency).artifactsPassBasicChecks,
                    "ELF header declaring e_ehsize=63 rejected");
        } finally {
            deleteRecursively(temp);
        }
        System.out.println("AndroidRuntimeInspectorElfHeaderSelfTest: " + checks + " checks passed");
    }

    private static AndroidRuntimeInspector.Inspection inspect(File javaHome, File bridge,
            File dependency) {
        return AndroidRuntimeInspector.inspect(javaHome, "lib/server/libjvm.so", bridge,
                Collections.singletonList(dependency), 17, 17, 35, true);
    }

    private static AndroidRuntimeInspector.Inspection inspectMajor(File javaHome, File bridge,
            File dependency, int major) {
        return AndroidRuntimeInspector.inspect(javaHome, "lib/server/libjvm.so", bridge,
                Collections.singletonList(dependency), major, major, 35, true);
    }

    private static void writeElf(File file, int length, int declaredHeaderSize) throws Exception {
        byte[] elf = new byte[length];
        if (length >= 24) {
            elf[0] = 0x7f;
            elf[1] = 'E';
            elf[2] = 'L';
            elf[3] = 'F';
            elf[4] = 2; // ELFCLASS64
            elf[5] = 1; // little-endian
            elf[6] = 1; // current ELF version
            elf[16] = 3; // ET_DYN
            elf[18] = (byte) 183; // EM_AARCH64
            elf[20] = 1; // current ELF version
        }
        if (length >= 54) {
            elf[52] = (byte) declaredHeaderSize;
            elf[53] = (byte) (declaredHeaderSize >>> 8);
        }
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IllegalStateException("Could not create test directory: " + parent);
        }
        FileOutputStream output = new FileOutputStream(file);
        try {
            output.write(elf);
        } finally {
            output.close();
        }
    }

    private static void check(boolean okay, String label) {
        if (!okay) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        file.delete();
    }
}
