package lab.level3.bytecode;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * 字节码阅读（L3）：亲手解析 .class 文件，理解 javap 输出的每一行从哪来。
 *
 * <p>class 文件结构（JVMS §4，全部大端）：
 * <pre>
 * u4 magic            0xCAFEBABE（魔数，文件类型标识，与扩展名无关）
 * u2 minor_version / u2 major_version   （Java 17 = 61，8 = 52，21 = 65）
 * u2 constant_pool_count + cp_info[]    常量池：字面量 + 符号引用，索引从 1 开始
 * u2 access_flags     public/final/interface 等位标志
 * u2 this_class / u2 super_class        指向常量池的 Class 条目
 * u2 interfaces_count + ...
 * field_info[] / method_info[] / attribute_info[]   字段、方法（含 Code 属性里的字节码指令）
 * </pre>
 * 为什么面试爱问：理解了常量池的"符号引用"，就理解了类加载的解析阶段
 * （符号引用 → 直接引用）、动态链接、以及为什么改了方法签名要重新编译调用方
 * （二进制兼容性）。理解了 Code 属性的指令栈，就理解了 i++ 不是原子的
 * （iload/iadd/istore 三条指令）、try-finally 的复制、字符串拼接的 invokedynamic。
 *
 * <p>动态代理的字节码：JDK Proxy 在运行时用 ProxyGenerator 生成 $Proxy0 类的
 * 字节码（实现目标接口、每个方法转调 InvocationHandler.invoke），再 defineClass
 * 进内存——所以 -Djdk.proxy.ProxyGenerator.saveGeneratedFiles=true 能把它 dump
 * 出来用 javap 看。Lambda 则是 invokedynamic + LambdaMetafactory 运行时生成
 * 实现类，不产生 .class 文件。这两者是"运行时生成字节码"的两个典型。
 *
 * <p>本类只解析文件头 + 常量池（够讲清结构），方法区细节用 javap 对照讲义看。
 */
public class ClassFileReader {

    /** 常量池条目：tag 决定类型，text 是可读摘要。 */
    public record CpEntry(int index, int tag, String type, String text) {
    }

    public record ClassFileInfo(int magic, int minor, int major, int constantPoolCount,
                                int accessFlags, String thisClass, String superClass,
                                List<CpEntry> constantPool) {
        public String javaVersion() {
            // major 45 = Java 1.1，之后每代 +1：52=8, 55=11, 61=17, 65=21
            return major >= 49 ? String.valueOf(major - 44) : "1." + (major - 44);
        }
    }

    // 常量池 tag（JVMS Table 4.4-A，只列常见）
    private static String tagName(int tag) {
        return switch (tag) {
            case 1 -> "Utf8";
            case 3 -> "Integer";
            case 4 -> "Float";
            case 5 -> "Long";
            case 6 -> "Double";
            case 7 -> "Class";
            case 8 -> "String";
            case 9 -> "Fieldref";
            case 10 -> "Methodref";
            case 11 -> "InterfaceMethodref";
            case 12 -> "NameAndType";
            case 15 -> "MethodHandle";
            case 16 -> "MethodType";
            case 17 -> "Dynamic";
            case 18 -> "InvokeDynamic";
            case 19 -> "Module";
            case 20 -> "Package";
            default -> "Unknown(" + tag + ")";
        };
    }

    public static ClassFileInfo parse(byte[] bytes) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
        int magic = in.readInt();
        if (magic != 0xCAFEBABE) {
            throw new IllegalArgumentException(
                    String.format("魔数不对: 0x%08X，不是 class 文件", magic));
        }
        int minor = in.readUnsignedShort();
        int major = in.readUnsignedShort();
        int cpCount = in.readUnsignedShort();

        // 先把常量池原始条目读出来（Utf8 存字符串，其余存引用下标），再组装可读文本
        Object[] raw = new Object[cpCount];
        int[] tags = new int[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = in.readUnsignedByte();
            tags[i] = tag;
            switch (tag) {
                case 1 -> { // Utf8: u2 长度 + modified UTF-8 字节
                    int len = in.readUnsignedShort();
                    byte[] buf = in.readNBytes(len);
                    raw[i] = new String(buf, StandardCharsets.UTF_8);
                }
                case 3, 4 -> raw[i] = in.readInt();
                case 5, 6 -> {
                    raw[i] = in.readLong();
                    i++; // Long/Double 占两个槽位（历史遗留，面试小坑）
                }
                case 7, 8, 16, 19, 20 -> raw[i] = in.readUnsignedShort();
                case 9, 10, 11, 12, 17, 18 -> raw[i] = new int[]{in.readUnsignedShort(), in.readUnsignedShort()};
                case 15 -> raw[i] = new int[]{in.readUnsignedByte(), in.readUnsignedShort()};
                default -> throw new IOException("未知常量池 tag: " + tag);
            }
        }

