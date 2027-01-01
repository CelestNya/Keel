package dev.keel.netty;

/** Also compiled for legacy Netty, where TCP recovery is unavailable. */
interface TcpStatus {
    boolean resumable();
    boolean recovering();
    long resumptions();
    long received();
    long sent();
}
