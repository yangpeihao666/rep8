package lab.networkio.rpc;

/** CalculatorService 的服务端实现，只存在于服务端进程（本 Demo 同进程模拟）。 */
public class CalculatorServiceImpl implements CalculatorService {

    @Override
    public int add(int a, int b) {
        return a + b;
    }

    @Override
    public int divide(int a, int b) {
        if (b == 0) {
            throw new ArithmeticException("除数不能为 0");
        }
        return a / b;
    }
}
