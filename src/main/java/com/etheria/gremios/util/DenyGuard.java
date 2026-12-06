package com.etheria.gremios.util;

import org.bukkit.Location;
import org.bukkit.block.Block;

import java.util.HashMap;
import java.util.Map;

/**
 * Recuerda unos instantes qué bloques se intentaron romper SIN permiso. Si algún otro plugin
 * suelta loot de ese bloque aunque el evento esté cancelado, se borra ese loot (anti-duplicación).
 */
public final class DenyGuard {
    private static final Map<String, Long> M = new HashMap<>();
    private static final long WINDOW_MS = 1500;

    private DenyGuard() {
    }

    private static String key(String w, int x, int y, int z) {
        return w + ":" + x + ":" + y + ":" + z;
    }

    public static synchronized void mark(Block b) {
        long now = System.currentTimeMillis();
        if (M.size() > 200) M.values().removeIf(t -> t < now);
        M.put(key(b.getWorld().getName(), b.getX(), b.getY(), b.getZ()), now + WINDOW_MS);
    }

    /** ¿Hay un bloque denegado hace poco en el bloque de este punto o en sus vecinos? */
    public static synchronized boolean recent(Location l) {
        if (l == null || l.getWorld() == null || M.isEmpty()) return false;
        long now = System.currentTimeMillis();
        String w = l.getWorld().getName();
        int bx = l.getBlockX(), by = l.getBlockY(), bz = l.getBlockZ();
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++) {
                    Long t = M.get(key(w, bx + dx, by + dy, bz + dz));
                    if (t != null && t >= now) return true;
                }
        return false;
    }
}
