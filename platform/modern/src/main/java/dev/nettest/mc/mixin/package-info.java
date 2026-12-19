/**
 * Mixins into Minecraft's networking. Each mixin only delegates to loader-independent
 * code in {@code dev.nettest.netty}; planned injection points (1.21.1, Mojang names):
 * <ul>
 *   <li>{@code ServerConnectionListener#startTcpServerListener}: bind QUIC on the same port
 *       and wrap the child initializer with the NetTest preface detector;</li>
 *   <li>{@code Connection#connect}: try QUIC first on the client, falling back to TCP;</li>
 *   <li>{@code Connection#setupCompression}: skip vanilla zlib on NetTest sessions;</li>
 *   <li>{@code Connection#setEncryptionKey}: place the cipher outside the NetTest codec.</li>
 * </ul>
 */
package dev.nettest.mc.mixin;
