package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记注入点：构造器或字段。
 * <p>
 * 容器按「类型」找候选 Bean（byType），这也是为什么被依赖方通常写接口——
 * 注入点声明接口类型，容器找到唯一实现类注入进来，调用方不关心具体实现。
 */
@Target({ElementType.CONSTRUCTOR, ElementType.FIELD})
@Retention(RetentionPolicy.RUNTIME)
public @interface Autowired {
}
