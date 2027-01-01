import dev.keel.core.nativeio.NativeLibrary;
import dev.keel.core.nativeio.NativeSession;
import dev.keel.core.nativeio.QuicServer;

import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;

/** Run with only a finished mod jar on the class path, not Gradle's resources. */
public class BundleSmoke {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && !args[0].equals(NativeLibrary.classifier())) {
            throw new AssertionError("Expected " + args[0] + " but JVM selected " + NativeLibrary.classifier());
        }
        if (!NativeLibrary.load(Files.createTempDirectory("keel-smoke-"))) {
            throw new IllegalStateException(NativeLibrary.classifier(), NativeLibrary.failure());
        }
        try (QuicServer listener = QuicServer.bind(InetAddress.getLoopbackAddress(), 0, "bbr", (c, h, p) -> null);
             NativeSession client = NativeSession.client(NativeSession.ALGORITHM_ZSTD, 3, 22, 24);
             NativeSession server = NativeSession.server(NativeSession.ALGORITHM_ZSTD, 3, 22, 24)) {
            ByteBuffer data = ByteBuffer.allocateDirect(4096);
            for (int i = 0; i < data.capacity(); i++) data.put(i, (byte) i);
            int size = client.write(data, 0, data.capacity());
            ByteBuffer wire = ByteBuffer.allocateDirect(size);
            ByteBuffer result = ByteBuffer.allocateDirect(data.capacity());
            if (listener.port() == 0 || client.drainWire(wire, 0, size) != size
                    || server.readChunk(wire) != data.capacity() || wire.hasRemaining()
                    || server.drainApp(result, 0, result.capacity()) != result.capacity() || !data.equals(result)) {
                throw new AssertionError("JNI round trip failed");
            }
            System.out.println("PASS " + NativeLibrary.classifier() + " UDP " + listener.port());
        }
    }
}
