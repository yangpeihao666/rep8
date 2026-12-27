package lab.patterns;

/**
 * 责任链模式。场景：集团采购审批流——金额越大审批级别越高：
 * 店长（≤1千元）→ 区域经理（≤1万元）→ 财务总监（≤5万元）→ 总经理（>5万元）。
 * 每个节点只判断"我的权限够不够"，不够就转交下一节点。
 *
 * <p>为什么用责任链：一串 if-else 判断金额也能做，但审批规则一变（加一级、改额度）
 * 就要改那串判断且容易改错；链式结构里增删节点只是重新串链，每个节点可独立测试。
 * Servlet Filter 链、Spring Security 过滤器链、Netty pipeline 都是这个模式。
 *
 * <p><b>何时不用</b>：规则固定只有两三档且永不变化时，if-else 更直白；
 * 需要"每个节点都必须执行"（如全量校验）时责任链的"短路"语义不合适；
 * 链太长会让"请求到底在哪被拒"难排查——所以本实现结果里带审批人/拒绝原因。
 */
public final class ApprovalChain {

    private ApprovalChain() {}

    /** 采购申请：金额用分。 */
    public record PurchaseRequest(String applicant, String item, long amountCents) {}

    /** 审批结果：谁批的/为什么拒。 */
    public record ApprovalResult(boolean approved, String approver, String reason) {}

    public abstract static class Approver {
        private Approver next;
        private final String title;
        private final long limitCents;

        protected Approver(String title, long limitCents) {
            this.title = title;
            this.limitCents = limitCents;
        }

        public Approver setNext(Approver next) {
            this.next = next;
            return next; // 返回 next 方便链式串联 a.setNext(b).setNext(c)
        }

        public final ApprovalResult approve(PurchaseRequest request) {
            if (request.amountCents() <= limitCents) {
                return new ApprovalResult(true, title,
                        title + " 权限内批准（上限 " + limitCents / 100 + " 元）");
            }
            if (next != null) {
                return next.approve(request);
            }
            return new ApprovalResult(false, title, "金额超出全部审批权限，需董事会决议");
        }

        public String title() { return title; }
    }

    public static final class StoreManager extends Approver {
        public StoreManager() { super("店长", 1_000_00); }       // ≤1,000 元
    }

    public static final class RegionManager extends Approver {
        public RegionManager() { super("区域经理", 10_000_00); } // ≤10,000 元
    }

    public static final class FinanceDirector extends Approver {
        public FinanceDirector() { super("财务总监", 50_000_00); } // ≤50,000 元
    }

    public static final class GeneralManager extends Approver {
        public GeneralManager() { super("总经理", 500_000_00); }  // ≤500,000 元
    }

    /** 组装标准审批链，返回链头。 */
    public static Approver standardChain() {
        StoreManager head = new StoreManager();
        head.setNext(new RegionManager())
            .setNext(new FinanceDirector())
            .setNext(new GeneralManager());
        return head;
    }

    public static void main(String[] args) {
        Approver chain = standardChain();
        long[] amounts = {500_00, 5_000_00, 30_000_00, 200_000_00, 900_000_00};
        for (long amount : amounts) {
            ApprovalResult r = chain.approve(new PurchaseRequest("赤羽店", "食材采购", amount));
            System.out.println(amount / 100 + "元 -> approved=" + r.approved()
                    + " 审批人=" + r.approver() + " (" + r.reason() + ")");
        }
    }
}
