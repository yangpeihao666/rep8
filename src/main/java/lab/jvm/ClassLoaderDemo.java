package lab.jvm;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * 类加载与双亲委派演示。
 *
 * <p>双亲委派：类加载器收到加载请求时先委托父加载器，父加载不了才自己加载。
 * 层级：Bootstrap（C++ 实现，加载 java.lang 等核心类，getClassLoader() 返回 null）
 * → Platform（JDK 平台类）→ App（classpath 上的应用类）→ 自定义。
 *
 * <p>为什么要委派：①安全——防止用户写个 java.lang.String 冒充核心类，
 * 委派保证核心类永远由 Bootstrap 加载；②唯一性——同一个类只被加载一次，
 * 否则两个加载器各加载一份同名类，instanceof 都互不认（类的身份 = 全限定名 + 加载器）。
 *
 * <p>打破双亲委派的场景：①SPI/JDBC——Bootstrap 加载的 java.sql.DriverManager
 * 要找 classpath 上的驱动实现，父加载器看不见子加载器的类，只能用线程上下文类加载器
 * 反向委托；②Tomcat——每个 webapp 独立加载器隔离不同版本的同名库，
 * 采用"子优先"（先自己加载、找不到再委派），但 java.* 仍必须委派给 Bootstrap。
 * 本演示的 ChildFirstClassLoader 就是 Tomcat 式子优先的简化版。
 */
public final class ClassLoaderDemo {

    private ClassLoaderDemo() {}

    /** 打印类加载器层级，返回文本行（便于测试断言）。 */
    public static List<String> hierarchyLines() {
        List<String> lines = new ArrayList<>();
        lines.add("String 的加载器: " + String.class.getClassLoader() + "（null = Bootstrap）");
        lines.add("本类的加载器: " + ClassLoaderDemo.class.getClassLoader());
        ClassLoader loader = ClassLoaderDemo.class.getClassLoader();
        while (loader != null) {
            lines.add("加载器链: " + loader.getName() + " -> 父: "
                    + (loader.getParent() == null ? "Bootstrap(null)" : loader.getParent().getName()));
            loader = loader.getParent();
        }
        return lines;
    }

    /**
     * 从字节数组定义类的自定义加载器（内存加载）。
     * findClass 是标准扩展点：loadClass 的双亲委派骨架在 ClassLoader 里，
     * 子类只负责"父加载器找不到时，我怎么拿到字节码"。
     */
    public static final class ByteArrayClassLoader extends ClassLoader {
        private final String className;
        private final byte[] bytecode;

        public ByteArrayClassLoader(String className, byte[] bytecode, ClassLoader parent) {
            super(parent);
            this.className = className;
            this.bytecode = bytecode.clone();
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (!name.equals(className)) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytecode, 0, bytecode.length);
        }
    }

    /**
     * 子优先加载器（打破双亲委派，Tomcat 式）：指定前缀的类先自己加载，
     * 但 java.* 永远委派父加载器——核心类被冒充是安全底线，打破委派也不能碰。
     */
    public static final class ChildFirstClassLoader extends ClassLoader {
        private final String className;
        private final byte[] bytecode;

        public ChildFirstClassLoader(String className, byte[] bytecode, ClassLoader parent) {
            super(parent);
            this.className = className;
            this.bytecode = bytecode.clone();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) return loaded;
                if (name.startsWith("java.")) {
                    return super.loadClass(name, resolve); // 核心类永不子优先
                }
                if (name.equals(className)) {
                    Class<?> c = defineClass(name, bytecode, 0, bytecode.length);
                    if (resolve) resolveClass(c);
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        }
    }

    /**
     * 把一段源码在运行时编译成字节码（用 JDK 自带编译器），返回 .class 字节。
     * 为什么这样做：演示"从内存加载"需要真实字节码，又不想往仓库里塞 .class 二进制文件。
     */
    public static byte[] compileToBytecode(String className, String source) {
        try {
            Path dir = Files.createTempDirectory("classloader-demo");
            Path sourceFile = dir.resolve(className.substring(className.lastIndexOf('.') + 1) + ".java");
            Files.writeString(sourceFile, source);
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                throw new IllegalStateException("需要 JDK（JRE 没有编译器）");
            }
            int rc = compiler.run(null, null, null, "-d", dir.toString(), sourceFile.toString());
            if (rc != 0) {
                throw new IllegalStateException("演示类编译失败 rc=" + rc);
            }
            return Files.readAllBytes(dir.resolve(className.replace('.', '/') + ".class"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 演示用源码：一个不在 classpath 上的类，只能靠自定义加载器加载。 */
    public static final String GREETER_CLASS = "lab.jvm.generated.HelloGreeter";
    public static final String GREETER_SOURCE = """
            package lab.jvm.generated;
            public class HelloGreeter {
                public String greet() { return "hello from custom classloader"; }
                public static int add(int a, int b) { return a + b; }
            }
            """;

    /** 从内存字节码加载演示类（标准双亲委派路径：父加载器找不到，落到 findClass）。 */
    public static Class<?> loadGreeterFromMemory() {
        byte[] bytecode = compileToBytecode(GREETER_CLASS, GREETER_SOURCE);
        ByteArrayClassLoader loader = new ByteArrayClassLoader(
                GREETER_CLASS, bytecode, ClassLoaderDemo.class.getClassLoader());
        try {
            return loader.loadClass(GREETER_CLASS);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 从文件加载：把字节码写到临时文件再读回定义（模拟从磁盘/jar 外加载插件类）。 */
    public static Class<?> loadGreeterFromFile(Path classFile) {
        try {
            byte[] bytecode = Files.readAllBytes(classFile);
            ByteArrayClassLoader loader = new ByteArrayClassLoader(
                    GREETER_CLASS, bytecode, ClassLoaderDemo.class.getClassLoader());
            return loader.loadClass(GREETER_CLASS);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        hierarchyLines().forEach(System.out::println);
        Class<?> greeter = loadGreeterFromMemory();
        Object instance = greeter.getDeclaredConstructor().newInstance();
        System.out.println("自定义加载器加载: " + greeter.getName()
                + " 加载器=" + greeter.getClassLoader().getClass().getSimpleName());
        System.out.println("greet() = " + greeter.getMethod("greet").invoke(instance));
        System.out.println("add(2,3) = " + greeter.getMethod("add", int.class, int.class).invoke(null, 2, 3));
    }
}
