package lab.level3.gc;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * GC 调优实战（L3）：日志分析器 + 三份模拟案例 + 内存分配演示。
 *
 * <p>先立规矩：<b>GC 调优的第一步永远是看日志，不是改参数</b>。
 * 开日志：{@code -Xlog:gc*:file=gc.log:time,uptime:filecount=5,filesize=20M}（JDK 9+ 统一日志）。
 * 一行 GC 日志读什么：触发原因、回收类型、停顿多久、回收前后堆占用、
 * 晋升了多少。三个健康指标：吞吐（GC 时间占比 &lt; 5%）、停顿（P99 是否超 SLA）、
 * Full GC 频率（正常业务应接近于零）。
 *
 * <p>三份模拟案例（讲义里逐行拆，代码里可被分析器分类断言）：
 * <ol>
 *   <li><b>Full GC 频繁</b>：老年代回收后占用仍居高不下（回收不掉 = 泄漏或缓存无上限），
 *       或元空间/显式 System.gc() 触发。排查：jmap -histo 看大户、dump 查支配树。</li>
 *   <li><b>大对象</b>：G1 里超过 Region 一半的对象叫 Humongous，直接进老年代，
 *       频繁分配大数组/大字符串会触发并发标记甚至 Full GC。排查：找大分配点，
 *       改流式处理/分片，调大 Region（-XX:G1HeapRegionSize）。</li>
 *   <li><b>元空间溢出</b>：动态生成类（代理/CGLIB/脚本引擎）不释放，
 *       或类加载器泄漏。Metaspace 是本地内存不在堆里，-Xmx 管不着，
 *       要设 -XX:MaxMetaspaceSize 封顶并查类加载器数量（jcmd VM.classloader_stats）。</li>
 * </ol>
 * 排查步骤清单（讲义有完整版）：确认现象（日志）→ 分型（哪种 GC/哪代）→
 * 定位分配/泄漏点（jmap/jstack/async-profiler）→ 改代码优先于改参数 →
 * 改参数一次只改一个 → 压测对比吞吐与停顿 → 上线观察。
 */
public class GcLab {

    /** 一条 GC 事件的解析结果。堆占用单位 MB。 */
    public record GcEvent(String cause, boolean fullGc, double pauseMs,
                          long heapBeforeMb, long heapAfterMb, long heapTotalMb) {
        /** 回收后占用率：Full GC 后仍 >85% 基本可判定泄漏/缓存无界。 */
        public double afterRatio() {
            return heapTotalMb == 0 ? 0 : (double) heapAfterMb / heapTotalMb;
        }
    }

    public enum Diagnosis {
        HEALTHY, FULL_GC_FREQUENT, HUMONGOUS_ALLOCATION, METASPACE_PRESSURE, HIGH_PAUSE
    }

    // 形如: [2026-12-27T10:00:01.123+0900][123.456s] GC(42) Pause Full (Allocation Failure) 1800M->1650M(2048M) 850.123ms
    // 原因段可能有两组括号：Pause Young (Normal) (G1 Evacuation Pause) 900M->...
    private static final Pattern GC_LINE = Pattern.compile(
            "GC\\(\\d+\\) Pause (\\w+)((?: \\([^)]+\\))*) (\\d+)M->(\\d+)M\\((\\d+)M\\) ([\\d.]+)ms");
    private static final Pattern HUMONGOUS = Pattern.compile("(?i)humongous");
    private static final Pattern METASPACE = Pattern.compile("(?i)metaspace");

    public static List<GcEvent> parseLog(String log) {
        List<GcEvent> events = new ArrayList<>();
        for (String line : log.lines().toList()) {
            Matcher m = GC_LINE.matcher(line);
            if (m.find()) {
                String kind = m.group(1);
                String cause = m.group(2).trim();
                events.add(new GcEvent(cause, kind.equalsIgnoreCase("Full"),
                        Double.parseDouble(m.group(6)),
                        Long.parseLong(m.group(3)), Long.parseLong(m.group(4)),
                        Long.parseLong(m.group(5))));
            }
        }
        return events;
    }

    /** 按规则给一份日志定性——规则本身就是排查清单的浓缩。 */
    public static Diagnosis diagnose(String log) {
        List<GcEvent> events = parseLog(log);
        if (METASPACE.matcher(log).find() && log.toLowerCase().contains("outofmemoryerror")) {
            return Diagnosis.METASPACE_PRESSURE;
        }
        long fullCount = events.stream().filter(GcEvent::fullGc).count();
        boolean fullIneffective = events.stream()
                .anyMatch(e -> e.fullGc() && e.afterRatio() > 0.85);
        if (fullCount >= 3 || fullIneffective) return Diagnosis.FULL_GC_FREQUENT;
        if (HUMONGOUS.matcher(log).find()) return Diagnosis.HUMONGOUS_ALLOCATION;
        if (events.stream().anyMatch(e -> e.pauseMs() > 500)) return Diagnosis.HIGH_PAUSE;
        return Diagnosis.HEALTHY;
    }