        int accessFlags = in.readUnsignedShort();
        int thisClassIdx = in.readUnsignedShort();
        int superClassIdx = in.readUnsignedShort();

        List<CpEntry> entries = new ArrayList<>();
        for (int i = 1; i < cpCount; i++) {
            if (tags[i] == 0) continue; // Long/Double 的第二个空槽
            entries.add(new CpEntry(i, tags[i], tagName(tags[i]), describe(i, tags, raw)));
        }
        return new ClassFileInfo(magic, minor, major, cpCount, accessFlags,
                className(thisClassIdx, raw), className(superClassIdx, raw), entries);
    }

    private static String className(int classIdx, Object[] raw) {
        if (classIdx == 0) return null; // 只有 java.lang.Object 的父类是 0
        int nameIdx = (Integer) raw[classIdx];
        return (String) raw[nameIdx];
    }

    private static String describe(int i, int[] tags, Object[] raw) {
        return switch (tags[i]) {
            case 1 -> (String) raw[i];
            case 7 -> "#" + raw[i] + " // " + raw[(Integer) raw[i]];
            case 8 -> "#" + raw[i] + " // \"" + raw[(Integer) raw[i]] + "\"";
            case 9, 10, 11 -> {
                int[] ref = (int[]) raw[i];
                yield "#" + ref[0] + ".#" + ref[1];
            }
            case 12 -> {
                int[] nt = (int[]) raw[i];
                yield "#" + nt[0] + ":#" + nt[1] + " // " + raw[nt[0]] + ":" + raw[nt[1]];
            }
            default -> String.valueOf(raw[i] instanceof int[] a ? a[0] + "," + a[1] : raw[i]);
        };
    }

    /** 从 classpath 读某个已编译类的字节并解析。 */
    public static ClassFileInfo parseClass(Class<?> clazz) throws IOException {
        String resource = "/" + clazz.getName().replace('.', '/') + ".class";
        try (InputStream in = clazz.getResourceAsStream(resource)) {
            if (in == null) throw new IOException("找不到 class 资源: " + resource);
            return parse(in.readAllBytes());
        }
    }

    /**
     * 运行时编译一段源码再解析它的 class 文件——"生成字节码"的最小演示。
     * 真实框架（CGLIB/ASM）是直接拼字节数组，原理相同：产出的都是这套格式。
     */
    public static ClassFileInfo compileAndParse(String className, String source) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IllegalStateException("需要 JDK（JRE 没有编译器）");
        Path dir = Files.createTempDirectory("bytecode-lab");
        Path src = dir.resolve(className + ".java");
        Files.writeString(src, source);
        int rc = compiler.run(null, null, null, "-d", dir.toString(), src.toString());
        if (rc != 0) throw new IllegalStateException("编译失败，rc=" + rc);
        return parse(Files.readAllBytes(dir.resolve(className + ".class")));
    }

    /** 演示目标类：字段、常量、方法引用都会进常量池，方便对照 javap。 */
    public static class DemoDish {
        public static final String SHOP = "赤羽台店";
        private int price = 980;

        public int priceWithTax() {
            return price * 110 / 100;
        }
    }

    public static void main(String[] args) throws IOException {
        ClassFileInfo info = parseClass(DemoDish.class);
        System.out.printf("magic=0x%08X major=%d (Java %s) 常量池条目=%d%n",
                info.magic(), info.major(), info.javaVersion(), info.constantPoolCount() - 1);
        System.out.println("this=" + info.thisClass() + " super=" + info.superClass());
        info.constantPool().stream().limit(12)
                .forEach(e -> System.out.printf("  #%d %-14s %s%n", e.index(), e.type(), e.text()));
        System.out.println("对照命令: javap -v -p -cp target/classes 'lab.level3.bytecode.ClassFileReader$DemoDish'");
    }
}
