package dev.keel.mc.fabric;

/** Shared by Fabric Networking API (including Reforged) and Minecraft's verification tick. */
public interface LoginGate {
    boolean keel$loginReady();
}
