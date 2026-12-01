package br.com.nexuslauncher.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Host-only synthetic ELF tests. No device, download, dynamic loading, or execution is involved. */
public final class AndroidNativeDependencyValidatorSelfTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        testValidExplicitResolution();
        testFailClosedCases();
        testParserAndBounds();
        System.out.println("AndroidNativeDependencyValidatorSelfTest: " + checks + " checks passed.");
    }

    private static void testValidExplicitResolution() throws Exception {
        byte[] codec = elf("libcodec.so", new String[] {"libc.so"}, 183);
        byte[] bridge = elf("libbridge.so", new String[] {"libcodec.so", "libandroid.so"}, 183);
        String text = header()
                + lib("codec", "jni/arm64-v8a/libcodec.so", "libcodec.so", codec)
                + lib("bridge", "jni/arm64-v8a/libbridge.so", "libbridge.so", bridge)
                + "dependency\tcodec\tplatform:libc.so\n"
                + "dependency\tbridge\tbundled:codec\n"
                + "dependency\tbridge\tplatform:libandroid.so\n";
        AndroidNativeDependencyValidator.Manifest manifest = AndroidNativeDependencyValidator.parse(text);
        Map<String, byte[]> files = new HashMap<String, byte[]>();
        files.put("jni/arm64-v8a/libcodec.so", codec); files.put("jni/arm64-v8a/libbridge.so", bridge);
        AndroidNativeDependencyValidator.Report report = AndroidNativeDependencyValidator.validate(manifest, files);
        check(report.staticChecksPassed, "matched ELF/header/hash/edge declarations accepted");
        check(report.inspectedLibraries == 2, "both declared libraries statically inspected");
        check(report.unverifiedPlatformDependencies.size() == 2, "platform edges remain explicitly unverified");
        check(!report.launchAuthorized, "report never authorizes launch");
    }

    private static void testFailClosedCases() throws Exception {
        byte[] library = elf("libprobe.so", new String[] {"libc.so"}, 183);
        String valid = header() + lib("probe", "arm64/libprobe.so", "libprobe.so", library)
                + "dependency\tprobe\tplatform:libc.so\n";
        AndroidNativeDependencyValidator.Manifest manifest = AndroidNativeDependencyValidator.parse(valid);
        Map<String, byte[]> files = map("arm64/libprobe.so", library);
        check(AndroidNativeDependencyValidator.validate(manifest, files).staticChecksPassed, "base fixture valid");

        Map<String, byte[]> changed = map("arm64/libprobe.so", Arrays.copyOf(library, library.length));
        changed.get("arm64/libprobe.so")[300] ^= 1;
        check(!AndroidNativeDependencyValidator.validate(manifest, changed).staticChecksPassed, "hash mismatch blocks pass");
        check(!AndroidNativeDependencyValidator.validate(manifest, new HashMap<String, byte[]>()).staticChecksPassed,
                "missing file blocks pass");
        Map<String, byte[]> extra = map("arm64/libprobe.so", library); extra.put("extra.so", library);
        check(!AndroidNativeDependencyValidator.validate(manifest, extra).staticChecksPassed, "undeclared file blocks pass");

        byte[] x86 = elf("libprobe.so", new String[] {"libc.so"}, 62);
        check(!AndroidNativeDependencyValidator.validate(manifest, map("arm64/libprobe.so", x86)).staticChecksPassed,
                "wrong ELF machine blocks pass");
        byte[] desktop = elf("libprobe.so", new String[] {"libc.so.6"}, 183);
        String desktopText = header() + lib("probe", "arm64/libprobe.so", "libprobe.so", desktop)
                + "dependency\tprobe\tplatform:libc.so.6\n";
        AndroidNativeDependencyValidator.Report desktopReport = AndroidNativeDependencyValidator.validate(
                AndroidNativeDependencyValidator.parse(desktopText), map("arm64/libprobe.so", desktop));
        check(!desktopReport.staticChecksPassed, "obvious glibc/Linux dependency blocks Android-target declaration");
        byte[] glibc = elf("libc.so.6", new String[0], 183);
        byte[] desktopLinked = elf("libprobe.so", new String[] {"libc.so.6"}, 183);
        String bundledDesktop = header() + lib("glibc", "arm64/libc.so.6", "libc.so.6", glibc)
                + lib("probe", "arm64/libprobe.so", "libprobe.so", desktopLinked)
                + "dependency\tprobe\tbundled:glibc\n";
        Map<String, byte[]> desktopFiles = map("arm64/libprobe.so", desktopLinked);
        desktopFiles.put("arm64/libc.so.6", glibc);
        check(!AndroidNativeDependencyValidator.validate(AndroidNativeDependencyValidator.parse(bundledDesktop), desktopFiles).staticChecksPassed,
                "bundled glibc marker blocks pass, not just external platform edges");
        check(!AndroidNativeDependencyValidator.validate(manifest, map("arm64/libprobe.so", new byte[] {1,2,3})).staticChecksPassed,
                "truncated/non-ELF bytes block pass");

        byte[] wrongSoname = elf("other.so", new String[] {"libc.so"}, 183);
        check(!AndroidNativeDependencyValidator.validate(manifest, map("arm64/libprobe.so", wrongSoname)).staticChecksPassed,
                "declared SONAME mismatch blocks pass");
        String missingEdge = header() + lib("probe", "arm64/libprobe.so", "libprobe.so", library);
        check(!AndroidNativeDependencyValidator.validate(AndroidNativeDependencyValidator.parse(missingEdge),
                map("arm64/libprobe.so", library)).staticChecksPassed, "undeclared DT_NEEDED blocks pass");
        String extraEdge = header() + lib("probe", "arm64/libprobe.so", "libprobe.so", library)
                + "dependency\tprobe\tplatform:libmissing.so\n";
        check(!AndroidNativeDependencyValidator.validate(AndroidNativeDependencyValidator.parse(extraEdge),
                map("arm64/libprobe.so", library)).staticChecksPassed, "dependency without DT_NEEDED blocks pass");
    }

    private static void testParserAndBounds() throws Exception {
        expectParseFailure(null, "null manifest rejected");
        expectParseFailure(header().replace("android\tarm64-v8a", "linux\tarm64"), "Linux target rejected");
        expectParseFailure(header() + "library\tvalidid\t../x.so\tx.so\t" + zeros() + "\n", "traversal path rejected independently");
        byte[] lib = elf("libx.so", new String[0], 183);
        String base = header() + lib("x", "lib/libx.so", "libx.so", lib);
        expectParseFailure(base + "dependency\tx\tplatform:libc.so\ndependency\tx\tplatform:libc.so\n",
                "duplicate edge rejected");
        expectParseFailure(base + "dependency\tx\tbundled:missing\n", "missing bundled target rejected");
        expectParseFailure(base + "library\ty\tlib/y.so\tlibx.so\t" + sha(lib) + "\n", "ambiguous duplicate SONAME rejected");
        expectParseFailure(new String(new char[AndroidNativeDependencyValidator.MAX_MANIFEST_CHARS + 1]), "oversized manifest rejected");
        expectParseFailure(base.replace("libx.so", "libé.so"), "non-ASCII manifest rejected");
        check(!AndroidNativeDependencyValidator.validate(null, new HashMap<String, byte[]>()).staticChecksPassed,
                "null validation input fails closed");
        byte[] badMapping = elf("libx.so", new String[0], 183);
        put64(badMapping, 136, 257); // PT_DYNAMIC virtual address no longer matches its file offset.
        String badMappingManifest = header() + lib("x", "lib/libx.so", "libx.so", badMapping);
        check(!AndroidNativeDependencyValidator.validate(AndroidNativeDependencyValidator.parse(badMappingManifest),
                map("lib/libx.so", badMapping)).staticChecksPassed, "inconsistent PT_DYNAMIC mapping rejected");
        byte[] dependency = elf("libdep.so", new String[0], 183);
        byte[] source = elf("libsource.so", new String[] {"libdep.so"}, 183);
        String ambiguous = header() + lib("dep", "lib/dep.so", "libdep.so", dependency)
                + lib("source", "lib/source.so", "libsource.so", source)
                + "dependency\tsource\tplatform:libdep.so\n";
        Map<String, byte[]> ambiguousFiles = map("lib/dep.so", dependency);
        ambiguousFiles.put("lib/source.so", source);
        check(!AndroidNativeDependencyValidator.validate(AndroidNativeDependencyValidator.parse(ambiguous),
                ambiguousFiles).staticChecksPassed, "platform dependency colliding with bundled SONAME rejected");
    }

    private static String header() { return AndroidNativeDependencyValidator.HEADER + "\ntarget\tandroid\tarm64-v8a\n"; }
    private static String lib(String id, String path, String soname, byte[] bytes) throws Exception {
        return "library\t" + id + "\t" + path + "\t" + soname + "\t" + sha(bytes) + "\n";
    }
    private static Map<String, byte[]> map(String path, byte[] bytes) { Map<String, byte[]> m = new HashMap<String, byte[]>(); m.put(path, bytes); return m; }
    private static String zeros() { char[] c = new char[64]; Arrays.fill(c, '0'); return new String(c); }
    private static String sha(byte[] bytes) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes); StringBuilder s = new StringBuilder();
        for (byte b : hash) s.append(String.format(java.util.Locale.ROOT, "%02x", b & 255)); return s.toString();
    }
    private static void expectParseFailure(String text, String label) throws Exception {
        try { AndroidNativeDependencyValidator.parse(text); throw new AssertionError(label); }
        catch (IOException expected) { checks++; }
    }
    private static void check(boolean ok, String label) { if (!ok) throw new AssertionError(label); checks++; }

    /** Minimal in-memory ELF64 ET_DYN with PT_LOAD, PT_DYNAMIC, SONAME and NEEDED strings. */
    private static byte[] elf(String soname, String[] needed, int machine) throws Exception {
        int dynamicOffset = 256, stringOffset = 400;
        StringBuilder strings = new StringBuilder("\0");
        Map<String, Integer> indices = new HashMap<String, Integer>();
        for (String value : needed) { indices.put(value, strings.length()); strings.append(value).append('\0'); }
        int sonameIndex = strings.length(); strings.append(soname).append('\0');
        byte[] b = new byte[512]; b[0]=0x7f; b[1]='E'; b[2]='L'; b[3]='F'; b[4]=2; b[5]=1; b[6]=1;
        put16(b,16,3); put16(b,18,machine); put32(b,20,1); put64(b,32,64); put16(b,52,64); put16(b,54,56); put16(b,56,2);
        // PT_LOAD maps the whole file at virtual address zero.
        put32(b,64,1); put32(b,68,5); put64(b,72,0); put64(b,80,0); put64(b,96,b.length); put64(b,104,b.length); put64(b,112,4096);
        int entries = needed.length + 4, dynamicSize = entries * 16;
        put32(b,120,2); put32(b,124,6); put64(b,128,dynamicOffset); put64(b,136,dynamicOffset);
        put64(b,152,dynamicSize); put64(b,160,dynamicSize); put64(b,168,8);
        int pos=dynamicOffset;
        for (String value : needed) { put64(b,pos,1); put64(b,pos+8,indices.get(value)); pos+=16; }
        put64(b,pos,5); put64(b,pos+8,stringOffset); pos+=16;
        put64(b,pos,10); put64(b,pos+8,strings.length()); pos+=16;
        put64(b,pos,14); put64(b,pos+8,sonameIndex); pos+=16;
        put64(b,pos,0); put64(b,pos+8,0);
        byte[] utf8 = strings.toString().getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(utf8,0,b,stringOffset,utf8.length);
        return b;
    }
    private static void put16(byte[] b,int o,long v){ b[o]=(byte)v; b[o+1]=(byte)(v>>>8); }
    private static void put32(byte[] b,int o,long v){ for(int i=0;i<4;i++) b[o+i]=(byte)(v>>>(8*i)); }
    private static void put64(byte[] b,int o,long v){ for(int i=0;i<8;i++) b[o+i]=(byte)(v>>>(8*i)); }
}
