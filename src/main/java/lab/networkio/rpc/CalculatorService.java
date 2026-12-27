package lab.networkio.rpc;

/** RPC Demo 服务接口：客户端和服务端共享同一份接口定义，这是 RPC 的前提。 */
public interface CalculatorService {
    int add(int a, int b);

    /** 除数为 0 时抛 ArithmeticException，用于演示异常跨网络回传。 */
    int divide(int a, int b);
}
