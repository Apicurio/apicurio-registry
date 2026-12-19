package io.apicurio.registry.serde.tracing;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #11566: the serdes declare opentelemetry-api optional, so a serializer must run with the jar
 * absent. Everything serde-related is reloaded in a child-first classloader that refuses every
 * io.opentelemetry class, which is the same linkage situation a user gets by excluding the jar.
 */
class SerDesOtelAbsentTest {

    @Test
    void tracingRunsWithoutOpenTelemetryApi() throws Exception {
        // testClasspath() documents the surefire classpath assumptions.
        URL[] classpath = testClasspath();
        try (URLClassLoader withoutOtel = classpathLoader(classpath,
                name -> name.startsWith("io.opentelemetry.") ? new ClassNotFoundException(name) : null)) {
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "io.opentelemetry.api.GlobalOpenTelemetry", false, withoutOtel),
                    "the loader must genuinely refuse opentelemetry-api, or the test proves nothing");
            // The static SerDesTracer.create() of the real entry points runs in this loader too.
            Class.forName("io.apicurio.registry.serde.AbstractSerializer", true, withoutOtel);
            Class.forName("io.apicurio.registry.serde.AbstractDeserializer", true, withoutOtel);
            runSmoke(withoutOtel);
        }
    }

    @Test
    void tracingFallsBackWhenTheApiCannotBeLinked() throws Exception {
        // A classpath whose GlobalOpenTelemetry cannot be resolved at all: the name refusal
        // surfaces as NoClassDefFoundError, a LinkageError, at create()'s probe, which is the
        // arm this exercises (a genuine half-jar link failure reaches the same catch).
        runFallback(name -> {
            if ("io.opentelemetry.api.GlobalOpenTelemetry".equals(name)) {
                throw new NoClassDefFoundError("broken api jar");
            }
            return null;
        }, loader -> {
            assertThrows(NoClassDefFoundError.class, () -> Class.forName(
                    "io.opentelemetry.api.GlobalOpenTelemetry", true, loader),
                    "the loader must genuinely fail to link opentelemetry-api");
        });
    }

    @Test
    void tracingFallsBackWhenTheContextCompanionIsMissing() throws Exception {
        // The real half-present classpath of the LinkageError arm: the api jar loads, but its
        // context companion is excluded. GlobalOpenTelemetry initializes without context, so the
        // guard fires when OpenTelemetrySerDesTracer links: it references io.opentelemetry.context
        // itself (Scope, also in Span's makeCurrent() signature), which is now missing.
        runFallback(name -> name.startsWith("io.opentelemetry.context.")
                ? new ClassNotFoundException(name) : null, loader -> {
            try {
                // The api itself genuinely loads in this loader.
                Class.forName("io.opentelemetry.api.GlobalOpenTelemetry", true, loader);
            } catch (ClassNotFoundException e) {
                throw new AssertionError(e);
            }
        });
    }

    /**
     * Runs the smoke in a child loader built around a refusal, capturing the fallback warning. JUL
     * loggers are global per name, so the warning the child-loaded tracer logs is observable here;
     * the level is pinned so a non-default JUL config above WARNING cannot swallow it.
     *
     * @param refusals   assertions to run against the loader before the smoke, to prove it refuses
     *                   and resolves exactly what its test claims
     */
    private static void runFallback(Refusal refusal, Consumer<ClassLoader> refusals) throws Exception {
        List<String> warnings = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel() == Level.WARNING) {
                    warnings.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        Logger tracerLogger = Logger.getLogger(SerDesTracer.class.getName());
        Level priorLevel = tracerLogger.getLevel();
        tracerLogger.addHandler(capture);
        tracerLogger.setLevel(Level.WARNING);
        try (URLClassLoader loader = classpathLoader(testClasspath(), refusal)) {
            refusals.accept(loader);
            Class.forName("io.apicurio.registry.serde.AbstractSerializer", true, loader);
            Class.forName("io.apicurio.registry.serde.AbstractDeserializer", true, loader);
            runSmoke(loader);
        } finally {
            tracerLogger.removeHandler(capture);
            tracerLogger.setLevel(priorLevel);
        }
        assertEquals(3, warnings.size(), "the fallback logs once per create() call: serializer, "
                + "deserializer and the smoke");
        assertTrue(warnings.get(0).contains("cannot be linked"),
                "the warning must say what happened: " + warnings);
    }

    private static URL[] testClasspath() throws Exception {
        // Under surefire java.class.path is the manifest-only booter jar; the URLClassLoader this
        // feeds resolves the real entries through its manifest Class-Path. Everything not blocked
        // loads child-first, so the serde classes resolve inside the loader, where refusal applies.
        String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] classpath = new URL[entries.length];
        for (int i = 0; i < entries.length; i++) {
            classpath[i] = new File(entries[i]).toURI().toURL();
        }
        return classpath;
    }

    private interface Refusal {
        /**
         * Decides per name: the exception the loader throws for it, or null to load it normally.
         * The loader throws a returned exception as given.
         */
        ClassNotFoundException refuse(String name);
    }

    private static URLClassLoader classpathLoader(URL[] classpath, Refusal refusal) {
        return new URLClassLoader(classpath, null) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                ClassNotFoundException refused = refusal.refuse(name);
                if (refused != null) {
                    throw refused;
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException notHere) {
                        loaded = super.loadClass(name, false);
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        };
    }

    private static void runSmoke(ClassLoader loader) throws Exception {
        // Utils.instantiate resolves configured class names through the thread context loader,
        // which is how a consumer embedding the client inside its own classloader runs it too.
        ClassLoader priorTccl = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(loader);
        try {
            runSmokeUnderTccl(loader);
        } finally {
            Thread.currentThread().setContextClassLoader(priorTccl);
        }
    }

    private static void runSmokeUnderTccl(ClassLoader loader) throws Exception {
        Class<?> smoke = Class.forName(TracingSmoke.class.getName(), true, loader);
        Method serialize = smoke.getMethod("serialize");
        assertEquals(7, serialize.invoke(null), "the traced operation must run");
        // Real records through both deserializer entry points, not just a class load. The
        // deserializeData wire form is the magic byte, a 4-byte content id the stub resolver
        // ignores, then the payload.
        Method deserialize = smoke.getMethod("deserialize", byte[].class);
        assertEquals("hello",
                deserialize.invoke(null, (Object) "hello".getBytes(StandardCharsets.UTF_8)),
                "a record must deserialize through the entry point");
        byte[] wire = new byte[1 + 4 + 5];
        wire[0] = 0x0;
        ByteBuffer.wrap(wire, 1, 4).putInt(42);
        byte[] payload = "hello".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(payload, 0, wire, 5, payload.length);
        Method deserializeData = smoke.getMethod("deserializeData", byte[].class);
        assertEquals("hello",
                deserializeData.invoke(null, (Object) wire),
                "a record must deserialize through deserializeData too");
    }
}
