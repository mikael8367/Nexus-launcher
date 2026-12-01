package br.com.nexuslauncher.runtime;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
public final class OpenAlPrerequisiteVerifier {
 private static final int ELF_HEADER_BYTES = 64;
 private static final Artifact[] REQUIRED = new Artifact[] {
  new Artifact("third_party/openal/libopenal-arm64-v8a.so", 1735032L, 2L * 1024 * 1024,
   "8e379d6e331637f4c4e3538867ee32ad312fe24438645dce8d830011c7137cbb", true),
  new Artifact("third_party/openal/openal-soft-1.24.3-source.tar.gz", 1249213L,
   4L * 1024 * 1024,
   "304fadc32dfee8f7cf2e08636e4fa940b9f27f8df205fcd352c792105bd8c345", false),
  new Artifact("third_party/openal/OpenAL-Oboe-b15f5e39-source.tar.gz", 6279900L,
   8L * 1024 * 1024,
   "bc605cc0cee75126ab22443a4b4eb3d2b69d0bdc3caf07450659a11798fcb4a1", false),
  new Artifact("third_party/licenses/OpenAL-Soft-LGPL-2.0.txt", 23330L,
   64L * 1024,
   "d808ce217e5b611854da622b57ec29fe545584c48bc5352fae72a4b6e5074a15", false),
  new Artifact("third_party/licenses/OpenAL-Soft-PFFFT-BSD.txt", 1669L,
   64L * 1024,
   "64056328b3e7bc104e24ef96accc1a7abead156f0c02d1b87c97e3f3a28030de", false),
  new Artifact("third_party/licenses/OpenAL-Soft-fmt-MIT.txt", 1431L,
   64L * 1024,
   "07580f2a3b35709ce703d523f447b242f6dfec7582a8c0df102c7fa2849375f8", false),
  new Artifact("third_party/licenses/OpenAL-Oboe-Apache-2.0.txt", 11358L,
   64L * 1024,
   "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30", false)
 };
 private OpenAlPrerequisiteVerifier() { }
 public static VerificationResult verify(File repositoryRoot) {
  if (repositoryRoot == null) {
   return new VerificationResult(Collections.singletonList("repository root is required"), 0);
  }
  List<String> failures = new ArrayList<String>();
  File root = repositoryRoot.getAbsoluteFile();
  try {
   checkPathChain(root, true);
  } catch (IOException e) {
   failures.add("unsafe or unavailable repository root: " + root + " (" + safeMessage(e) + ")");
   return new VerificationResult(failures, 0);
  } catch (SecurityException e) {
   failures.add("unsafe or unavailable repository root: " + root + " (permission denied)");
   return new VerificationResult(failures, 0);
  }
  int checked = 0;
  String rootPrefix = root.getAbsolutePath();
  if (!rootPrefix.endsWith(File.separator)) rootPrefix += File.separator;
  for (Artifact artifact : REQUIRED) {
   File path = new File(root, artifact.relativePath).getAbsoluteFile();
   if (!path.getAbsolutePath().startsWith(rootPrefix)) {
    failures.add(artifact.relativePath + ": path escapes repository root");
    continue;
   }
   try {
    verifyOne(path, artifact, failures);
   } catch (IOException e) {
    failures.add(artifact.relativePath + ": cannot safely inspect file (" + safeMessage(e) + ")");
   } catch (SecurityException e) {
    failures.add(artifact.relativePath + ": cannot safely inspect file (permission denied)");
   }
   checked++;
  }
  return new VerificationResult(failures, checked);
 }
 private static void verifyOne(File path, Artifact artifact, List<String> failures) throws IOException {
  checkPathChain(path, false);
  if (!path.isFile()) {
   failures.add(artifact.relativePath + ": expected a regular file (symlinks and special files are rejected)");
   return;
  }
  long size = path.length();
  long modified = path.lastModified();
  if (size > artifact.maxBytes) {
   failures.add(artifact.relativePath + ": exceeds safety limit of " + artifact.maxBytes + " bytes");
   return;
  }
  if (size != artifact.expectedBytes) {
   failures.add(artifact.relativePath + ": size mismatch; expected " + artifact.expectedBytes
     + " bytes, found " + size);
  }
  MessageDigest digest = sha256();
  byte[] elfHeader = artifact.elf ? new byte[ELF_HEADER_BYTES] : null;
  long count = 0;
  checkPathChain(path, false);
  try (InputStream input = openNoFollow(path)) {
   byte[] buffer = new byte[8192];
   int read;
   while ((read = input.read(buffer)) != -1) {
    if (count > artifact.maxBytes - read) {
     failures.add(artifact.relativePath + ": exceeds safety limit while reading");
     return;
    }
    if (elfHeader != null && count < elfHeader.length) {
     int copy = (int) Math.min((long) read, elfHeader.length - count);
     System.arraycopy(buffer, 0, elfHeader, (int) count, copy);
    }
    digest.update(buffer, 0, read);
    count += read;
   }
  }
  checkPathChain(path, false);
  if (size != path.length() || modified != path.lastModified()) {
   failures.add(artifact.relativePath + ": file changed during verification");
  }
  if (count != artifact.expectedBytes) {
   failures.add(artifact.relativePath + ": read size mismatch; expected " + artifact.expectedBytes
     + " bytes, read " + count);
  }
  String actualHash = toHex(digest.digest());
  if (!artifact.sha256.equals(actualHash)) {
   failures.add(artifact.relativePath + ": SHA-256 mismatch");
  }
  if (elfHeader != null) verifyElfHeader(artifact.relativePath, elfHeader, count, failures);
 }
 private static InputStream openNoFollow(File path) throws IOException {
  return OpenAlPathChecks.openNoFollow(path);
 }
 private static void checkPathChain(File path, boolean directory) throws IOException {
  OpenAlPathChecks.checkPathChain(path, directory);
 }
 private static void verifyElfHeader(String path, byte[] h, long bytes, List<String> failures) {
  if (bytes < ELF_HEADER_BYTES) {
   failures.add(path + ": truncated ELF header; need at least " + ELF_HEADER_BYTES + " bytes");
   return;
  }
  if ((h[0] & 0xff) != 0x7f || h[1] != 'E' || h[2] != 'L' || h[3] != 'F') {
   failures.add(path + ": invalid ELF magic");
   return;
  }
  if ((h[4] & 0xff) != 2) failures.add(path + ": ELF class is not 64-bit");
  if ((h[5] & 0xff) != 1) failures.add(path + ": ELF byte order is not little-endian");
  if ((h[6] & 0xff) != 1) failures.add(path + ": unsupported ELF identification version");
  int type = (h[16] & 0xff) | ((h[17] & 0xff) << 8);
  if (type != 3) failures.add(path + ": ELF type is not ET_DYN shared object");
  int machine = (h[18] & 0xff) | ((h[19] & 0xff) << 8);
  if (machine != 183) failures.add(path + ": ELF machine is not AArch64 (EM_AARCH64)");
  long version = (h[20] & 0xffL) | ((h[21] & 0xffL) << 8)
    | ((h[22] & 0xffL) << 16) | ((h[23] & 0xffL) << 24);
  if (version != 1L) failures.add(path + ": ELF header version is not current (EV_CURRENT)");
  int headerSize = (h[52] & 0xff) | ((h[53] & 0xff) << 8);
  if (headerSize != ELF_HEADER_BYTES) failures.add(path + ": ELF64 header size is not 64 bytes");
 }
 private static MessageDigest sha256() {
  try {
   return MessageDigest.getInstance("SHA-256");
  } catch (NoSuchAlgorithmException impossible) {
   throw new IllegalStateException("SHA-256 is required by the Java runtime", impossible);
  }
 }
 private static String toHex(byte[] bytes) {
  StringBuilder text = new StringBuilder(bytes.length * 2);
  for (byte value : bytes) text.append(String.format(Locale.ROOT, "%02x", value & 0xff));
  return text.toString();
 }
 private static String safeMessage(Exception e) {
  String message = e.getMessage();
  return message == null ? e.getClass().getSimpleName() : message;
 }
 public static final class VerificationResult {
  private final List<String> failures;
  private final int checkedArtifactCount;
  private VerificationResult(List<String> failures, int checkedArtifactCount) {
   this.failures = Collections.unmodifiableList(new ArrayList<String>(failures));
   this.checkedArtifactCount = checkedArtifactCount;
  }
  public boolean isReady() { return failures.isEmpty(); }
  public List<String> getFailures() { return failures; }
  public int getCheckedArtifactCount() { return checkedArtifactCount; }
 }
 private static final class Artifact {
  private final String relativePath;
  private final long expectedBytes;
  private final long maxBytes;
  private final String sha256;
  private final boolean elf;
  private Artifact(String relativePath, long expectedBytes, long maxBytes, String sha256, boolean elf) {
   this.relativePath = relativePath;
   this.expectedBytes = expectedBytes;
   this.maxBytes = maxBytes;
   this.sha256 = sha256;
   this.elf = elf;
  }
 }
 public static void main(String[] args) {
  if (args.length > 1) {
   System.err.println("usage: OpenAlPrerequisiteVerifier [repository-root]");
   System.exit(2);
  }
  File root = new File(args.length == 0 ? System.getProperty("user.dir") : args[0]);
  VerificationResult result = verify(root);
  if (result.isReady()) {
   System.out.println("PASS: " + result.getCheckedArtifactCount()
     + " staged OpenAL artifacts verified; ELF64 little-endian ET_DYN AArch64; no library loaded.");
   return;
  }
  for (String failure : result.getFailures()) System.err.println("FAIL: " + failure);
  System.exit(1);
 }
}
