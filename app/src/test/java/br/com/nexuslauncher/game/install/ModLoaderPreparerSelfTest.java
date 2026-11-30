package br.com.nexuslauncher.game.install;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.HttpURLConnection;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Standalone JDK 8 security tests; --network checks current official profiles, no artifacts. */
public final class ModLoaderPreparerSelfTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        testJsonAndProfiles(); testCoordinatesAndUrls(); testVersionsAndPaths();
        testMetadataIdempotence(); testArtifactResumeReuseAndAttacks();
        if (args.length > 0 && "--network".equals(args[0])) testOfficialMetadata();
        System.out.println("PASS: " + checks + " assertions");
    }
    private static void testJsonAndProfiles() throws Exception {
        Object json=ModLoaderPreparer.parseJsonForTest("{\"id\":\"fabric-loader-0.16.14-1.20.1\",\"n\":12,\"ok\":true,\"s\":\"\\u00e9\",\"a\":[null,false]}");
        check(json instanceof Map,"JSON object parsed"); check("é".equals(((Map<?,?>)json).get("s")),"unicode escape decoded");
        fails(()->ModLoaderPreparer.parseJsonForTest("{\"x\":1,\"x\":2}"),"duplicate JSON keys rejected");
        fails(()->ModLoaderPreparer.parseJsonForTest("{\"x\":01}"),"invalid JSON numbers rejected");
        String fabric="{\"id\":\"fabric-loader-0.16.14-1.20.1\",\"inheritsFrom\":\"1.20.1\",\"mainClass\":\"net.fabricmc.loader.impl.launch.knot.KnotClient\",\"libraries\":[{\"name\":\"org.ow2.asm:asm:9.8\",\"url\":\"https://maven.fabricmc.net/\",\"sha1\":\"dc19ecb3f7889b7860697215cae99c0f9b6f6b4b\"}]}";
        ModLoaderPreparer.validateProfileForTest(fabric,ModLoaderPreparer.Loader.FABRIC,"1.20.1","fabric-loader-0.16.14-1.20.1"); check(true,"Fabric profile accepted");
        String quilt="{\"id\":\"quilt-loader-0.26.4-1.20.1\",\"inheritsFrom\":\"1.20.1\",\"mainClass\":\"org.quiltmc.loader.impl.launch.knot.KnotClient\",\"libraries\":[{\"name\":\"org.quiltmc:quilt-json5:1.0.4+final\",\"url\":\"https://maven.quiltmc.org/repository/release/\"}]}";
        ModLoaderPreparer.validateProfileForTest(quilt,ModLoaderPreparer.Loader.QUILT,"1.20.1","quilt-loader-0.26.4-1.20.1"); check(true,"Quilt profile accepted");
        fails(()->ModLoaderPreparer.validateProfileForTest(fabric,ModLoaderPreparer.Loader.QUILT,"1.20.1","fabric-loader-0.16.14-1.20.1"),"wrong loader rejected");
        fails(()->ModLoaderPreparer.validateProfileForTest(fabric.replace("1.20.1","1.20.2"),ModLoaderPreparer.Loader.FABRIC,"1.20.1","fabric-loader-0.16.14-1.20.1"),"profile version mismatch rejected");
        fails(()->ModLoaderPreparer.validateProfileForTest(fabric.replace("org.ow2.asm:asm:9.8","org.bad:asm:../../evil"),ModLoaderPreparer.Loader.FABRIC,"1.20.1","fabric-loader-0.16.14-1.20.1"),"malicious coordinate rejected");
        fails(()->ModLoaderPreparer.validateProfileForTest(fabric.replace("https://maven.fabricmc.net/","https://maven.fabricmc.net.attacker.invalid/"),ModLoaderPreparer.Loader.FABRIC,"1.20.1","fabric-loader-0.16.14-1.20.1"),"host suffix spoof rejected");
    }
    private static void testCoordinatesAndUrls() throws Exception {
        check("org/ow2/asm/asm/9.8/asm-9.8.jar".equals(ModLoaderPreparer.mavenPathForTest("org.ow2.asm:asm:9.8")),"Maven path");
        check("org/example/thing/1.0/thing-1.0-natives.jar".equals(ModLoaderPreparer.mavenPathForTest("org.example:thing:1.0:natives")),"classifier path");
        check("https://maven.quiltmc.org/repository/release/org/quiltmc/a/1/a-1.jar".equals(ModLoaderPreparer.repositoryUrlForTest("https://maven.quiltmc.org/repository/release/","org/quiltmc/a/1/a-1.jar")),"Quilt repository resolution");
        fails(()->ModLoaderPreparer.mavenPathForTest("org.example:a:../escape"),"coordinate traversal refused");
        fails(()->ModLoaderPreparer.mavenPathForTest("org..evil:a:1"),"group traversal refused");
        fails(()->ModLoaderPreparer.mavenPathForTest("org.example:a:1/../../x"),"slash in version refused");
        fails(()->ModLoaderPreparer.repositoryUrlForTest("http://maven.fabricmc.net/","g/a/1/a.jar"),"HTTP downgrade refused");
        fails(()->ModLoaderPreparer.repositoryUrlForTest("https://maven.fabricmc.net.attacker.invalid/","g/a/1/a.jar"),"non-official repository refused");
        fails(()->ModLoaderPreparer.repositoryUrlForTest("https://maven.fabricmc.net:444/","g/a/1/a.jar"),"nonstandard port refused");
        fails(()->ModLoaderPreparer.repositoryUrlForTest("https://maven.quiltmc.org/","g/a/1/a.jar"),"wrong Quilt path refused");
        fails(()->ModLoaderPreparer.safeArtifactUrlForTest("https://maven.fabricmc.net/g/a/1/a.jar?x=1","https://maven.fabricmc.net/g/a/1/a.jar"),"artifact query refused");
        fails(()->ModLoaderPreparer.safeArtifactUrlForTest("https://evil.invalid/g/a/1/a.jar","https://maven.fabricmc.net/g/a/1/a.jar"),"artifact host spoof refused");
    }
    private static void testVersionsAndPaths() throws Exception {
        ModLoaderPreparer.validateTokenForTest("1.20.1-pre2"); check(true,"valid prerelease token");
        for(String x:new String[]{"../x","1.20/evil","%2e%2e","..","1.20.1?x"," version"}) fails(()->ModLoaderPreparer.validateTokenForTest(x),"bad version rejected: "+x);
        File root=Files.createTempDirectory("modloader-safe-path").toFile();
        try { String child=ModLoaderPreparer.safePathForTest(root,"org/example/a/1/a-1.jar"); check(child.startsWith(root.getCanonicalPath()+File.separator),"valid path remains below root");
            for(String x:new String[]{"../outside","org/../../outside","/absolute/file","org\\..\\x","org//a"}) fails(()->ModLoaderPreparer.safePathForTest(root,x),"path traversal refused: "+x);
        } finally { delete(root); }
    }
    private static void testMetadataIdempotence() throws Exception {
        File dir=Files.createTempDirectory("metadata-repeat").toFile();
        try { byte[] bytes="official metadata fixture".getBytes("UTF-8"); File first=ModLoaderPreparer.saveOrReuseForTest(dir,"profile.json",bytes);
            File again=ModLoaderPreparer.saveOrReuseForTest(dir,"profile.json",bytes);
            check(first.equals(again)&&Arrays.equals(Files.readAllBytes(first.toPath()),bytes),"identical metadata reused idempotently");
            fails(()->ModLoaderPreparer.saveOrReuseForTest(dir,"profile.json","changed".getBytes("UTF-8")),"different metadata never overwrites");
            check(Arrays.equals(Files.readAllBytes(first.toPath()),bytes),"metadata unchanged after conflict");
        } finally { delete(dir); }
    }
    private static void testArtifactResumeReuseAndAttacks() throws Exception {
        final byte[] data="artifact".getBytes("UTF-8"); final String hash=sha256(data);
        final List<FakeResponse> queue=new ArrayList<FakeResponse>();
        queue.add(new FakeResponse(200,8,null,new FailingAfterBytes("arti".getBytes("UTF-8"))));
        queue.add(new FakeResponse(206,4,"bytes 4-7/8",new ByteArrayInputStream("fact".getBytes("UTF-8"))));
        final List<String> ranges=new ArrayList<String>();
        ModLoaderPreparer.setTestConnectionFactory(url->new FakeConnection(url,queue.remove(0),ranges));
        File game=Files.createTempDirectory("artifact-resume").toFile();
        try { ModLoaderPreparer.PreparedProfile p=profile("g/a/1/a.jar",-1,hash);
            fails(()->ModLoaderPreparer.downloadArtifacts(p,game),"interrupted transfer reported");
            ModLoaderPreparer.ArtifactResult result=ModLoaderPreparer.downloadArtifacts(p,game);
            check(Arrays.equals(Files.readAllBytes(result.files.get(0).toPath()),data),"interrupted download resumed exactly");
            check(result.checksumVerifiedCount==1&&result.allChecksumsVerified,"resumed payload SHA-256 verified");
            check(ranges.size()==2&&ranges.get(0)==null&&"bytes=4-".equals(ranges.get(1)),"HTTP Range starts at saved offset");
            ModLoaderPreparer.downloadArtifacts(p,game); check(ranges.size()==2,"repeat reuses verified artifact without network");
            Files.write(result.files.get(0).toPath(),"nrtifact".getBytes("UTF-8"));
            fails(()->ModLoaderPreparer.downloadArtifacts(p,game),"tampered existing file rejected");
            check("nrtifact".equals(new String(Files.readAllBytes(result.files.get(0).toPath()),"UTF-8")),"tampered file not replaced");
        } finally { ModLoaderPreparer.setTestConnectionFactory(null); delete(game); }

        final List<FakeResponse> bad=new ArrayList<FakeResponse>(); bad.add(new FakeResponse(200,8,null,new ByteArrayInputStream("nrtifact".getBytes("UTF-8"))));
        ModLoaderPreparer.setTestConnectionFactory(url->new FakeConnection(url,bad.remove(0),new ArrayList<String>()));
        File badDir=Files.createTempDirectory("artifact-bad-digest").toFile();
        try { fails(()->ModLoaderPreparer.downloadArtifacts(profile("g/a/1/a.jar",8,hash),badDir),"wrong checksum rejected");
            check(!new File(badDir,"libraries/g/a/1/a.jar").exists(),"checksum failure does not publish target");
        } finally { ModLoaderPreparer.setTestConnectionFactory(null); delete(badDir); }

        final List<FakeResponse> redirects=new ArrayList<FakeResponse>(); redirects.add(new FakeResponse(302,0,null,new ByteArrayInputStream(new byte[0])));
        ModLoaderPreparer.setTestConnectionFactory(url->new FakeConnection(url,redirects.remove(0),new ArrayList<String>()));
        File redir=Files.createTempDirectory("artifact-redirect").toFile();
        try { fails(()->ModLoaderPreparer.downloadArtifacts(profile("g/a/1/a.jar",8,hash),redir),"redirect response rejected");
            check(!new File(redir,"libraries/g/a/1/a.jar").exists(),"redirect does not publish file");
        } finally { ModLoaderPreparer.setTestConnectionFactory(null); delete(redir); }

        File linked=Files.createTempDirectory("artifact-symlink").toFile(); File outside=Files.createTempFile("outside-artifact",".bin").toFile();
        try { File target=new File(linked,"libraries/g/a/1/a.jar"); target.getParentFile().mkdirs(); Files.write(outside.toPath(),"keep".getBytes("UTF-8"));
            try { Files.createSymbolicLink(target.toPath(),outside.toPath());
                fails(()->ModLoaderPreparer.downloadArtifacts(profile("g/a/1/a.jar",8,hash),linked),"symlink artifact target refused");
                check("keep".equals(new String(Files.readAllBytes(outside.toPath()),"UTF-8")),"outside symlink target untouched");
            } catch(UnsupportedOperationException e) { check(true,"symlink unsupported on filesystem"); }
        } finally { delete(linked); outside.delete(); }

        File limit=Files.createTempDirectory("artifact-limit").toFile();
        try { fails(()->ModLoaderPreparer.downloadArtifacts(profile("g/a/1/a.jar",128L*1024*1024+1,hash),limit),"per-file limit enforced before network"); }
        finally { ModLoaderPreparer.setTestConnectionFactory(null); delete(limit); }
    }
    private static ModLoaderPreparer.PreparedProfile profile(String path,long size,String hash) {
        return ModLoaderPreparer.singleArtifactProfileForTest("https://maven.fabricmc.net/"+path,path,size,hash);
    }
    private static void testOfficialMetadata() throws Exception {
        File fdir=Files.createTempDirectory("fabric-metadata-test").toFile(), qdir=Files.createTempDirectory("quilt-metadata-test").toFile();
        try { ModLoaderPreparer.PreparedProfile f=ModLoaderPreparer.prepare(ModLoaderPreparer.Loader.FABRIC,"1.20.1","0.16.14",fdir);
            ModLoaderPreparer.PreparedProfile q=ModLoaderPreparer.prepare(ModLoaderPreparer.Loader.QUILT,"1.20.1","0.26.4",qdir);
            check(f.profileFile.isFile()&&f.metadataFile.isFile()&&f.artifactCount()>0,"live Fabric profile fetched");
            check(q.profileFile.isFile()&&q.metadataFile.isFile()&&q.artifactCount()>0,"live Quilt profile fetched");
            check(!f.installerExecuted&&!f.gameVersionFilesModified&&!q.installerExecuted&&!q.gameVersionFilesModified,"prepare remains non-installing");
            System.out.println("Live profile checksums: Fabric "+checksumCoverage(f.profileFile)+"; Quilt "+checksumCoverage(q.profileFile));
        } finally { delete(fdir); delete(qdir); }
    }
    private static String checksumCoverage(File file)throws Exception {
        Object data=ModLoaderPreparer.parseJsonForTest(new String(Files.readAllBytes(file.toPath()),"UTF-8"));
        List<?> libs=(List<?>)((Map<?,?>)data).get("libraries"); int total=0,withHash=0;
        for(Object item:libs) { total++; Map<?,?> lib=(Map<?,?>)item; Object d=lib.get("downloads"); Object a=d instanceof Map?((Map<?,?>)d).get("artifact"):null;
            Object sha=a instanceof Map?((Map<?,?>)a).get("sha256"):null; Object sha1=a instanceof Map?((Map<?,?>)a).get("sha1"):null;
            if(sha==null)sha=lib.get("sha256"); if(sha1==null)sha1=lib.get("sha1"); if(sha!=null||sha1!=null)withHash++;
        }
        return withHash+"/"+total+" libraries include SHA-256/SHA-1";
    }
    private static String sha256(byte[] bytes)throws Exception { byte[] h=MessageDigest.getInstance("SHA-256").digest(bytes); StringBuilder s=new StringBuilder(); for(byte b:h)s.append(String.format(java.util.Locale.US,"%02x",b&255)); return s.toString(); }
    private static void check(boolean value,String label) { checks++; if(!value)throw new AssertionError(label); }
    private static void fails(Checked action,String label)throws Exception { try { action.run(); throw new AssertionError("Expected failure: "+label); } catch(IOException expected) { checks++; } }
    private interface Checked { void run()throws Exception; }
    private static void delete(File f) { if(f.isDirectory()){File[] children=f.listFiles();if(children!=null)for(File child:children)delete(child);} f.delete(); }
    private static final class FakeResponse { final int code,length; final String range; final InputStream body; FakeResponse(int c,int l,String r,InputStream b){code=c;length=l;range=r;body=b;} }
    private static final class FakeConnection extends HttpURLConnection {
        final FakeResponse response; final List<String> ranges; FakeConnection(URL u,FakeResponse r,List<String> seen){super(u);response=r;ranges=seen;}
        public int getResponseCode(){ranges.add(getRequestProperty("Range"));return response.code;}
        public int getContentLength(){return response.length;}
        public String getHeaderField(String name){return "Content-Range".equalsIgnoreCase(name)?response.range:null;}
        public InputStream getInputStream(){return response.body;}
        public void disconnect(){} public boolean usingProxy(){return false;} public void connect(){}
    }
    private static final class FailingAfterBytes extends FilterInputStream {
        boolean failed; FailingAfterBytes(byte[] bytes){super(new ByteArrayInputStream(bytes));}
        public int read(byte[] b,int off,int len)throws IOException {int n=super.read(b,off,len);if(n<0&&!failed){failed=true;throw new IOException("fixture interruption");}return n;}
    }
}
