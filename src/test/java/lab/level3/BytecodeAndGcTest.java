package lab.level3;

import lab.level3.bytecode.ClassFileReader;
import lab.level3.gc.GcLab;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 字节码解析 + GC 日志分析。 */
class BytecodeAndGcTest {

    @Test
    void 解析自己类的class文件() throws IOException {
        ClassFileReader.ClassFileInfo info = ClassFileReader.parseClass(ClassFileReader.DemoDish.class);
        assertEquals(0xCAFEBABE, info.magic());
        assertEquals(61, info.major(), "Java 17 的 major version");
        assertEquals("17", info.javaVersion());
        assertTrue(info.thisClass().endsWith("DemoDish"), info.thisClass());
        assertEquals("java/lang/Object", info.superClass());
        // 常量池里应有字符串常量与字段/方法引用
        assertTrue(info.constantPool().stream()
                .anyMatch(e -> e.type().equals("Utf8") && e.text().contains("赤羽台店")));
        assertTrue(info.constantPool().stream().anyMatch(e -> e.type().equals("String")));
        assertTrue(info.constantPool().stream().anyMatch(e -> e.type().equals("Methodref")));
    }

    @Test
    void 运行时编译源码再解析() throws IOException {
        ClassFileReader.ClassFileInfo info = ClassFileReader.compileAndParse("HelloLab", """
                public class HelloLab {
                    public static final long BIG = 123456789L;
                    public String greet() { return "hello"; }
                }
                """);
        assertEquals("HelloLab", info.thisClass());
        // Long 常量占两个槽位：解析器必须正确跳过，否则后面全错位
        assertTrue(info.constantPool().stream().anyMatch(e -> e.type().equals("Long")));
        assertTrue(info.constantPool().stream()
                .anyMatch(e -> e.type().equals("Utf8") && e.text().equals("greet")));
    }

    @Test
    void 魔数不对拒绝解析() {
        assertThrows(IllegalArgumentException.class,
                () -> ClassFileReader.parse(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}));
    }

    @Test
    void GC日志解析与三案例定性() {
        List<GcLab.GcEvent> events = GcLab.parseLog(GcLab.CASE_FULL_GC);
        assertEquals(4, events.size());
        assertEquals(3, events.stream().filter(GcLab.GcEvent::fullGc).count());
        assertTrue(events.get(1).afterRatio() > 0.8, "Full GC 后占用率仍高=回收不掉");

        assertEquals(GcLab.Diagnosis.FULL_GC_FREQUENT, GcLab.diagnose(GcLab.CASE_FULL_GC));
        assertEquals(GcLab.Diagnosis.HUMONGOUS_ALLOCATION, GcLab.diagnose(GcLab.CASE_HUMONGOUS));
        assertEquals(GcLab.Diagnosis.METASPACE_PRESSURE, GcLab.diagnose(GcLab.CASE_METASPACE));
        assertEquals(GcLab.Diagnosis.HEALTHY, GcLab.diagnose(GcLab.CASE_HEALTHY));
    }

    @Test
    void 内存分配演示轻量可跑() {
        assertTrue(GcLab.youngChurn(100, 16) >= 0);
        assertEquals(3, GcLab.humongousAlloc(1));
    }
}
