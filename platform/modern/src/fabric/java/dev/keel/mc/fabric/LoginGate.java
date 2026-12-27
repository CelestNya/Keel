package dev.keel.mc.fabric;

/** Shared by Fabric API's early login phase and Minecraft's verification tick. */
public interface LoginGate {
    boolean keel$loginReady();
}
