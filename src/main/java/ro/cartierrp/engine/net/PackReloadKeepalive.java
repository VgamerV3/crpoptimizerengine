package ro.cartierrp.engine.net;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;

/**
 * Clean-room dedicated Netty keepalive coordinator.
 *
 * <p>Prevents {@code [Matrix] no response to a ping for 60 seconds} kicks during heavy resource
 * pack reloads or shader compilation by answering server KeepAlive packets immediately on the
 * Netty I/O thread and flushing the channel from a dedicated lightweight daemon thread.
 */
public final class PackReloadKeepalive {
    private static final AtomicBoolean RELOAD_ACTIVE = new AtomicBoolean(false);
    private static final AtomicLong LAST_KEEPALIVE_SENT_MS = new AtomicLong(0L);
    private static final Set<Connection> ACTIVE_CONNECTIONS = ConcurrentHashMap.newKeySet();
    private static volatile Thread keepaliveThread;
    private static volatile long intervalMs = 1500L;

    private PackReloadKeepalive() {}

    public static void start(long flushIntervalMs) {
        intervalMs = Math.max(250L, Math.min(10_000L, flushIntervalMs));
        if (keepaliveThread != null && keepaliveThread.isAlive()) {
            return;
        }
        Thread t = new Thread(PackReloadKeepalive::runLoop, "crpoptimizerengine-keepalive");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY + 1);
        keepaliveThread = t;
        t.start();
    }

    public static void setReloadActive(boolean active) {
        RELOAD_ACTIVE.set(active);
    }

    public static boolean isReloadActive() {
        return RELOAD_ACTIVE.get();
    }

    public static void trackConnection(Connection connection) {
        if (connection != null) {
            ACTIVE_CONNECTIONS.add(connection);
        }
    }

    public static void untrackConnection(Connection connection) {
        if (connection != null) {
            ACTIVE_CONNECTIONS.remove(connection);
        }
    }

    /**
     * Responds immediately to {@code ClientboundKeepAlivePacket} when a resource pack reload is active,
     * bypassing {@code deferredPackets} queue starvation on the render thread.
     */
    public static boolean handleKeepAliveImmediate(Connection connection, long keepAliveId) {
        if (connection == null) {
            return false;
        }
        trackConnection(connection);
        if (!RELOAD_ACTIVE.get() || !connection.isConnected()) {
            return false;
        }
        connection.send(new ServerboundKeepAlivePacket(keepAliveId));
        connection.flushChannel();
        LAST_KEEPALIVE_SENT_MS.set(System.currentTimeMillis());
        return true;
    }

    public static long lastKeepaliveSentMs() {
        return LAST_KEEPALIVE_SENT_MS.get();
    }

    private static void runLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(intervalMs);
                if (!RELOAD_ACTIVE.get()) {
                    continue;
                }
                for (Connection conn : ACTIVE_CONNECTIONS) {
                    if (!conn.isConnected()) {
                        ACTIVE_CONNECTIONS.remove(conn);
                    } else {
                        conn.flushChannel();
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Throwable ignored) {
            }
        }
    }
}
