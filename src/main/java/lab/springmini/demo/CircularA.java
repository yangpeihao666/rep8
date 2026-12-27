package lab.springmini.demo;

import lab.springmini.annotation.Autowired;
import lab.springmini.annotation.Component;

/**
 * 字段注入循环依赖演示（与 CircularB 互相依赖）。
 * 能解开的原因：A 先实例化并把早期引用工厂放进三级缓存，
 * 创建 B 时 B 需要 A，拿到早期引用填进去，B 完成后再回头把 B 填进 A。
 */
@Component
public class CircularA {

    @Autowired
    private CircularB b;

    public CircularB b() {
        return b;
    }

    public String whoAmI() {
        return "A";
    }
}
