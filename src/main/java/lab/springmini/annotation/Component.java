package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记一个类是容器管理的 Bean，相当于 Spring 的 @Component。
 * <p>
 * 为什么必须 RUNTIME 保留：容器是在运行期靠反射扫描注解的，
 * 如果保留级别是 SOURCE/CLASS，反射就读不到，扫描也就无从谈起。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface Component {
    /** Bean 名称；不填则用类名首字母小写（OrderServiceImpl -&gt; orderServiceImpl）。 */
    String value() default "";
}
