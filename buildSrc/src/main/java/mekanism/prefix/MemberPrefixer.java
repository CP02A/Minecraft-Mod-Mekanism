package mekanism.prefix;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.Handle;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;

/**
 * Renames the methods of the shim's injected interfaces to {@code <prefix><name>} in compiled classes (isolation rule
 * 4, see docs/fabric-port-status.md, "Member prefixing"): the declarations in the interfaces, the overrides in Mekanism's own
 * classes and mixins, and all call sites and method handles.
 * <p>
 * A reference {@code owner.name desc} (or a declaration in {@code owner}) is renamed when a renamed interface
 * method with that name and descriptor is among the supertypes of {@code owner} (for a mixin: of its targets too),
 * unless a foreign type (not in Mekanism's packages: vanilla, Fabric API, ...) among them declares it as well. Such a
 * reference really means the foreign method (e.g. Fabric's {@code FabricItemStack#getCraftingRemainder()}), which
 * keeps its name.
 * <p>
 * Which interface methods are renamed is decided once, by {@link #decide}, when the shim jar is prefixed, and stored
 * in the jar ({@link #LIST_ENTRY}); the Fabric classes are then prefixed with that list. An interface method is not
 * renamed if a foreign super interface declares it, or if a vanilla class that implements the interface already
 * declares it (then the vanilla method implements it, like on NeoForge, and calls through the interface must keep
 * reaching it).
 */
public final class MemberPrefixer implements AutoCloseable {
    public static final String LIST_ENTRY = "META-INF/mekanism-prefixed-members.txt";
    private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";

    private final String prefix;
    private final List<String> ownPackages;
    private final ClassPool pool;
    /** interface -> renamed name+descriptor */
    private final Map<String, Set<String>> renamed = new TreeMap<>();
    private final Set<String> renamedKeys = new HashSet<>();
    private final List<Bridge> bridges = new ArrayList<>();
    private final Map<String, String> decisions = new HashMap<>();

    // Statistics
    private int changedClasses;
    private int renamedDeclarations;
    private int renamedReferences;
    private final List<String> addedBridges = new ArrayList<>();

    /**
     * A method that a Fabric API interface asks for, generated in each of Mekanism's classes that override a renamed
     * shim method. The generated method calls {@code helper.<name>(this, arguments...)}.
     *
     * @param base     the class the generated method's owner has to extend (also the type of the helper's first
     *                 parameter), e.g. {@code net/minecraft/world/item/Item}
     * @param trigger  the unprefixed name and descriptor of the shim method an Mekanism class has to override
     * @param name     name of the generated method
     * @param desc     descriptor of the generated method
     * @param helper   class with the static helper method
     */
    public record Bridge(String base, String trigger, String name, String desc, String helper) {
        /** {@code base#triggerNameDesc -> nameDesc @ helper} */
        public static Bridge parse(String spec) {
            String[] parts = spec.split("\\s*(->|@)\\s*");
            int hash = parts[0].indexOf('#');
            int paren = parts[1].indexOf('(');
            return new Bridge(parts[0].substring(0, hash), parts[0].substring(hash + 1),
                    parts[1].substring(0, paren), parts[1].substring(paren), parts[2]);
        }
    }

    /**
     * @param classpath   classes and jars for the hierarchy lookup, including the classes to transform (unprefixed
     *                    shim before the prefixed one)
     * @param ownPackages internal name prefixes of Mekanism's own types (e.g. {@code mekanism/})
     */
    public MemberPrefixer(String prefix, List<String> ownPackages, List<File> classpath) {
        this.prefix = prefix;
        this.ownPackages = ownPackages;
        this.pool = new ClassPool(classpath);
    }

    /** The classes on the classpath whose names start with one of the prefixes. */
    public List<String> classesStartingWith(List<String> prefixes) {
        return pool.allNames().stream().filter(n -> prefixes.stream().anyMatch(n::startsWith)).sorted().toList();
    }

    public void addBridge(String spec) {
        bridges.add(Bridge.parse(spec));
    }

    private boolean isOwn(String name) {
        return ownPackages.stream().anyMatch(name::startsWith);
    }

