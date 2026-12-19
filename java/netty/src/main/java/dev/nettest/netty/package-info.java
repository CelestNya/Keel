/**
 * Netty integration, compiled against the Netty API bundled with Minecraft.
 *
 * <p>Planned components (see {@code docs/architecture.md}):
 * <ul>
 *   <li>{@code QuicSocketChannel} / {@code QuicServerSocketChannel}: Netty channels backed by
 *       the native QUIC transport, so Minecraft's own channel initializers run unchanged;</li>
 *   <li>{@code SessionCodec}: a pipeline handler that wraps {@code NativeSession};</li>
 *   <li>{@code PrefaceDetector}: tells NetTest clients from vanilla ones on the shared TCP port;</li>
 *   <li>{@code FallbackConnector}: connects over QUIC first and falls back to TCP if the QUIC
 *       handshake fails or times out.</li>
 * </ul>
 */
package dev.nettest.netty;
