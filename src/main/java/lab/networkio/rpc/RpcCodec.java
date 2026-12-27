package lab.networkio.rpc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;

/**
 * 帧编解码：4 字节长度前缀 + Java 序列化字节。
 * <p>
 * 为什么必须有长度前缀：TCP 是字节流，没有消息边界——一次 read 可能读到
 * 半个请求，也可能读到一个半请求（粘包/拆包）。先读固定 4 字节知道
 * 接下来该读多少字节，才能准确切出一帧。这是所有 RPC 协议的共同套路。
 */
final class RpcCodec {

    /** 单帧上限，防止恶意/错误的长度值让服务端试图分配超大内存。 */
    private static final int MAX_FRAME_BYTES = 10 * 1024 * 1024;

    private RpcCodec() {
    }

    static void writeFrame(DataOutputStream out, Object message) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ObjectOutputStream oos = new ObjectOutputStream(buffer)) {
            oos.writeObject(message);
        }
        byte[] bytes = buffer.toByteArray();
        out.writeInt(bytes.length);
        out.write(bytes);
        out.flush();
    }

    static Object readFrame(DataInputStream in) throws IOException, ClassNotFoundException {
        int length = in.readInt();
        if (length <= 0 || length > MAX_FRAME_BYTES) {
            throw new IOException("非法帧长度：" + length);
        }
        byte[] bytes = in.readNBytes(length); // readNBytes 会读满 length 字节或到流结束
        if (bytes.length < length) {
            throw new IOException("连接提前关闭，期望 " + length + " 字节，实际 " + bytes.length);
        }
        try (ObjectInputStream ois = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            return ois.readObject();
        }
    }
}