    /**
     * Decides which methods of the injected interfaces (and their own super interfaces) are renamed.
     *
     * @param injected       the interfaces injected into vanilla classes (internal names)
     * @param vanillaClasses the classes whose implementations of the interfaces are taken into account
     * @return the methods that are not renamed, with the reason
     */
    public List<String> decide(Set<String> injected, List<String> vanillaClasses) {
        Set<String> interfaces = new TreeSet<>();
        for (String iface : injected) {
            for (String type : pool.closure(iface)) {
                ClassPool.Info info = pool.get(type);
                if (info != null && info.isInterface() && isOwn(type)) {
                    interfaces.add(type);
                }
            }
        }
        // interface -> name+desc -> why it keeps its name
        Map<String, Map<String, String>> kept = new TreeMap<>();
        for (String iface : interfaces) {
            Set<String> methods = new TreeSet<>();
            for (var entry : pool.get(iface).methods().entrySet()) {
                String key = entry.getKey();
                int access = entry.getValue();
                if (key.startsWith("<") || key.startsWith(prefix)
                        || (access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC)) != 0) {
                    continue;
                }
                String foreign = foreignDeclaration(iface, key);
                if (foreign != null) {
                    kept.computeIfAbsent(iface, k -> new TreeMap<>()).put(key,
                            "overrides " + foreign + " (foreign super interface)");
                    continue;
                }
                methods.add(key);
            }
            renamed.put(iface, methods);
        }
        // Vanilla classes that implement a method of an interface they get injected themselves
        for (String name : vanillaClasses) {
            ClassPool.Info info = pool.get(name);
            if (info == null || info.isInterface() || isOwn(name)) {
                continue;
            }
            for (String type : pool.closure(name)) {
                Set<String> methods = renamed.get(type);
                if (methods == null || methods.isEmpty()) {
                    continue;
                }
                for (String key : List.copyOf(methods)) {
                    String implementer = vanillaImplementation(name, key);
                    if (implementer != null) {
                        methods.remove(key);
                        kept.computeIfAbsent(type, k -> new TreeMap<>()).put(key,
                                "implemented by vanilla " + implementer);
                    }
                }
            }
        }
        renamed.values().removeIf(Set::isEmpty);
        indexKeys();
        List<String> result = new ArrayList<>();
        kept.forEach((iface, methods) -> methods.forEach((key, why) -> result.add(iface + " " + key + ": " + why)));
        return result;
    }

    /** The foreign super type of {@code owner} that declares the method, if any. */
    private String foreignDeclaration(String owner, String key) {
        for (String type : pool.closure(owner)) {
            if (!isOwn(type)) {
                ClassPool.Info info = pool.get(type);
                if (info != null && info.declaresInstanceMethod(key)) {
                    return type;
                }
            }
        }
        return null;
    }

    /** A vanilla class in the super class chain of {@code name} that declares the (non-private) method. */
    private String vanillaImplementation(String name, String key) {
        for (String c = name; c != null;) {
            ClassPool.Info info = pool.get(c);
            if (info == null) {
                return null;
            }
            if (!isOwn(c) && info.declaresInstanceMethod(key)) {
                return c;
            }
            c = info.superName();
        }
        return null;
    }

    private void indexKeys() {
        renamedKeys.clear();
        renamed.values().forEach(renamedKeys::addAll);
    }

    /** The decisions in the format of {@link #LIST_ENTRY}: {@code interface name+desc} per line. */
    public String renamedList() {
        StringBuilder out = new StringBuilder();
        renamed.forEach((iface, methods) -> methods.forEach(m -> out.append(iface).append(' ').append(m).append('\n')));
        return out.toString();
    }

    public void readRenamedList(String text) {
        renamed.clear();
        for (String line : text.split("\n")) {
            line = line.strip();
            if (!line.isEmpty()) {
                int space = line.indexOf(' ');
                renamed.computeIfAbsent(line.substring(0, space), k -> new TreeSet<>()).add(line.substring(space + 1));
            }
        }
        indexKeys();
    }

    public int renamedMethodCount() {
        return renamed.values().stream().mapToInt(Set::size).sum();
    }

    public int renamedInterfaceCount() {
        return renamed.size();
    }

    String mapMethodName(String owner, String name, String desc) {
        if (name.startsWith("<") || name.startsWith(prefix) || !renamedKeys.contains(name + desc)
                || owner.startsWith("[")) {
            return name;
        }
        String cacheKey = owner + '.' + name + desc;
        String cached = decisions.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        String key = name + desc;
        String result = name;
        for (String type : pool.closure(owner)) {
            Set<String> methods = renamed.get(type);
            if (methods != null && methods.contains(key)) {
                result = foreignDeclaration(owner, key) == null ? prefix + name : name;
                break;
            }
        }
        decisions.put(cacheKey, result);
        return result;
    }

    /** Transforms a class; returns null if nothing changed. */
    public byte[] transform(byte[] data) {
        var reader = new ClassReader(data);
        var writer = new ClassWriter(0);
        String className = reader.getClassName();
        int[] changes = { 0, 0 };
        Remapper remapper = new Remapper() {
            @Override
            public String mapMethodName(String owner, String name, String descriptor) {
                String mapped = MemberPrefixer.this.mapMethodName(owner, name, descriptor);
                if (!mapped.equals(name)) {
                    changes[owner.equals(className) ? 0 : 1]++;
                }
                return mapped;
            }
        };
        ClassVisitor visitor = new BridgeAdder(writer, className);
        reader.accept(new ClassRemapper(visitor, remapper) {
            @Override
            protected MethodVisitor createMethodRemapper(MethodVisitor methodVisitor) {
                return new MethodRemapper(api, methodVisitor, remapper) {
                    @Override
                    public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrapMethodHandle,
                            Object... bootstrapMethodArguments) {
                        // Lambdas and method references: the name is the one of the functional interface's method
                        if (LAMBDA_METAFACTORY.equals(bootstrapMethodHandle.getOwner())
                                && bootstrapMethodArguments.length > 0
                                && bootstrapMethodArguments[0] instanceof Type samType) {
                            String iface = Type.getReturnType(descriptor).getInternalName();
                            name = remapper.mapMethodName(iface, name, samType.getDescriptor());
                        }
                        super.visitInvokeDynamicInsn(name, descriptor, bootstrapMethodHandle,
                                bootstrapMethodArguments);
                    }
                };
            }
        }, 0);
        boolean bridged = ((BridgeAdder) visitor).added;
        if (changes[0] == 0 && changes[1] == 0 && !bridged) {
            return null;
        }
        changedClasses++;
        int declarations = countDeclarations(writer.toByteArray(), data);
        renamedDeclarations += declarations;
        renamedReferences += changes[0] + changes[1] - declarations;
        return writer.toByteArray();
    }

    private int countDeclarations(byte[] after, byte[] before) {
        Set<String> old = ClassPool.parse(before).methods().keySet();
        int count = 0;
        for (String key : ClassPool.parse(after).methods().keySet()) {
            if (key.startsWith(prefix) && !old.contains(key)) {
                count++;
            }
        }
        return count;
    }

    /** Adds the {@link Bridge} methods to Mekanism's own (non-mixin) classes. */
    private final class BridgeAdder extends ClassVisitor {
        private final String className;
        private final Set<String> declared = new HashSet<>();
        private boolean skip;
        boolean added;

        BridgeAdder(ClassVisitor next, String className) {
            super(Opcodes.ASM9, next);
            this.className = className;
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName,
                String[] interfaces) {
            ClassPool.Info info = pool.get(name);
            skip = bridges.isEmpty() || (access & Opcodes.ACC_INTERFACE) != 0 || !isOwn(name)
                    || (info != null && info.mixinTargets() != null);
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            declared.add(name + descriptor);
            return super.visitMethod(access, name, descriptor, signature, exceptions);
        }

        @Override
        public void visitEnd() {
            if (!skip) {
                for (Bridge bridge : bridges) {
                    if (declared.contains(prefix + bridge.trigger()) && !declared.contains(bridge.name() + bridge.desc())
                            && pool.closure(className).contains(bridge.base())) {
                        addBridge(bridge);
                    }
                }
            }
            super.visitEnd();
        }

        private void addBridge(Bridge bridge) {
            Type[] args = Type.getArgumentTypes(bridge.desc());
            Type ret = Type.getReturnType(bridge.desc());
            MethodVisitor mv = super.visitMethod(Opcodes.ACC_PUBLIC, bridge.name(), bridge.desc(), null, null);
            mv.visitCode();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            int slot = 1;
            for (Type arg : args) {
                mv.visitVarInsn(arg.getOpcode(Opcodes.ILOAD), slot);
                slot += arg.getSize();
            }
            String helperDesc = "(L" + bridge.base() + ";" + bridge.desc().substring(1);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, bridge.helper(), bridge.name(), helperDesc, false);
            mv.visitInsn(ret.getOpcode(Opcodes.IRETURN));
            mv.visitMaxs(Math.max(slot, ret.getSize()), slot);
            mv.visitEnd();
            added = true;
            addedBridges.add(className + "#" + bridge.name() + bridge.desc());
        }
    }

    /** Transforms the classes of a directory in place. */
    public void transformDirectory(File dir) {
        try {
            for (String name : pool.classNamesIn(dir)) {
                File file = new File(dir, name + ".class");
                byte[] result = transform(Files.readAllBytes(file.toPath()));
                if (result != null) {
                    Files.write(file.toPath(), result);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public String report() {
        StringBuilder out = new StringBuilder();
        out.append("Prefix ").append(prefix).append(": ").append(renamedMethodCount()).append(" methods of ")
                .append(renamedInterfaceCount()).append(" injected interfaces renamed; this run: ").append(changedClasses)
                .append(" classes changed, ").append(renamedDeclarations).append(" declarations and ")
                .append(renamedReferences).append(" references renamed, ").append(addedBridges.size())
                .append(" bridges added\n");
        addedBridges.forEach(b -> out.append("bridge: ").append(b).append('\n'));
        return out.toString();
    }

    public static String read(File file) {
        try {
            return Files.readString(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void close() throws IOException {
        pool.close();
    }
}
