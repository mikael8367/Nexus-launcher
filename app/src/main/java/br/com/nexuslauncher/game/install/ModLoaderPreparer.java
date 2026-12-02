package br.com.nexuslauncher.game.install;

import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/**
 * Downloads official Fabric/Quilt metadata, launcher profiles and (on explicit request) Maven
 * libraries. Preparation only: never executes an installer, edits a vanilla version/profile,
 * writes compatibility/launch files, registers a launchable version, or starts Minecraft.
 * Synchronous network methods must run off the UI thread. Existing files are never replaced.
 */
public final class ModLoaderPreparer {
    private static final int CONNECT_MS=10000, READ_MS=20000, MAX_JSON=4*1024*1024, MAX_LIBS=4096;
    private static final long MAX_ARTIFACT=128L*1024*1024, MAX_TOTAL=1024L*1024*1024;
    // Only tests may replace the connection source. Production always requires HTTPS.
    interface TestConnectionFactory { java.net.HttpURLConnection open(URL url) throws IOException; }
    private static volatile TestConnectionFactory testConnectionFactory;
    private static final Pattern TOKEN=Pattern.compile("[A-Za-z0-9][A-Za-z0-9._+-]{0,63}");
    private static final Pattern PART=Pattern.compile("[A-Za-z0-9_.+-]{1,128}");
    private static final Pattern HASH=Pattern.compile("[0-9a-fA-F]{40}|[0-9a-fA-F]{64}");
    private ModLoaderPreparer(){}
    public enum Loader { FABRIC, QUILT }

    /** Fetches and validates official compatibility metadata/profile; saves them under nexus-prepared. */
    public static PreparedProfile prepare(Loader loader,String game,String loaderVersion,File gameDir)throws IOException {
        if(loader==null)throw new IOException("Select Fabric or Quilt first");
        game=token(game,"Minecraft version"); loaderVersion=token(loaderVersion,"loader version");
        File root=requireDir(gameDir);
        String host=loader==Loader.FABRIC?"meta.fabricmc.net":"meta.quiltmc.org";
        String base=loader==Loader.FABRIC?"https://meta.fabricmc.net/v2/versions/loader/":"https://meta.quiltmc.org/v3/versions/loader/";
        String g=encode(game),v=encode(loaderVersion),metaUrl=base+g;
        String metadata=fetch(metaUrl,host,MAX_JSON);
        compatibility(metadata,loaderVersion);
        String profileUrl=base+g+"/"+v+"/profile/json", profileText=fetch(profileUrl,host,MAX_JSON);
        Map<String,Object> profile=obj(Json.parse(profileText),"profile");
        String id=(loader==Loader.FABRIC?"fabric-loader-":"quilt-loader-")+loaderVersion+"-"+game;
        List<Library> libraries=libraries(profile);
        validateProfile(profile,loader,game,id,libraries);
        File dest=child(child(child(child(root,"nexus-prepared"),"modloaders"),loader.name().toLowerCase(Locale.US)),id);
        File metaFile=saveOrReuse(dest,"compatibility.json",metadata.getBytes("UTF-8"));
        File profileFile=saveOrReuse(dest,"profile.json",profileText.getBytes("UTF-8"));
        return new PreparedProfile(loader,game,loaderVersion,id,metaUrl,profileUrl,metaFile,profileFile,libraries);
    }

    /** Explicit separate step: downloads validated non-native artifacts into libraries/ only. */
    public static ArtifactResult downloadArtifacts(PreparedProfile profile,File gameDir)throws IOException {
        if(profile==null)throw new IOException("A validated prepared profile is required");
        File root=child(requireDir(gameDir),"libraries"); long declared=0;
        for(Library l:profile.libs) if(l.size>=0) {
            if(l.size>MAX_ARTIFACT||l.size>MAX_TOTAL-declared)throw new IOException("Artifact size limits exceeded");
            declared+=l.size;
        }
        ArrayList<File> files=new ArrayList<File>(); ArrayList<Boolean> reused=new ArrayList<Boolean>();
        for(Library l:profile.libs) {
            File target=resolve(root,l.path); mkdirsSafe(root,target.getParentFile()); direct(target.getParentFile(),target);
            if(target.exists()) {
                if(!isRegularDirectFile(target)||l.hash==null||!matches(target,l.size,l.hash))
                    throw new IOException("Existing artifact is not verifiably identical; refusing to replace: "+l.path);
                reused.add(Boolean.TRUE);
            } else reused.add(Boolean.FALSE);
            files.add(target);
        }
        long total=0; int verified=0;
        for(int i=0;i<profile.libs.size();i++) {
            Library l=profile.libs.get(i); Downloaded result;
            long remaining=MAX_TOTAL-total;
            if(reused.get(i)) result=new Downloaded(files.get(i).length(),true);
            else result=download(l,files.get(i),remaining);
            if(result.bytes>MAX_TOTAL-total)throw new IOException("Artifact total size limit exceeded");
            total+=result.bytes; if(result.checksumVerified)verified++;
        }
        return new ArtifactResult(files,total,verified);
    }

