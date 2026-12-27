package lab.patterns;

import java.util.List;

/**
 * 模板方法模式。场景：财务/MES 报表导出——销售日报（CSV）、库存报表（JSON），
 * 流程骨架相同（取数→校验→格式化→落盘），只是每步细节不同。
 *
 * <p>为什么用模板方法：骨架只写一遍且 final 锁死顺序，子类只能填步骤、改不了流程，
 * 保证所有报表都经过校验、都有审计日志——"流程合规"靠结构保证而不是靠自觉。
 * 这是好莱坞原则（别调用我们，我们调用你）：父类流程回调子类步骤。
 *
 * <p><b>何时不用</b>：步骤差异大到骨架都不同、或子类需要跳过/重排步骤时，
 * 继承会变成枷锁，应改用策略组合（把每步做成可插拔组件）。
 * 继承层级超过两层也该警惕：模板方法适合"骨架稳定、步骤少变"的场景。
 */
public abstract class ReportExportTemplate {

    /** 模板方法：final，子类不能改流程顺序。返回导出的文本内容（演示不真落盘）。 */
    public final String export() {
        List<String> rows = loadData();
        validate(rows);
        String content = format(rows);
        writeAuditLog(rows.size());
        return content;
    }

    /** 步骤1 取数：子类实现。 */
    protected abstract List<String> loadData();

    /** 步骤2 校验：默认实现（空数据拒绝导出），子类可覆写加严。 */
    protected void validate(List<String> rows) {
        if (rows == null || rows.isEmpty()) {
            throw new IllegalStateException(reportName() + " 无数据，拒绝导出空报表");
        }
    }

    /** 步骤3 格式化：子类实现（CSV/JSON 等）。 */
    protected abstract String format(List<String> rows);

    protected abstract String reportName();

    /** 钩子：审计日志默认打一行，子类可覆写。 */
    protected void writeAuditLog(int rowCount) {
        System.out.println("[审计] 导出 " + reportName() + " 共 " + rowCount + " 行");
    }

    /** 财务销售日报：CSV。 */
    public static final class SalesDailyCsvExporter extends ReportExportTemplate {
        private final List<String> data;
        public SalesDailyCsvExporter(List<String> data) { this.data = data; }
        protected List<String> loadData() { return data; }
        protected String format(List<String> rows) {
            return "门店,销售额(分)\n" + String.join("\n", rows);
        }
        protected String reportName() { return "销售日报"; }
    }

    /** ERP 库存报表：JSON，且校验更严（不允许负库存行）。 */
    public static final class InventoryJsonExporter extends ReportExportTemplate {
        private final List<String> data;
        public InventoryJsonExporter(List<String> data) { this.data = data; }
        protected List<String> loadData() { return data; }
        @Override
        protected void validate(List<String> rows) {
            super.validate(rows);
            for (String row : rows) {
                if (row.contains(",-")) {
                    throw new IllegalStateException("库存为负，数据异常拒绝导出: " + row);
                }
            }
        }
        protected String format(List<String> rows) {
            StringBuilder sb = new StringBuilder("{\"库存\":[");
            for (int i = 0; i < rows.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append('"').append(rows.get(i)).append('"');
            }
            return sb.append("]}").toString();
        }
        protected String reportName() { return "库存报表"; }
    }

    public static void main(String[] args) {
        System.out.println(new SalesDailyCsvExporter(List.of("赤羽店,1250000", "池袋店,980000")).export());
        System.out.println(new InventoryJsonExporter(List.of("大米,500", "食用油,120")).export());
    }
}
