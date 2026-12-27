package lab.jvm;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class JvmLabTest {

    @Test
    void classLoaderHierarchy() {
        assertNull(String.class.getClassLoader(), "核心类由 Bootstrap 加载，返回 null");
        assertNotNull(ClassLoaderDemo.class.getClassLoader());
        assertEquals("app", ClassLoaderDemo.class.getClassLoader().getName());
        List<String> lines = ClassLoaderDemo.hierarchyLines();
        assertTrue(lines.stream().anyMatch(l -> l.contains("Bootstrap")));
        assertTrue(lines.stream().anyMatch(l -> l.contains("platform")));
    }

    @Test
    void customLoaderLoadsFromMemory() throws Exception {
        Class<?> greeter = ClassLoaderDemo.loadGreeterFromMemory();
        assertEquals(ClassLoaderDemo.GREETER_CLASS, greeter.getName());
        assertInstanceOf(ClassLoaderDemo.ByteArrayClassLoader.class, greeter.getClassLoader());
        Object instance = greeter.getDeclaredConstructor().newInstance();
        assertEquals("hello from custom classloader", greeter.getMethod("greet").invoke(instance));
        assertEquals(5, greeter.getMethod("add", int.class, int.class).invoke(null, 2, 3));
    }

    @Test
    void sameNameDifferentLoadersAreDifferentClasses() {
        Class<?> a = ClassLoaderDemo.loadGreeterFromMemory();
        Class<?> b = ClassLoaderDemo.loadGreeterFromMemory();
        assertNotSame(a, b, "类身份 = 全限定名 + 加载器，两个加载器加载的同名类互不相等");
        assertNotSame(a.getClassLoader(), b.getClassLoader());
    }

    @Test
    void customLoaderLoadsFromFile() throws Exception {
        byte[] bytecode = ClassLoaderDemo.compileToBytecode(
                ClassLoaderDemo.GREETER_CLASS, ClassLoaderDemo.GREETER_SOURCE);
        Path file = Files.createTempFile("HelloGreeter", ".class");
        try {
            Files.write(file, bytecode);
            Class<?> greeter = ClassLoaderDemo.loadGreeterFromFile(file);
            Object instance = greeter.getDeclaredConstructor().newInstance();
            assertEquals("hello from custom classloader",
                    greeter.getMethod("greet").invoke(instance));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    @Test
    void childFirstLoaderStillDelegatesCoreClasses() throws Exception {
        byte[] bytecode = ClassLoaderDemo.compileToBytecode(
                ClassLoaderDemo.GREETER_CLASS, ClassLoaderDemo.GREETER_SOURCE);
        ClassLoaderDemo.ChildFirstClassLoader loader = new ClassLoaderDemo.ChildFirstClassLoader(
                ClassLoaderDemo.GREETER_CLASS, bytecode, JvmLabTest.class.getClassLoader());
        Class<?> greeter = loader.loadClass(ClassLoaderDemo.GREETER_CLASS);
        assertSame(loader, greeter.getClassLoader(), "子优先：自己先加载");
        Class<?> string = loader.loadClass("java.lang.String");
        assertNull(string.getClassLoader(), "java.* 永远委派 Bootstrap，打破委派不能碰核心类");
        assertSame(String.class, string);
    }

    @Test
    void benchmarkProducesConsistentChecksum() throws Throwable {
        int iterations = 20_000;
        ReflectionBenchmark.Result r = ReflectionBenchmark.run(iterations);
        // 四条路径各算 iterations 次 199*3，校验和必须一致——证明四种调用结果相同
        assertEquals(4L * iterations * 199 * 3, r.checksum());
        assertTrue(r.directNanos() > 0 && r.reflectionNanos() > 0
                && r.proxyNanos() > 0 && r.methodHandleNanos() > 0);
        // 不断言谁快谁慢：CI 机器噪声大，数量级对比看 main 输出
    }

    @Test
    void memoryLeakDemoDefaultsToOff() {
        MemoryLeakDemo.clear();
        try {
            MemoryLeakDemo.main(new String[]{}); // 无参数：只打印，不分配
            assertEquals(0, MemoryLeakDemo.leakedChunks(), "默认不跑，绝不真泄漏");
            MemoryLeakDemo.leakOne(1024);
            MemoryLeakDemo.leakOne(2048);
            assertEquals(2, MemoryLeakDemo.leakedChunks());
            assertEquals(3072, MemoryLeakDemo.leakedBytes());
        } finally {
            MemoryLeakDemo.clear();
        }
        assertEquals(0, MemoryLeakDemo.leakedChunks());
    }
}
