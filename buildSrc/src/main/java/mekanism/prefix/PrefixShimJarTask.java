package mekanism.prefix;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import com.google.gson.stream.JsonReader;

import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.CompileClasspath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * Prefixes the methods of the shim's injected interfaces in the shim jar (see {@link MemberPrefixer}) and stores the
 * list of renamed methods in it, for prefixing the Fabric classes that use them.
 */
@CacheableTask
public abstract class PrefixShimJarTask extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInputJar();

    /** The shim's compile classpath (vanilla Minecraft with the shim's interfaces injected, libraries). */
    @CompileClasspath
    public abstract ConfigurableFileCollection getClasspath();

    /** {@code shim-injected-interfaces.json} */
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getInjectedInterfaces();

    @Input
    public abstract Property<String> getPrefix();

    @Input
    public abstract ListProperty<String> getOwnPackages();

    /** Packages of the vanilla classes whose own implementations of injected methods are respected. */
    @Input
    public abstract ListProperty<String> getVanillaPackages();

    @OutputFile
    public abstract RegularFileProperty getOutputJar();

    @OutputFile
    public abstract RegularFileProperty getReportFile();

    @TaskAction
    public void run() throws IOException {
        File input = getInputJar().get().getAsFile();
        List<File> classpath = new ArrayList<>();
        classpath.add(input);
        classpath.addAll(getClasspath().getFiles());
        // Read as a stream, as the file may list a target twice
        var injected = new TreeSet<String>();
        try (var reader = new JsonReader(
                Files.newBufferedReader(getInjectedInterfaces().get().getAsFile().toPath(), StandardCharsets.UTF_8))) {
            reader.beginObject();
            while (reader.hasNext()) {
                reader.nextName();
                reader.beginArray();
                while (reader.hasNext()) {
                    injected.add(reader.nextString().replaceAll("<.*", ""));
                }
                reader.endArray();
            }
            reader.endObject();
        }

        File output = getOutputJar().get().getAsFile();
        output.getParentFile().mkdirs();
        try (var prefixer = new MemberPrefixer(getPrefix().get(), getOwnPackages().get(), classpath)) {
            List<String> kept = prefixer.decide(injected, prefixer.classesStartingWith(getVanillaPackages().get()));
            try (var zip = new ZipFile(input); var out = new ZipOutputStream(new FileOutputStream(output))) {
                var entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    byte[] data;
                    try (InputStream in = zip.getInputStream(entry)) {
                        data = in.readAllBytes();
                    }
                    if (entry.getName().endsWith(".class") && !entry.getName().startsWith("META-INF/")) {
                        byte[] transformed = prefixer.transform(data);
                        if (transformed != null) {
                            data = transformed;
                        }
                    }
                    ZipEntry copy = new ZipEntry(entry.getName());
                    copy.setTime(entry.getTime());
                    out.putNextEntry(copy);
                    out.write(data);
                    out.closeEntry();
                }
                ZipEntry list = new ZipEntry(MemberPrefixer.LIST_ENTRY);
                list.setTime(0);
                out.putNextEntry(list);
                out.write(prefixer.renamedList().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            StringBuilder report = new StringBuilder(prefixer.report());
            kept.forEach(k -> report.append("kept: ").append(k).append('\n'));
            File reportFile = getReportFile().get().getAsFile();
            reportFile.getParentFile().mkdirs();
            Files.writeString(reportFile.toPath(), report.toString(), StandardCharsets.UTF_8);
            getLogger().lifecycle(prefixer.report().lines().findFirst().orElse(""));
        }
    }
}