    private static void compatibility(String text,String wanted)throws IOException {
        Object json=Json.parse(text); if(!(json instanceof List))throw new IOException("Compatibility metadata is not a JSON array");
        List<?> entries=(List<?>)json; if(entries.size()>50000)throw new IOException("Too many compatibility entries");
        for(Object e:entries) if(e instanceof Map) {
            Object l=((Map<?,?>)e).get("loader");
            if(l instanceof Map&&wanted.equals(((Map<?,?>)l).get("version")))return;
        }
        throw new IOException("Loader version is not officially listed for this Minecraft release");
    }
    private static void validateProfile(Map<String,Object> p,Loader loader,String game,String id,List<Library> libs)throws IOException {
        if(!id.equals(str(p.get("id")))||!game.equals(str(p.get("inheritsFrom"))))throw new IOException("Profile does not match requested versions");
        String main=str(p.get("mainClass"));
        String current=loader==Loader.FABRIC?"net.fabricmc.loader.impl.launch.knot.KnotClient":"org.quiltmc.loader.impl.launch.knot.KnotClient";
        if(!current.equals(main)&&!(loader==Loader.FABRIC&&"net.fabricmc.loader.launch.knot.KnotClient".equals(main)))
            throw new IOException("Unexpected loader profile entry point");
        if(libs.isEmpty()||libs.size()>MAX_LIBS)throw new IOException("Invalid loader library list");
    }
    private static List<Library> libraries(Map<String,Object> p)throws IOException {
        Object raw=p.get("libraries"); if(!(raw instanceof List))throw new IOException("Missing profile libraries");
        List<?> list=(List<?>)raw; if(list.isEmpty()||list.size()>MAX_LIBS)throw new IOException("Invalid profile library count");
        ArrayList<Library> out=new ArrayList<Library>(); HashSet<String> paths=new HashSet<String>();
        for(Object value:list) {
            Map<String,Object> item=obj(value,"library"); String coordinate=str(item.get("name"));
            if(item.containsKey("natives")||coordinate.toLowerCase(Locale.US).contains(":natives"))throw new IOException("Native loader artifacts are deliberately not downloaded");
            Maven m=Maven.parse(coordinate);
            Map<String,Object> artifact=null; Object ds=item.get("downloads");
            if(ds instanceof Map&&((Map<?,?>)ds).get("artifact") instanceof Map) artifact=cast(((Map<?,?>)ds).get("artifact"));
            String base=optional(item.get("url")), path=m.path, url;
            if(!paths.add(path))throw new IOException("Duplicate loader artifact path in profile");
            long size=-1; String digest;
            if(artifact!=null) {
                String ap=optional(artifact.get("path")); if(ap!=null&&!path.equals(ap))throw new IOException("Artifact path disagrees with Maven coordinate");
                url=repoUrl(base, path);
                String declaredUrl=optional(artifact.get("url"));
                if(declaredUrl!=null&&!url.equals(validateArtifactUrl(declaredUrl,url)))throw new IOException("Artifact URL differs from official repository path");
                size=number(artifact.get("size")); digest=digest(optional(artifact.get("sha256")),optional(artifact.get("sha1")));
            } else { url=repoUrl(base,path); size=number(item.get("size")); digest=digest(optional(item.get("sha256")),optional(item.get("sha1"))); }
            if(size>MAX_ARTIFACT)throw new IOException("Artifact exceeds per-file limit");
            out.add(new Library(coordinate,path,url,size,digest));
        }
        return Collections.unmodifiableList(out);
    }
    private static String repoUrl(String repo,String path)throws IOException {
        if(repo==null||repo.length()==0)repo="https://maven.fabricmc.net/";
        URL u=url(repo); String host=u.getHost().toLowerCase(Locale.US);
        if(!artifactHost(host)||u.getQuery()!=null||u.getRef()!=null||u.getPort()!=-1&&u.getPort()!=443||u.getPath().contains("..")||u.getPath().contains("\\")||u.getPath().contains("%"))
            throw new IOException("Non-whitelisted loader repository");
        if("maven.quiltmc.org".equals(host)&&!u.getPath().startsWith("/repository/"))throw new IOException("Quilt repository path is not allowed");
        String prefix=u.getPath().endsWith("/")?u.getPath():u.getPath()+"/";
        return validateArtifactUrl("https://"+host+prefix+path,"https://"+host+prefix+path);
    }
    private static String validateArtifactUrl(String value,String expected)throws IOException {
        URL u=url(value), e=url(expected); String host=u.getHost().toLowerCase(Locale.US);
        if(!artifactHost(host)||u.getQuery()!=null||u.getRef()!=null||u.getPort()!=-1&&u.getPort()!=443
                ||!host.equals(e.getHost().toLowerCase(Locale.US))||!u.getPath().equals(e.getPath())
                ||u.getPath().contains("..")||u.getPath().contains("\\")||u.getPath().contains("%"))throw new IOException("Artifact URL is not the exact whitelisted Maven path");
        if("maven.quiltmc.org".equals(host)&&!u.getPath().startsWith("/repository/"))throw new IOException("Quilt artifact path is not allowed");
        return u.toExternalForm();
    }
    private static URL url(String s)throws IOException {
        try { URL u=new URL(s); if(!"https".equalsIgnoreCase(u.getProtocol())||u.getHost().length()==0||u.getUserInfo()!=null)throw new IOException("HTTPS URL required"); return u; }
        catch(java.net.MalformedURLException e){throw new IOException("Malformed official URL",e);}
    }
    private static boolean artifactHost(String h){return h.equals("maven.fabricmc.net")||h.equals("maven.quiltmc.org")||h.equals("libraries.minecraft.net");}

