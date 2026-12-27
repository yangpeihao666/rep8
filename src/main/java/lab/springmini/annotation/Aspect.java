package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记一个类是切面：里面用 {@link Around} 声明的通知方法会被织入匹配的 Bean。
 * 切面本身也必须是 {@link Component}，因为它同样由容器创建和管理。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Aspect {
}
