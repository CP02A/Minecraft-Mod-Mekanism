package mekanism.prefix;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Class hierarchy lookup over jars and class directories (first hit wins), with the JDK as the fallback. Only the
 * headers are read: super class, interfaces, declared methods and the targets of {@code @Mixin} classes.
 */
final class ClassPool implements Closeable {
    static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    record Info(String name, String superName, List<String> interfaces, boolean isInterface,
            Map<String, Integer> methods, List<String> mixinTargets) {
        boolean declaresInstanceMethod(String nameAndDesc) {
            Integer access = methods.get(nameAndDesc);
            return access != null && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0;
        }
    }

    private final List<File> roots;
    private final List<ZipFile> zips = new ArrayList<>();
    private final Map<String, Object> index = new HashMap<>(); // class name -> ZipFile or Path
    private final Map<String, Info> cache = new HashMap<>();
    private final Map<String, Set<String>> closures = new HashMap<>();

    ClassPool(List<File> roots) {
        this.roots = roots;
        try {
            for (File root : roots) {
                if (root.isDirectory()) {
                    Path base = root.toPath();
                    try (var files = Files.walk(base)) {
                        files.filter(p -> p.toString().endsWith(".class")).forEach(p -> {
                            String name = base.relativize(p).toString().replace(File.separatorChar, '/');
                            index.putIfAbsent(name.substring(0, name.length() - 6), p);
                        });
                    }
                } else if (root.isFile() && (root.getName().endsWith(".jar") || root.getName().endsWith(".zip"))) {
                    ZipFile zip = new ZipFile(root);
                    zips.add(zip);
                    var entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
                            index.putIfAbsent(name.substring(0, name.length() - 6), zip);
                        }
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** All class names of the roots (not the JDK). */
    Set<String> allNames() {
        return index.keySet();
    }

    /** The names of the classes in one of the roots (not the JDK). */
    List<String> classNamesIn(File root) {
        List<String> result = new ArrayList<>();
        for (var entry : index.entrySet()) {
            Object source = entry.getValue();
            if (source instanceof Path path ? path.startsWith(root.toPath())
                    : ((ZipFile) source).getName().equals(root.getPath())) {
                result.add(entry.getKey());
            }
        }
        return result;
    }

    byte[] bytes(String name) {
        Object source = index.get(name);
        try {
            if (source instanceof Path path) {
                return Files.readAllBytes(path);
            } else if (source instanceof ZipFile zip) {
                try (InputStream in = zip.getInputStream(zip.getEntry(name + ".class"))) {
                    return in.readAllBytes();
                }
            }
            try (InputStream in = ClassLoader.getSystemResourceAsStream(name + ".class")) {
                return in == null ? null : in.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    Info get(String name) {
        if (name == null || name.startsWith("[")) {
            return null;
        }
        if (cache.containsKey(name)) {
            return cache.get(name);
        }
        byte[] data = bytes(name);
        Info info = data == null ? null : parse(data);
        cache.put(name, info);
        return info;
    }

    static Info parse(byte[] data) {
        var reader = new ClassReader(data);
        Map<String, Integer> methods = new HashMap<>();
        List<String> targets = new ArrayList<>();
        boolean[] mixin = { false };
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                if (!MIXIN.equals(descriptor)) {
                    return null;
                }
                mixin[0] = true;
                return new AnnotationVisitor(Opcodes.ASM9) {
                    @Override
                    public AnnotationVisitor visitArray(String name) {
                        return new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String n, Object value) {
                                if (value instanceof Type type) {
                                    targets.add(type.getInternalName());
                                } else if (value instanceof String s && "targets".equals(name)) {
                                    targets.add(s.replace('.', '/'));
                                }
                            }
                        };
                    }
                };
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                methods.put(name + descriptor, access);
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new Info(reader.getClassName(), reader.getSuperName(), List.of(reader.getInterfaces()),
                (reader.getAccess() & Opcodes.ACC_INTERFACE) != 0, methods, mixin[0] ? targets : null);
    }

    /**
     * The type itself and all its super classes and interfaces, transitively. A mixin class also gets the closure of
     * its targets, as its members end up in them.
     */
    Set<String> closure(String name) {
        Set<String> result = closures.get(name);
        if (result != null) {
            return result;
        }
        result = new LinkedHashSet<>();
        closures.put(name, result); // cycles
        result.add(name);
        Info info = get(name);
        if (info != null) {
            if (info.superName() != null) {
                result.addAll(closure(info.superName()));
            }
            for (String iface : info.interfaces()) {
                result.addAll(closure(iface));
            }
            if (info.mixinTargets() != null) {
                for (String target : info.mixinTargets()) {
                    result.addAll(closure(target));
                }
            }
        }
        return result;
    }

    @Override
    public void close() throws IOException {
        for (ZipFile zip : zips) {
            zip.close();
        }
    }

    @Override
    public String toString() {
        return "ClassPool" + roots;
    }
}
