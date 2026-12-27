package lab.springmini.tx;

/**
 * 外层方法正常返回、准备提交时，却发现事务已被内层标记 rollbackOnly，
 * 最终只能回滚——用这个异常把「以为成功了其实回滚了」明确告诉调用方。
 * Spring 里有同名异常，触发场景完全一致：
 * 内层 REQUIRED 方法抛异常被外层 catch 吞掉，外层以为没事想提交，结果回滚。
 */
public class UnexpectedRollbackException extends RuntimeException {
    public UnexpectedRollbackException(String message) {
        super(message);
    }
}