    // ---------------------------------------------------------------- 三份模拟案例日志

    /** 案例1：Full GC 频繁且回收不掉——老年代 2048M，Full 后还剩 1650M+，典型泄漏/无界缓存。 */
    public static final String CASE_FULL_GC = """
            [2026-12-27T10:00:01.100+0900][100.100s] GC(40) Pause Young (Normal) (G1 Evacuation Pause) 900M->620M(2048M) 45.200ms
            [2026-12-27T10:00:31.100+0900][130.100s] GC(41) Pause Full (Allocation Failure) 1980M->1650M(2048M) 850.123ms
            [2026-12-27T10:01:02.100+0900][161.100s] GC(42) Pause Full (Allocation Failure) 2010M->1720M(2048M) 920.456ms
            [2026-12-27T10:01:33.100+0900][192.100s] GC(43) Pause Full (Allocation Failure) 2030M->1780M(2048M) 1010.789ms
            """;

    /** 案例2：大对象——报表导出一次性拼 300MB 字符串，Humongous 直达老年代。 */
    public static final String CASE_HUMONGOUS = """
            [2026-12-27T11:00:01.100+0900][200.100s] GC(50) Pause Young (Normal) (G1 Evacuation Pause) 700M->300M(2048M) 30.100ms
            [2026-12-27T11:00:05.100+0900][204.100s] GC(51) Humongous region allocation: 320M object, starting concurrent mark
            [2026-12-27T11:00:06.100+0900][205.100s] GC(52) Pause Young (Concurrent Start) (G1 Humongous Allocation) 1200M->980M(2048M) 120.500ms
            [2026-12-27T11:00:20.100+0900][219.100s] GC(53) Pause Full (G1 Compaction Pause) 1900M->400M(2048M) 600.000ms
            """;

    /** 案例3：元空间——动态代理类越生成越多，Metaspace 撑爆本地内存。 */
    public static final String CASE_METASPACE = """
            [2026-12-27T12:00:01.100+0900][300.100s] GC(60) Pause Full (Metadata GC Threshold) 800M->500M(2048M) 300.000ms
            [2026-12-27T12:00:10.100+0900][309.100s] GC(61) Pause Full (Metadata GC Threshold) 820M->510M(2048M) 320.000ms
            java.lang.OutOfMemoryError: Metaspace
                at java.lang.ClassLoader.defineClass1(Native Method)
            """;

    /** 健康日志对照组：Young GC 为主、停顿短、回收后占用低。 */
    public static final String CASE_HEALTHY = """
            [2026-12-27T13:00:01.100+0900][400.100s] GC(70) Pause Young (Normal) (G1 Evacuation Pause) 900M->350M(2048M) 25.000ms
            [2026-12-27T13:00:11.100+0900][410.100s] GC(71) Pause Young (Normal) (G1 Evacuation Pause) 880M->340M(2048M) 22.000ms
            """;

    // ---------------------------------------------------------------- 内存分配演示（默认轻量）

    /**
     * 年轻代 churn 演示：分配大量短命对象，观察 Young GC。
     * 默认 main 只跑小规模；想看真日志：java -Xmx128m -Xlog:gc -cp target/classes lab.level3.gc.GcLab churn
     */
    public static long youngChurn(int rounds, int objectKb) {
        long checksum = 0;
        for (int i = 0; i < rounds; i++) {
            byte[] buf = new byte[objectKb * 1024];
            buf[0] = (byte) i;
            checksum += buf[0]; // 防 JIT 把分配优化掉
        }
        return checksum;
    }

    /** 大对象演示：单个大数组（G1 下超 Region 一半即 Humongous）。只分配一个，不跑重活。 */
    public static long humongousAlloc(int sizeMb) {
        byte[] big = new byte[sizeMb * 1024 * 1024];
        big[0] = 1;
        big[big.length - 1] = 2;
        return big[0] + big[big.length - 1];
    }

    /** 泄漏形状演示：静态集合只进不出——Full GC 回收不掉的典型长相。 */
    public static final List<byte[]> LEAK_SINK = new ArrayList<>();

    public static void leak(int count, int objectKb) {
        for (int i = 0; i < count; i++) {
            LEAK_SINK.add(new byte[objectKb * 1024]);
        }
    }

    public static void main(String[] args) {
        System.out.println("案例1 Full GC频繁 -> " + diagnose(CASE_FULL_GC));
        System.out.println("案例2 大对象     -> " + diagnose(CASE_HUMONGOUS));
        System.out.println("案例3 元空间     -> " + diagnose(CASE_METASPACE));
        System.out.println("对照 健康        -> " + diagnose(CASE_HEALTHY));
        if (args.length > 0 && args[0].equals("churn")) {
            System.out.println("churn checksum=" + youngChurn(50_000, 16));
        } else {
            System.out.println("轻量分配 checksum=" + youngChurn(1_000, 16)
                    + "（加重活: 传 churn 参数并配 -Xlog:gc 观察）");
        }
    }
}
