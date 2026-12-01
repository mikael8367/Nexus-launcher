package br.com.nexuslauncher.game.runtime;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;

/** Synthetic, deliberately unauthenticated Java 8 layout tests. */
public final class Java8AndroidRuntimeInspectorSelfTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File temp = Files.createTempDirectory("java8-android-layout-test").toFile();
        try {
            testParser();
            File good = new File(temp, "good");
            makeRuntime(good, "JAVA_VERSION=\"1.8.0_402-b06\"\nOS_ARCH=\"aarch64\"\nIMPLEMENTOR=\"fixture\"\n", true);
            Java8AndroidRuntimeInspector.Assessment assessment = Java8AndroidRuntimeInspector.inspect(good);
            check("1.8.0_402-b06".equals(assessment.javaVersion), "Java 8 version parsed");
            check("aarch64".equals(assessment.architecture), "AArch64 architecture parsed");
            check(assessment.vmLibrary.getName().equals("libjvm.so"), "VM library path resolved");
            check(assessment.jliLibrary.getName().equals("libjli.so"), "JLI library required and resolved");
            check(!assessment.authenticated && !assessment.launchAuthorized,
                    "synthetic candidate never becomes trusted or launch-authorized");
            check(!new File(good, "lib/modules").exists(), "Java 8 layout does not require modular JDK files");

            File packed = new File(temp, "packed-rt");
            makeRuntime(packed, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            File plainRt = new File(packed, "lib/rt.jar");
            check(plainRt.renameTo(new File(packed, "lib/rt.jar.pack")),
                    "packed rt.jar fixture prepared");
            check(Java8AndroidRuntimeInspector.inspect(packed).runtimeHome.equals(packed.getCanonicalFile()),
                    "Pojav-style rt.jar.pack is accepted");

            File emptyPacked = new File(temp, "empty-packed-rt");
            makeRuntime(emptyPacked, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            check(new File(emptyPacked, "lib/rt.jar").delete(), "plain rt.jar removed");
            write(new File(emptyPacked, "lib/rt.jar.pack"), new byte[0]);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(emptyPacked);
            }}, "empty packed rt.jar rejected");

            File wrapped = new File(temp, "jdk-wrapper");
            makeRuntime(new File(wrapped, "jre"), "JAVA_VERSION=\"1.8.0_202\"\nOS_ARCH=\"aarch64\"\n", false);
            check(Java8AndroidRuntimeInspector.inspect(wrapped).runtimeHome.getName().equals("jre"),
                    "JDK-style jre/ wrapper is accepted");

            File noJli = new File(temp, "missing-jli");
            makeRuntime(noJli, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            new File(noJli, "lib/aarch64/libjli.so").delete();
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(noJli);
            }}, "missing libjli rejected");

            File wrongArch = new File(temp, "wrong-arch");
            makeRuntime(wrongArch, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"x86_64\"\n", false);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(wrongArch);
            }}, "non-ARM64 release rejected");

            File wrongVersion = new File(temp, "wrong-version");
            makeRuntime(wrongVersion, "JAVA_VERSION=\"17.0.1\"\nOS_ARCH=\"aarch64\"\n", false);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(wrongVersion);
            }}, "non-Java8 release rejected");

            File badElf = new File(temp, "bad-elf");
            makeRuntime(badElf, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            write(new File(badElf, "bin/java"), new byte[24]);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(badElf);
            }}, "wrong ELF rejected");

            File shortElf = new File(temp, "short-elf");
            makeRuntime(shortElf, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            writeElf(shortElf, "bin/java", 20, 3);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(shortElf);
            }}, "20-byte ELF prefix rejected");

            File relocatable = new File(temp, "relocatable-elf");
            makeRuntime(relocatable, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            writeElf(relocatable, "bin/java", 120, 1);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(relocatable);
            }}, "ET_REL executable rejected");

            File truncatedProgramTable = new File(temp, "truncated-program-table");
            makeRuntime(truncatedProgramTable,
                    "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            writeElf(truncatedProgramTable, "bin/java", 64, 3);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(truncatedProgramTable);
            }}, "ELF program table beyond EOF rejected");

            File executableLibrary = new File(temp, "executable-library");
            makeRuntime(executableLibrary,
                    "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            writeElf(executableLibrary, "lib/aarch64/server/libjvm.so", 120, 2);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(executableLibrary);
            }}, "ET_EXEC shared library rejected");

            File duplicateRelease = new File(temp, "duplicate-release");
            makeRuntime(duplicateRelease,
                    "JAVA_VERSION=\"1.8.0_402\"\nJAVA_VERSION=\"1.8.0_202\"\nOS_ARCH=\"aarch64\"\n", false);
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(duplicateRelease);
            }}, "duplicate release key rejected");

            File link = new File(temp, "link");
            makeRuntime(link, "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n", false);
            File external = new File(temp, "external.so");
            writeElf(external);
            Files.delete(new File(link, "lib/aarch64/libjli.so").toPath());
            Files.createSymbolicLink(new File(link, "lib/aarch64/libjli.so").toPath(), external.toPath());
            expectFailure(new Action() { @Override public void run() throws Exception {
                Java8AndroidRuntimeInspector.inspect(link);
            }}, "symlinked required library rejected");
        } finally { deleteRecursively(temp); }
        System.out.println("Java8AndroidRuntimeInspectorSelfTest: " + checks + " checks passed");
    }

    private static void testParser() throws Exception {
        Map<String, String> parsed = Java8AndroidRuntimeInspector.parseRelease(new ByteArrayInputStream(
                "JAVA_VERSION=\"1.8.0_402\"\nOS_ARCH=\"aarch64\"\n".getBytes("US-ASCII")));
        check("aarch64".equals(parsed.get("OS_ARCH")), "quoted release values parse");
        expectFailure(new Action() { @Override public void run() throws Exception {
            Java8AndroidRuntimeInspector.parseRelease(new ByteArrayInputStream(
                    "JAVA_VERSION=\"1.8.0\"\nJAVA_VERSION=\"1.8.0\"\n".getBytes("US-ASCII")));
        }}, "duplicate keys rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            Java8AndroidRuntimeInspector.parseRelease(new ByteArrayInputStream(new byte[] {(byte) 0xff}));
        }}, "non-ASCII release rejected");
        expectFailure(new Action() { @Override public void run() throws Exception {
            Java8AndroidRuntimeInspector.parseRelease(new ByteArrayInputStream(
                    "JAVA_VERSION=\"1.8.0\"\nUNKNOWN=bad\tvalue\n".getBytes("US-ASCII")));
        }}, "control characters in release rejected");
        byte[] tooLarge = new byte[Java8AndroidRuntimeInspector.MAX_RELEASE_BYTES + 1];
        expectFailure(new Action() { @Override public void run() throws Exception {
            Java8AndroidRuntimeInspector.parseRelease(new ByteArrayInputStream(tooLarge));
        }}, "oversized release rejected");
    }

    private static void makeRuntime(File root, String release, boolean genericVm) throws Exception {
        if (!root.mkdirs()) throw new IOException("cannot create fixture " + root);
        write(new File(root, "release"), release.getBytes("US-ASCII"));
        writeElf(new File(root, "bin/java"));
        write(new File(root, "lib/rt.jar"), new byte[] {1, 2, 3});
        writeElf(new File(root, genericVm ? "lib/server/libjvm.so" : "lib/aarch64/server/libjvm.so"));
        writeElf(new File(root, "lib/aarch64/libjli.so"));
    }

    private static void writeElf(File file) throws Exception {
        writeElf(file, 120, 3);
    }

    private static void writeElf(File root, String relative, int length, int type) throws Exception {
        writeElf(new File(root, relative), length, type);
    }

    private static void writeElf(File file, int length, int type) throws Exception {
        byte[] elf = new byte[length];
        if (length >= 64) {
            elf[0] = 0x7f; elf[1] = 'E'; elf[2] = 'L'; elf[3] = 'F';
            elf[4] = 2; elf[5] = 1; elf[6] = 1;
            elf[16] = (byte) type;
            elf[18] = (byte) 183;
            elf[20] = 1;
            elf[32] = 64;
            elf[52] = 64;
            elf[54] = 56;
            elf[56] = 1;
        } else if (length >= 20) {
            elf[0] = 0x7f; elf[1] = 'E'; elf[2] = 'L'; elf[3] = 'F';
            elf[4] = 2; elf[5] = 1; elf[6] = 1;
            elf[16] = (byte) type;
            elf[18] = (byte) 183;
            elf[20 - 1] = 0;
        }
        write(file, elf);
    }

    private static void write(File file, byte[] bytes) throws Exception {
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
        FileOutputStream output = new FileOutputStream(file);
        try { output.write(bytes); } finally { output.close(); }
    }

    private static void expectFailure(Action action, String label) throws Exception {
        try { action.run(); throw new AssertionError(label); }
        catch (IOException expected) { checks++; }
    }
    private static void check(boolean okay, String label) {
        if (!okay) throw new AssertionError(label);
        checks++;
    }
    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }
    private interface Action { void run() throws Exception; }
}
