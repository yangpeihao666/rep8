package lab.networkio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import lab.networkio.rpc.CalculatorService;
import lab.networkio.rpc.CalculatorServiceImpl;
import lab.networkio.rpc.RpcClient;
import lab.networkio.rpc.RpcException;
import lab.networkio.rpc.RpcServer;

/** 迷你 RPC：远程调用结果、异常回传、未注册服务。 */
@Timeout(15)
class RpcTest {

    private RpcServer server;
    private CalculatorService calculator;

    /** 未注册的服务接口，用于验证服务端报错回传。 */
    interface UnregisteredService {
        String ping();
    }

    @BeforeEach
    void startServer() throws Exception {
        server = new RpcServer(0);
        server.register(CalculatorService.class, new CalculatorServiceImpl());
        server.start();
        calculator = RpcClient.create(CalculatorService.class, "::1", server.getPort());
    }

    @AfterEach
    void stopServer() {
        server.stop();
    }

    @Test
    void remoteCallReturnsResult() {
        assertEquals(42, calculator.add(19, 23));
        assertEquals(25, calculator.divide(100, 4));
        assertEquals(-7, calculator.add(-3, -4));
    }

    @Test
    void remoteExceptionIsPropagatedWithTypeAndMessage() {
        RpcException e = assertThrows(RpcException.class, () -> calculator.divide(1, 0));
        assertEquals("java.lang.ArithmeticException", e.remoteErrorType());
        assertTrue(e.getMessage().contains("除数不能为 0"), e.getMessage());
    }

    @Test
    void unregisteredServiceFails() {
        UnregisteredService service = RpcClient.create(
                UnregisteredService.class, "::1", server.getPort());
        RpcException e = assertThrows(RpcException.class, service::ping);
        assertTrue(e.getMessage().contains("服务未注册"), e.getMessage());
    }
}
