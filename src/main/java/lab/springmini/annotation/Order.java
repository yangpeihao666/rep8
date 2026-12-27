package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 切面顺序：数值越小越靠外（先进入、后退出），和 Spring @Order 语义一致。
 * 为什么需要显式顺序：多个切面织入同一方法时谁包谁会改变行为
 * （比如事务切面在日志切面外层还是内层，日志里能不能看到回滚），
 * 不能靠扫描顺序这种不确定因素。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Order {
    int value() default Integer.MAX_VALUE;
}
