package br.com.nexuslauncher.runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/** Host and Android path inspection; ancestor traversal is not atomic. */
final class OpenAlPathChecks {
 @SuppressWarnings({"rawtypes", "unchecked"})
 static InputStream openNoFollow(File path) throws IOException {
  try {
   Class<?> nioFiles = Class.forName("java.nio.file.Files");
   Class<?> nioPath = Class.forName("java.nio.file.Path");
   Class<?> openOption = Class.forName("java.nio.file.OpenOption");
   Class<?> readOption = Class.forName("java.nio.file.StandardOpenOption");
   Class<?> linkOption = Class.forName("java.nio.file.LinkOption");
   Object options = java.lang.reflect.Array.newInstance(openOption, 2);
   java.lang.reflect.Array.set(options, 0, Enum.valueOf((Class) readOption, "READ"));
   java.lang.reflect.Array.set(options, 1, Enum.valueOf((Class) linkOption, "NOFOLLOW_LINKS"));
   Object pathObject = File.class.getMethod("toPath").invoke(path);
   Object channel = nioFiles.getMethod("newByteChannel", nioPath, options.getClass())
     .invoke(null, pathObject, options);
   return (InputStream) java.nio.channels.Channels.class
     .getMethod("newInputStream", java.nio.channels.ReadableByteChannel.class)
     .invoke(null, channel);
  } catch (ClassNotFoundException e) {
   return openAndroidNoFollow(path);
  } catch (NoSuchMethodException e) {
   return openAndroidNoFollow(path);
  } catch (IllegalAccessException e) {
   throw new IOException("cannot open file without following links", e);
  } catch (java.lang.reflect.InvocationTargetException e) {
   Throwable cause = e.getCause();
   if (cause instanceof IOException) throw (IOException) cause;
   throw new IOException("cannot open file without following links", cause);
  } catch (IllegalArgumentException e) {
   throw new IOException("cannot configure no-follow file open", e);
  }
 }
 private static InputStream openAndroidNoFollow(File path) throws IOException {
  try {
   Class<?> os = Class.forName("android.system.Os");
   Class<?> constants = Class.forName("android.system.OsConstants");
   int flags = constants.getField("O_RDONLY").getInt(null)
     | constants.getField("O_NOFOLLOW").getInt(null);
   Object descriptor = os.getMethod("open", String.class, int.class, int.class)
     .invoke(null, path.getAbsolutePath(), flags, 0);
   return new FileInputStream((java.io.FileDescriptor) descriptor);
  } catch (ClassNotFoundException e) {
   throw new IOException("platform has no supported no-follow file open", e);
  } catch (NoSuchMethodException e) {
   throw new IOException("Android no-follow open API is unavailable", e);
  } catch (NoSuchFieldException e) {
   throw new IOException("Android O_NOFOLLOW flag is unavailable", e);
  } catch (IllegalAccessException e) {
   throw new IOException("cannot open Android file without following links", e);
  } catch (java.lang.reflect.InvocationTargetException e) {
   Throwable cause = e.getCause();
   if (cause instanceof IOException) throw (IOException) cause;
   throw new IOException("cannot open Android file without following links", cause);
  }
 }
 private static boolean isSymbolicLink(File path) throws IOException {
  try {
   Class<?> nioFiles = Class.forName("java.nio.file.Files");
   Class<?> nioPath = Class.forName("java.nio.file.Path");
   Object pathObject = File.class.getMethod("toPath").invoke(path);
   Object result = nioFiles.getMethod("isSymbolicLink", nioPath).invoke(null, pathObject);
   return Boolean.TRUE.equals(result);
  } catch (ClassNotFoundException e) {
   return isAndroidSymbolicLink(path);
  } catch (NoSuchMethodException e) {
   return isAndroidSymbolicLink(path);
  } catch (IllegalAccessException e) {
   throw new IOException("cannot inspect file link status", e);
  } catch (java.lang.reflect.InvocationTargetException e) {
   throw new IOException("cannot inspect file link status", e.getCause());
  }
 }
 private static boolean isAndroidSymbolicLink(File path) throws IOException {
  try {
   Class<?> os = Class.forName("android.system.Os");
   Object stat = os.getMethod("lstat", String.class).invoke(null, path.getAbsolutePath());
   int mode = stat.getClass().getField("st_mode").getInt(stat);
   return (mode & 0170000) == 0120000;
  } catch (ClassNotFoundException e) {
   throw new IOException("no supported API for checking symbolic links", e);
  } catch (NoSuchMethodException e) {
   throw new IOException("Android lstat API is unavailable", e);
  } catch (NoSuchFieldException e) {
   throw new IOException("Android lstat metadata is unavailable", e);
  } catch (IllegalAccessException e) {
   throw new IOException("cannot inspect Android file metadata", e);
  } catch (java.lang.reflect.InvocationTargetException e) {
   throw new IOException("cannot inspect Android file metadata", e.getCause());
  }
 }
 static void checkPathChain(File path, boolean mustBeDirectory) throws IOException {
  String absolute = path.getAbsolutePath();
  if (!new File(absolute).isAbsolute()) throw new IOException("path is not absolute");
  File current = new File(File.separator);
  String[] components = absolute.split(java.util.regex.Pattern.quote(File.separator));
  for (String component : components) {
   if (component.length() == 0) continue;
   if (".".equals(component) || "..".equals(component)) {
    throw new IOException("dot path component rejected: " + component);
   }
   current = new File(current, component);
   if (isSymbolicLink(current) || !current.getAbsolutePath().equals(current.getCanonicalPath())) {
    throw new IOException("symbolic link component rejected: " + current);
   }
   if (!current.exists()) throw new IOException("missing path component: " + current);
   if (!current.equals(new File(absolute)) && !current.isDirectory()) {
    throw new IOException("non-directory path component: " + current);
   }
  }
  if (mustBeDirectory && !path.isDirectory()) throw new IOException("repository root is not a directory");
 }
}
