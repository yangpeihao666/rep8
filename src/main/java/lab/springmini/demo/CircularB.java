package lab.springmini.demo;

import lab.springmini.annotation.Autowired;
import lab.springmini.annotation.Component;

/** 与 CircularA 构成字段注入循环依赖，见 CircularA 的说明。 */
@Component
public class CircularB {

    @Autowired
    private CircularA a;

    public CircularA a() {
        return a;
    }

    public String whoAmI() {
        return "B";
    }
}