    private static Downloaded download(Library l,File target,long remainingTotal)throws IOException {
        direct(target.getParentFile(),target);
        if(remainingTotal<0)throw new IOException("Artifact total size limit exceeded");
        if(l.size>remainingTotal)throw new IOException("Artifact total size limit exceeded");
        if(target.exists())throw new IOException("Refusing to replace existing artifact: "+l.path);
        String key=hex(sha256(l.path.getBytes("UTF-8")));
        File part=new File(target.getParentFile(),".nexus-loader-"+key+".part");
        File state=new File(target.getParentFile(),".nexus-loader-"+key+".state");
        direct(target.getParentFile(),part); direct(target.getParentFile(),state);
        byte[] stateBytes=(l.url+"\n"+l.size+"\n"+(l.hash==null?"-":l.hash)+"\n").getBytes("UTF-8");
        if(state.exists()) {
            if(!isRegularDirectFile(state)||!Arrays.equals(readBounded(state,4096),stateBytes))
                throw new IOException("Unrecognized resume state; refusing to alter it");
        } else saveNew(target.getParentFile(),state.getName(),stateBytes);
        if(part.exists()&&!isRegularDirectFile(part))throw new IOException("Unsafe partial artifact path");
        long offset=part.exists()?part.length():0;
        if(offset>MAX_ARTIFACT||offset>remainingTotal||l.size>=0&&offset>l.size)throw new IOException("Partial artifact exceeds declared size or total budget");
        if(l.size>=0&&offset==l.size) {
            if(l.hash!=null&&!matches(part,l.size,l.hash))throw new IOException("Resumed artifact checksum mismatch");
            return publishPart(part,state,target,offset,l.hash!=null);
        }
        URL u=url(l.url); if(!artifactHost(u.getHost().toLowerCase(Locale.US)))throw new IOException("Artifact host is not allowed");
        java.net.HttpURLConnection c=null; InputStream in=null; FileOutputStream out=null;
        try {
            c=openArtifactConnection(u); c.setRequestMethod("GET"); c.setConnectTimeout(CONNECT_MS); c.setReadTimeout(READ_MS);
            c.setUseCaches(false); c.setInstanceFollowRedirects(false); c.setRequestProperty("User-Agent","NexusLauncher-loader-preparer/1.0");
            if(offset>0)c.setRequestProperty("Range","bytes="+offset+"-");
            int response=c.getResponseCode();
            if(offset==0&&response!=200)throw new IOException("Official artifact server did not return HTTP 200");
            if(offset>0&&response!=206)throw new IOException("Server did not honor safe artifact resume; partial file preserved");
            long length=c.getContentLength(); long expectedSize=l.size;
            if(offset>0) {
                String range=c.getHeaderField("Content-Range");
                if(l.size>=0) {
                    String expected="bytes "+offset+"-"+(l.size-1)+"/"+l.size;
                    if(!expected.equals(range))throw new IOException("Invalid Content-Range; partial file preserved");
                } else expectedSize=rangeTotal(range,offset,length,remainingTotal);
            } else if(expectedSize<0&&length>=0) expectedSize=length;
            long expectedRemaining=expectedSize<0?-1:expectedSize-offset;
            if(length>MAX_ARTIFACT||length>remainingTotal-offset||expectedRemaining>=0&&length>=0&&length!=expectedRemaining)
                throw new IOException("Artifact response size does not match profile");
            in=c.getInputStream(); out=new FileOutputStream(part,offset>0); byte[] b=new byte[32768]; int k; long received=0;
            while((k=in.read(b))!=-1) {
                if(k==0)continue;
                received+=k; long resulting=offset+received;
                if(resulting>MAX_ARTIFACT||resulting>remainingTotal||l.size>=0&&resulting>l.size)throw new IOException("Artifact exceeds size limit");
                out.write(b,0,k);
            }
            out.flush(); out.getFD().sync(); out.close(); out=null;
            long finalSize=part.length();
            if(expectedSize>=0&&finalSize!=expectedSize)throw new IOException("Artifact length differs from profile; partial file preserved");
            if(l.hash!=null&&!matches(part,l.size,l.hash))throw new IOException("Artifact checksum mismatch; partial file preserved");
            return publishPart(part,state,target,finalSize,l.hash!=null);
        } finally {
            if(in!=null)try{in.close();}catch(IOException ignored){} if(out!=null)try{out.close();}catch(IOException ignored){}
            if(c!=null)c.disconnect();
        }
    }
    private static long rangeTotal(String value,long offset,long length,long remaining)throws IOException {
        if(value==null||!value.startsWith("bytes "))throw new IOException("Invalid Content-Range; partial file preserved");
        int dash=value.indexOf('-',6), slash=value.indexOf('/',dash+1);
        if(dash<0||slash<0)throw new IOException("Invalid Content-Range; partial file preserved");
        try {
            long start=Long.parseLong(value.substring(6,dash)), end=Long.parseLong(value.substring(dash+1,slash));
            long total=Long.parseLong(value.substring(slash+1));
            if(start!=offset||end<start||end>=total||end!=total-1||total>MAX_ARTIFACT||total>remaining||length>=0&&length!=total-offset)
                throw new IOException("Invalid Content-Range; partial file preserved");
            return total;
        } catch(NumberFormatException e) { throw new IOException("Invalid Content-Range; partial file preserved",e); }
    }
    private static java.net.HttpURLConnection openArtifactConnection(URL u)throws IOException {
        TestConnectionFactory test=testConnectionFactory;
        if(test!=null)return test.open(u);
        java.net.URLConnection raw=u.openConnection();
        if(!(raw instanceof HttpsURLConnection))throw new IOException("HTTPS artifact connection required");
        return (HttpsURLConnection)raw;
    }
    private static Downloaded publishPart(File part,File state,File target,long size,boolean verified)throws IOException {
        direct(target.getParentFile(),target); direct(target.getParentFile(),part);
        if(target.exists())throw new IOException("Refusing to replace existing artifact: "+target.getName());
        // A same-directory move publishes the complete file or leaves the resumable part in place.
        moveNoReplace(part,target);
        if(isRegularDirectFile(state))state.delete();
        return new Downloaded(size,verified);
    }
    private static boolean matches(File f,long expectedSize,String hash)throws IOException {
        if(!isRegularDirectFile(f)||hash==null)return false;
        long size=f.length(); if(size>MAX_ARTIFACT||expectedSize>=0&&size!=expectedSize)return false;
        MessageDigest digest=md(hash); InputStream in=new FileInputStream(f);
        try { byte[] b=new byte[32768]; int n; while((n=in.read(b))!=-1)digest.update(b,0,n); }
        finally { in.close(); }
        return hex(digest.digest()).equals(hash);
    }
    private static boolean isRegularDirectFile(File f)throws IOException {
        direct(f.getParentFile(),f);
        return f.getCanonicalFile().equals(f.getAbsoluteFile())&&f.isFile();
    }
    private static byte[] readBounded(File f,int max)throws IOException {
        if(f.length()>max)throw new IOException("Resume state exceeds limit");
        ByteArrayOutputStream b=new ByteArrayOutputStream(); InputStream in=new FileInputStream(f);
        try { byte[] data=new byte[1024]; int n; while((n=in.read(data))!=-1){if(b.size()>max-n)throw new IOException("Resume state exceeds limit");b.write(data,0,n);} }
        finally { in.close(); }
        return b.toByteArray();
    }
    private static byte[] sha256(byte[] bytes)throws IOException {try{return MessageDigest.getInstance("SHA-256").digest(bytes);}catch(Exception e){throw new IOException("SHA-256 unavailable",e);}}
    private static void moveNoReplace(File source,File target)throws IOException {
        try {
            Class<?> os=Class.forName("android.system.Os");
            os.getMethod("link",String.class,String.class).invoke(null,source.getAbsolutePath(),target.getAbsolutePath());
            if(!source.delete())throw new IOException("Published file but could not remove temporary link");
            return;
        } catch(ClassNotFoundException e) {
            moveWithJdkFiles(source,target); return;
        } catch(NoSuchMethodException e) {
            moveWithJdkFiles(source,target); return;
        } catch(java.lang.reflect.InvocationTargetException e) {
            // Android filesystems may reject hard links. Fall back to an exclusive destination
            // reservation and copy; createNewFile never opens or truncates an existing file.
            publishByExclusiveCopy(source,target,e.getCause());
            return;
        } catch(IllegalAccessException e) {
            publishByExclusiveCopy(source,target,e);
            return;
        }
    }
    private static void publishByExclusiveCopy(File source,File target,Throwable original)
            throws IOException {
        if (target.exists() || !target.createNewFile()) {
            throw new IOException("Refusing to replace an existing prepared artifact",original);
        }
        boolean complete=false;
        try {
            InputStream in=new FileInputStream(source);
            FileOutputStream out=new FileOutputStream(target,false);
            try {
                byte[] buffer=new byte[32768]; int count;
                while((count=in.read(buffer))!=-1) if(count>0) out.write(buffer,0,count);
                out.flush(); out.getFD().sync();
            } finally {
                try { in.close(); } finally { out.close(); }
            }
            complete=true;
        } finally {
            if(!complete && target.exists() && !target.delete()) {
                IOException cleanup=new IOException("Could not remove incomplete prepared artifact");
                cleanup.addSuppressed(original);
                throw cleanup;
            }
        }
    }
    private static void moveWithJdkFiles(File source,File target)throws IOException {
        try {
            Class<?> path=Class.forName("java.nio.file.Path"), option=Class.forName("java.nio.file.CopyOption");
            Object from=File.class.getMethod("toPath").invoke(source),to=File.class.getMethod("toPath").invoke(target);
            Object options=java.lang.reflect.Array.newInstance(option,0); Class<?> files=Class.forName("java.nio.file.Files");
            files.getMethod("move",path,path,options.getClass()).invoke(null,from,to,options);
        } catch(java.lang.reflect.InvocationTargetException e) {
            Throwable cause=e.getCause(); if(cause instanceof IOException)throw(IOException)cause;
            throw new IOException("No-replace move failed",cause);
        } catch(Exception e) { throw new IOException("No-replace move unavailable",e); }
    }
    private static MessageDigest md(String hash)throws IOException {try{return MessageDigest.getInstance(hash.length()==64?"SHA-256":"SHA-1");}catch(Exception e){throw new IOException("Checksum algorithm unavailable",e);}}
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(Locale.US,"%02x",x&255));return s.toString();}
    private static File requireDir(File f)throws IOException {if(f==null||!f.isDirectory())throw new IOException("Minecraft directory must already exist");return f.getCanonicalFile();}
    private static File child(File parent,String name)throws IOException {
        File f=new File(parent,name); if(!f.exists()&&!f.mkdir()&&!f.isDirectory())throw new IOException("Could not create loader directory");
        if(!f.isDirectory())throw new IOException("Loader path is not a directory"); direct(parent,f);return f;
    }
    private static void direct(File parent,File child)throws IOException {
        File p=parent.getCanonicalFile(),c=child.getCanonicalFile();
        if(!c.equals(new File(p,child.getName()).getAbsoluteFile()))throw new IOException("Symlink or escaped loader path refused");
    }
    private static File saveNew(File dir,String name,byte[] data)throws IOException {
        File f=new File(dir,name); direct(dir,f);
        if(f.exists())throw new IOException("Refusing to replace existing file: "+name);
        File temp=File.createTempFile(".nexus-"+name,".tmp",dir); boolean moved=false;
        try {
            FileOutputStream out=new FileOutputStream(temp,false);
            try { out.write(data); out.flush(); out.getFD().sync(); } finally { out.close(); }
            direct(dir,temp); direct(dir,f);
            moveNoReplace(temp,f); moved=true; return f;
        } finally { if(!moved&&temp.exists())temp.delete(); }
    }
    private static File saveOrReuse(File dir,String name,byte[] data)throws IOException {
        File f=new File(dir,name); direct(dir,f);
        if(f.exists()) {
            if(!isRegularDirectFile(f)||!Arrays.equals(readBounded(f,MAX_JSON),data))
                throw new IOException("Existing metadata differs; refusing to replace: "+name);
            return f;
        }
        return saveNew(dir,name,data);
    }
    private static void mkdirsSafe(File root,File dir)throws IOException {
        File r=root.getCanonicalFile(),d=dir.getCanonicalFile();
        if(!d.equals(r)&&!d.getPath().startsWith(r.getPath()+File.separator))throw new IOException("Artifact path escaped libraries directory");
        if(!dir.exists()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("Could not create artifact directory");
        File current=dir;while(current!=null&&!current.equals(r)){direct(current.getParentFile(),current);current=current.getParentFile();}
        if(current==null||!current.isDirectory())throw new IOException("Invalid artifact directory");
    }
    private static File resolve(File root,String rel)throws IOException {
        if(rel==null||rel.length()==0||rel.startsWith("/")||rel.indexOf('\\')>=0||rel.indexOf(':')>=0)throw new IOException("Unsafe Maven path");
        File result=root;for(String s:rel.split("/",-1)){if(s.length()==0||s.equals(".")||s.equals("..")||!PART.matcher(s).matches())throw new IOException("Unsafe Maven path");result=new File(result,s);}
        File r=root.getCanonicalFile(),f=result.getCanonicalFile();if(!f.getPath().startsWith(r.getPath()+File.separator))throw new IOException("Maven path escaped libraries directory");return result;
    }
    private static String fetch(String address,String host,int limit)throws IOException {
        URL u=url(address);if(!host.equalsIgnoreCase(u.getHost())||u.getPort()!=-1&&u.getPort()!=443)throw new IOException("Non-official metadata URL refused");
        HttpsURLConnection c=null;InputStream in=null;try{
            c=(HttpsURLConnection)u.openConnection();c.setRequestMethod("GET");c.setConnectTimeout(CONNECT_MS);c.setReadTimeout(READ_MS);c.setUseCaches(false);c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept","application/json");c.setRequestProperty("User-Agent","NexusLauncher-loader-preparer/1.0");
            if(c.getResponseCode()!=200)throw new IOException("Official metadata server did not return HTTP 200");
            if(c.getContentLength()>limit)throw new IOException("Metadata exceeds configured size limit");
            in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;long total=0;
            while((n=in.read(b))!=-1){total+=n;if(total>limit)throw new IOException("Metadata exceeds configured size limit");out.write(b,0,n);}return utf8(out.toByteArray());
        }finally{if(in!=null)try{in.close();}catch(IOException ignored){}if(c!=null)c.disconnect();}
    }
    private static String utf8(byte[] data)throws IOException {
        try{return java.nio.charset.Charset.forName("UTF-8").newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(data)).toString();}
        catch(java.nio.charset.CharacterCodingException e){throw new IOException("Invalid UTF-8 metadata",e);}
    }
    private static String token(String s,String label)throws IOException {if(s==null||!s.equals(s.trim())||!TOKEN.matcher(s).matches()||s.contains(".."))throw new IOException("Invalid "+label);return s;}
    private static String encode(String s)throws IOException {
        byte[] b;try{b=s.getBytes("UTF-8");}catch(java.io.UnsupportedEncodingException e){throw new IOException(e);}StringBuilder o=new StringBuilder();char[] h="0123456789ABCDEF".toCharArray();
        for(byte q:b){int x=q&255;if(x>='a'&&x<='z'||x>='A'&&x<='Z'||x>='0'&&x<='9'||x=='-'||x=='.'||x=='_'||x=='~')o.append((char)x);else o.append('%').append(h[x>>>4]).append(h[x&15]);}return o.toString();
    }
    private static Map<String,Object> obj(Object x,String label)throws IOException {if(!(x instanceof Map))throw new IOException("Invalid "+label);return cast(x);}
    @SuppressWarnings("unchecked") private static Map<String,Object> cast(Object x){return (Map<String,Object>)x;}
    private static String str(Object x)throws IOException {if(!(x instanceof String)||((String)x).length()==0)throw new IOException("Missing required profile string");return (String)x;}
    private static String optional(Object x)throws IOException {if(x==null)return null;if(!(x instanceof String))throw new IOException("Invalid profile string");return (String)x;}
    private static long number(Object x)throws IOException {
        if(x==null)return -1;
        if(!(x instanceof Number))throw new IOException("Invalid artifact size");
        if(x instanceof Double||x instanceof Float)throw new IOException("Artifact size must be an integer");
        long n=((Number)x).longValue(); if(n<0)throw new IOException("Invalid artifact size"); return n;
    }
    private static String digest(String sha256,String sha1)throws IOException {
        if(sha256!=null&&(!HASH.matcher(sha256).matches()||sha256.length()!=64))throw new IOException("Invalid official SHA-256 checksum");
        if(sha1!=null&&(!HASH.matcher(sha1).matches()||sha1.length()!=40))throw new IOException("Invalid official SHA-1 checksum");
        String h=sha256!=null?sha256:sha1;return h==null?null:h.toLowerCase(Locale.US);
    }

    public static final class PreparedProfile {
        public final Loader loader; public final String minecraftVersion,loaderVersion,profileId,metadataUrl,profileUrl;
        public final File metadataFile,profileFile; public final boolean installerExecuted=false,gameVersionFilesModified=false;
        private final List<Library> libs;
        private PreparedProfile(Loader l,String g,String v,String id,String mu,String pu,File mf,File pf,List<Library> libs){loader=l;minecraftVersion=g;loaderVersion=v;profileId=id;metadataUrl=mu;profileUrl=pu;metadataFile=mf;profileFile=pf;this.libs=libs;}
        public int artifactCount(){return libs.size();}
    }
    public static final class ArtifactResult {
        public final List<File> files; public final long bytes; public final int checksumVerifiedCount;
        public final boolean allChecksumsVerified;
        private ArtifactResult(List<File> f,long b,int verified){files=Collections.unmodifiableList(new ArrayList<File>(f));bytes=b;checksumVerifiedCount=verified;allChecksumsVerified=verified==f.size();}
    }
    private static final class Downloaded {final long bytes;final boolean checksumVerified;Downloaded(long b,boolean v){bytes=b;checksumVerified=v;}}
    private static final class Library {final String coordinate,path,url,hash;final long size;Library(String c,String p,String u,long s,String h){coordinate=c;path=p;url=u;size=s;hash=h;}}
    private static final class Maven {
        final String path;private Maven(String p){path=p;}
        static Maven parse(String value)throws IOException {
            if(value==null||value.length()>512)throw new IOException("Invalid Maven coordinate");String[] a=value.split(":",-1);
            if(a.length<3||a.length>4)throw new IOException("Invalid Maven coordinate");String g=a[0],artifact=a[1],ve=a[2],classifier=a.length==4?a[3]:null;
            int at=ve.lastIndexOf('@');String version=at<0?ve:ve.substring(0,at),ext=at<0?"jar":ve.substring(at+1);
            if(!group(g)||!PART.matcher(artifact).matches()||!PART.matcher(version).matches()||!PART.matcher(ext).matches()||version.contains("..")||artifact.contains("..")||ext.contains("..")||classifier!=null&&(!PART.matcher(classifier).matches()||classifier.contains("..")))throw new IOException("Unsafe Maven coordinate");
            String p=g.replace('.','/')+"/"+artifact+"/"+version+"/"+artifact+"-"+version+(classifier==null?"":"-"+classifier)+"."+ext;return new Maven(p);
        }
        private static boolean group(String g){if(g==null||g.length()==0||g.contains(".."))return false;for(String s:g.split("\\.",-1))if(!PART.matcher(s).matches())return false;return true;}
    }
    // Narrow package-private hooks used by the plain-JDK security self-test only.
    static Object parseJsonForTest(String s)throws IOException{return Json.parse(s);}
    static String mavenPathForTest(String s)throws IOException{return Maven.parse(s).path;}
    static String repositoryUrlForTest(String s,String p)throws IOException{return repoUrl(s,p);}
    static void validateTokenForTest(String s)throws IOException{token(s,"version");}
    static void setTestConnectionFactory(TestConnectionFactory factory){testConnectionFactory=factory;}
    static PreparedProfile singleArtifactProfileForTest(String url,String path,long size,String hash) {
        ArrayList<Library> libs=new ArrayList<Library>(); libs.add(new Library("test:fixture:1",path,url,size,hash));
        return new PreparedProfile(Loader.FABRIC,"test-game","test-loader","fixture","https://meta.fabricmc.net/","https://meta.fabricmc.net/",null,null,Collections.unmodifiableList(libs));
    }
    static File saveOrReuseForTest(File dir,String name,byte[] data)throws IOException{return saveOrReuse(dir,name,data);}
    static boolean matchesForTest(File f,long size,String hash)throws IOException{return matches(f,size,hash);}

    /** Small bounded strict parser: no external JSON runtime is needed for standalone JDK 8 tests. */
    private static final class Json {
        final String s;int i,nodes;Json(String s)throws IOException{if(s==null||s.length()>MAX_JSON)throw new IOException("JSON size limit");this.s=s;}
        static Object parse(String s)throws IOException{Json p=new Json(s);Object v=p.value(0);p.ws();if(p.i!=p.s.length())throw p.bad("Trailing JSON");return v;}
        IOException bad(String m){return new IOException(m+" at JSON offset "+i);}
        void ws(){while(i<s.length()&&(s.charAt(i)==' '||s.charAt(i)=='\n'||s.charAt(i)=='\r'||s.charAt(i)=='\t'))i++;}
        Object value(int depth)throws IOException {
            ws();if(depth>64||++nodes>100000)throw bad("JSON complexity limit");if(i>=s.length())throw bad("Unexpected end");char c=s.charAt(i);
            if(c=='{')return object(depth+1);if(c=='[')return array(depth+1);if(c=='"')return string();if(c=='t'){literal("true");return Boolean.TRUE;}if(c=='f'){literal("false");return Boolean.FALSE;}if(c=='n'){literal("null");return null;}if(c=='-'||c>='0'&&c<='9')return number();throw bad("Invalid JSON value");
        }
        Map<String,Object> object(int d)throws IOException {
            i++;ws();Map<String,Object> m=new LinkedHashMap<String,Object>();if(take('}'))return m;
            while(true){ws();if(i>=s.length()||s.charAt(i)!='"')throw bad("Expected object key");String k=string();ws();if(!take(':'))throw bad("Expected colon");Object v=value(d);if(m.containsKey(k))throw bad("Duplicate object key");m.put(k,v);ws();if(take('}'))return m;if(!take(','))throw bad("Expected comma");}
        }
        List<Object> array(int d)throws IOException {
            i++;ws();List<Object> a=new ArrayList<Object>();if(take(']'))return a;while(true){a.add(value(d));ws();if(take(']'))return a;if(!take(','))throw bad("Expected comma");}
        }
        String string()throws IOException {
            i++;StringBuilder b=new StringBuilder();while(i<s.length()){char c=s.charAt(i++);if(c=='"')return b.toString();if(c<32)throw bad("Control character in string");if(c!='\\'){b.append(c);continue;}if(i>=s.length())throw bad("Incomplete escape");char e=s.charAt(i++);
                switch(e){case '"':case '\\':case '/':b.append(e);break;case 'b':b.append('\b');break;case 'f':b.append('\f');break;case 'n':b.append('\n');break;case 'r':b.append('\r');break;case 't':b.append('\t');break;case 'u':if(i+4>s.length())throw bad("Incomplete unicode escape");try{b.append((char)Integer.parseInt(s.substring(i,i+4),16));}catch(NumberFormatException x){throw bad("Invalid unicode escape");}i+=4;break;default:throw bad("Invalid escape");}}
            throw bad("Unterminated string");
        }
        Number number()throws IOException {
            int start=i;if(take('-')&&i>=s.length())throw bad("Invalid number");if(take('0')){}else{if(i>=s.length()||s.charAt(i)<'1'||s.charAt(i)>'9')throw bad("Invalid number");while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;}
            boolean decimal=false;if(take('.')){decimal=true;if(i>=s.length()||!Character.isDigit(s.charAt(i)))throw bad("Invalid number");while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;}
            if(i<s.length()&&(s.charAt(i)=='e'||s.charAt(i)=='E')){decimal=true;i++;if(i<s.length()&&(s.charAt(i)=='+'||s.charAt(i)=='-'))i++;if(i>=s.length()||!Character.isDigit(s.charAt(i)))throw bad("Invalid exponent");while(i<s.length()&&Character.isDigit(s.charAt(i)))i++;}
            try{String number=s.substring(start,i);if(decimal)return Double.valueOf(number);return Long.valueOf(number);}catch(NumberFormatException e){throw bad("Invalid number");}
        }
        void literal(String x)throws IOException{if(!s.regionMatches(i,x,0,x.length()))throw bad("Invalid literal");i+=x.length();}
        boolean take(char c){if(i<s.length()&&s.charAt(i)==c){i++;return true;}return false;}
    }
    static void validateProfileForTest(String json,Loader loader,String game,String id)throws IOException {
        Map<String,Object> p=obj(Json.parse(json),"profile");validateProfile(p,loader,game,id,libraries(p));
    }
    static String safePathForTest(File root,String relative)throws IOException{return resolve(root,relative).getCanonicalPath();}
    static String safeArtifactUrlForTest(String value,String expected)throws IOException{return validateArtifactUrl(value,expected);}
}
