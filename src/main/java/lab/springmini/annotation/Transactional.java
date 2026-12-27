package lab.springmini.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import lab.springmini.tx.Propagation;

/**
 * 声明式事务标记。注解本身不做任何事——真正干活的是 AOP 代理：
 * 代理发现目标方法带 @Transactional，就把调用包进 TxManager.execute(...)。
 * 这正是 Spring 声明式事务的本质：注解 + 代理 + 事务管理器。
 * <p>
 * 由此也能推出经典坑：同类内部自调用（this.xxx()）不经过代理，事务不生效。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Transactional {
    Propagation propagation() default Propagation.REQUIRED;
}
