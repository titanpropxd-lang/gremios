package com.etheria.gremios.manager;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.model.NpcRole;
import com.etheria.gremios.model.Territory;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;
import org.bukkit.persistence.PersistentDataType;

/** NPCs del territorio (aldeanos sin IA con rol). No necesita Citizens. */
public class NpcManager {
    private final GremiosPlugin plugin;
    private final NamespacedKey kRole;
    private final NamespacedKey kTerr;

    public NpcManager(GremiosPlugin plugin) {
        this.plugin = plugin;
        this.kRole = plugin.key("npc_role");
        this.kTerr = plugin.key("npc_terr");
        // migración (una vez): antes Capitán y Embajador exigían nivel 2 y 3, por eso "algunos NPC no aparecían"
        if (!plugin.getConfig().contains("npcs.auto-al-crear", true)) {
            for (NpcRole r : NpcRole.values()) plugin.getConfig().set("npcs.nivel-minimo." + r.key(), 1);
            plugin.getConfig().set("npcs.auto-al-crear", true);
            plugin.getConfig().set("npcs.mostrar-en-libres", true);
            plugin.saveConfig();
        }
    }

    public NpcRole roleOf(Entity e) {
        if (e == null) return null;
        String s = e.getPersistentDataContainer().get(kRole, PersistentDataType.STRING);
        return NpcRole.parse(s);
    }

    public Territory territoryOf(Entity e) {
        String s = e.getPersistentDataContainer().get(kTerr, PersistentDataType.STRING);
        return s == null ? null : plugin.territories.get(s);
    }

    public Location loc(Territory t, NpcRole r) {
        World w = t.bukkitWorld();
        if (w == null) return null;
        double[] p = t.npcPos.get(r.key());
        if (p != null && p.length >= 4) return new Location(w, p[0], p[1], p[2], (float) p[3], 0f);
        Location c = t.center();
        int idx = r.ordinal();
        double x = c.getX() + (idx - 2.5) * 2.0;
        double z = c.getZ() + 3.0;
        x = Math.max(t.minX + 0.5, Math.min(t.maxX + 0.5, x));
        z = Math.max(t.minZ + 0.5, Math.min(t.maxZ + 0.5, z));
        return safe(new Location(w, x, w.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1, z, 180f, 0f));
    }

    private boolean free(org.bukkit.block.Block b) {
        return b.isPassable() && !b.isLiquid();
    }

    /** Busca un sitio donde el NPC no quede dentro de un bloque ni en el vacío. */
    public Location safe(Location base) {
        World w = base.getWorld();
        base.getChunk().load();
        int bx = base.getBlockX(), bz = base.getBlockZ();
        for (int r = 0; r <= 6; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    int x = bx + dx, z = bz + dz;
                    int y = w.getHighestBlockYAt(x, z);
                    org.bukkit.block.Block floor = w.getBlockAt(x, y, z);
                    if (!floor.getType().isSolid() || floor.isLiquid()) continue;
                    if (free(w.getBlockAt(x, y + 1, z)) && free(w.getBlockAt(x, y + 2, z)))
                        return new Location(w, x + 0.5, y + 1, z + 0.5, base.getYaw(), 0f);
                }
            }
        }
        return base;
    }

    /** Nivel mínimo de territorio para que aparezca este NPC (configurable). */
    public int minLevel(NpcRole r) {
        return plugin.getConfig().getInt("npcs.nivel-minimo." + r.key(), 1);
    }

    private Villager find(Territory t, NpcRole r) {
        Location l = loc(t, r);
        if (l == null) return null;
        l.getChunk().load();
        for (Entity e : l.getWorld().getNearbyEntities(l, 8, 8, 8)) {
            if (e instanceof Villager v && roleOf(v) == r) {
                String tid = v.getPersistentDataContainer().get(kTerr, PersistentDataType.STRING);
                if (t.id.equals(tid)) return v;
            }
        }
        return null;
    }

    private void ensure(Territory t, NpcRole r) {
        Location l = loc(t, r);
        if (l == null) return;
        Villager v = find(t, r);
        if (v != null) return;
        final String tid = t.id;
        l.getChunk().load();
        Villager nv;
        try {
            nv = l.getWorld().spawn(l, Villager.class, e -> {
            e.setAI(false);
            e.setInvulnerable(true);
            e.setSilent(true);
            e.setPersistent(true);
            e.setRemoveWhenFarAway(false);
            e.setCollidable(false);
            e.setInvisible(plugin.models != null && plugin.models.enabled());
            e.setProfession(r.profession);
            e.setCustomName(r.display);
            e.setCustomNameVisible(true);
            e.setVillagerLevel(5);
            e.getPersistentDataContainer().set(kRole, PersistentDataType.STRING, r.name());
            e.getPersistentDataContainer().set(kTerr, PersistentDataType.STRING, tid);
            });
        } catch (Exception ex) {
            plugin.getLogger().warning("NPC " + r.key() + " no pudo aparecer en " + t.id + ": " + ex.getMessage());
            return;
        }
        t.npcUuid.put(r.key(), nv.getUniqueId().toString());
    }

    public void remove(Territory t, NpcRole r) {
        Villager v = find(t, r);
        while (v != null) {
            v.remove();
            v = find(t, r);
        }
        t.npcUuid.remove(r.key());
    }

    /** Hace coincidir los NPCs del territorio con el nivel de su dueño. */
    public void sync(Territory t) {
        if (t.bukkitWorld() == null) return;
        Guild g = plugin.guilds.byId(t.ownerGuildId);
        int level = g == null ? 0 : g.territoryLevel;
        boolean libre = t.ownerGuildId == null && plugin.getConfig().getBoolean("npcs.mostrar-en-libres", true);
        for (NpcRole r : NpcRole.values()) {
            if (libre || (level > 0 && minLevel(r) <= level)) ensure(t, r);
            else remove(t, r);
        }
        plugin.territories.save();
    }

    /**
     * Reparte todos los NPC por el territorio (en círculo alrededor del centro, mirando hacia él)
     * y guarda sus posiciones. Con overwrite=false respeta los que el admin ya colocó a mano.
     */
    public void autoPlace(Territory t, boolean overwrite) {
        World w = t.bukkitWorld();
        if (w == null) return;
        NpcRole[] roles = NpcRole.values();
        double cx = (t.minX + t.maxX) / 2.0 + 0.5, cz = (t.minZ + t.maxZ) / 2.0 + 0.5;
        double half = Math.min(t.maxX - t.minX, t.maxZ - t.minZ) / 2.0;
        double radius = Math.max(2.0, Math.min(7.0, half - 2.0));
        for (int i = 0; i < roles.length; i++) {
            NpcRole r = roles[i];
            if (!overwrite && t.npcPos.containsKey(r.key())) continue;
            double ang = 2 * Math.PI * i / roles.length;
            double x = cx + Math.cos(ang) * radius, z = cz + Math.sin(ang) * radius;
            x = Math.max(t.minX + 0.5, Math.min(t.maxX + 0.5, x));
            z = Math.max(t.minZ + 0.5, Math.min(t.maxZ + 0.5, z));
            float yaw = (float) Math.toDegrees(Math.atan2(-(cx - x), cz - z));
            int y = w.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1;
            Location l = safe(new Location(w, x, y, z, yaw, 0f));
            t.npcPos.put(r.key(), new double[]{l.getX(), l.getY(), l.getZ(), yaw});
        }
        plugin.territories.save();
    }

    /** NPC en puntos ALEATORIOS del territorio (sobre suelo libre, separados entre sí). */
    public void autoPlaceRandom(Territory t) {
        World w = t.bukkitWorld();
        if (w == null) return;
        java.util.Random rnd = new java.util.Random();
        double cx = (t.minX + t.maxX) / 2.0 + 0.5, cz = (t.minZ + t.maxZ) / 2.0 + 0.5;
        int margin = 3;
        double halfX = Math.max(1, (t.maxX - t.minX) / 2.0 - margin), halfZ = Math.max(1, (t.maxZ - t.minZ) / 2.0 - margin);
        double rx = Math.min(halfX, plugin.getConfig().getDouble("npcs.radio-aleatorio", 24));
        double rz = Math.min(halfZ, plugin.getConfig().getDouble("npcs.radio-aleatorio", 24));
        java.util.List<double[]> placed = new java.util.ArrayList<>();
        for (NpcRole r : NpcRole.values()) {
            Location best = null;
            for (int tries = 0; tries < 40 && best == null; tries++) {
                double x = cx + (rnd.nextDouble() * 2 - 1) * rx, z = cz + (rnd.nextDouble() * 2 - 1) * rz;
                int y = w.getHighestBlockYAt((int) Math.floor(x), (int) Math.floor(z)) + 1;
                Location l = safe(new Location(w, x, y, z, 0f, 0f));
                if (l.getBlockX() < t.minX || l.getBlockX() > t.maxX || l.getBlockZ() < t.minZ || l.getBlockZ() > t.maxZ) continue;
                boolean far = true;
                for (double[] o : placed) if (Math.hypot(o[0] - l.getX(), o[1] - l.getZ()) < 3.0) far = false;
                if (far) best = l;
            }
            if (best == null) {
                autoPlace(t, true);
                return;
            }
            placed.add(new double[]{best.getX(), best.getZ()});
            float yaw = (float) Math.toDegrees(Math.atan2(-(cx - best.getX()), cz - best.getZ()));
            t.npcPos.put(r.key(), new double[]{best.getX(), best.getY(), best.getZ(), yaw});
        }
        plugin.territories.save();
    }

    public void removeAll(Territory t) {
        if (t.bukkitWorld() == null) return;
        for (NpcRole r : NpcRole.values()) remove(t, r);
    }

    public void syncAll() {
        for (Territory t : plugin.territories.all()) {
            if (!t.resetting) sync(t);
        }
    }

    /** Línea por NPC esperado: estado para /gremioadmin npc estado. */
    public java.util.List<String> report() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (Territory t : plugin.territories.all()) {
            Guild g = plugin.guilds.byId(t.ownerGuildId);
            int level = g == null ? 0 : g.territoryLevel;
            boolean libre = t.ownerGuildId == null && plugin.getConfig().getBoolean("npcs.mostrar-en-libres", true);
            for (NpcRole r : NpcRole.values()) {
                String st;
                if (!libre && (level <= 0 || minLevel(r) > level)) st = "§8no toca (nivel " + level + " < " + minLevel(r) + ")";
                else {
                    Villager v = find(t, r);
                    st = v == null ? "§cNO EXISTE" : (v.isInvisible() && !hasModel(v) ? "§eInvisible sin modelo" : "§aOK");
                }
                out.add("§7" + t.id + " §f" + r.key() + " §7→ " + st);
            }
        }
        return out;
    }

    private boolean hasModel(Villager v) {
        for (Entity e : v.getNearbyEntities(1.5, 2, 1.5)) {
            if (e instanceof org.bukkit.entity.ItemDisplay d && v.getUniqueId().toString().equals(
                    d.getPersistentDataContainer().get(plugin.key("modelo_de"), PersistentDataType.STRING))) return true;
        }
        return false;
    }

    /** Borra todos los NPC y los vuelve a crear en sitios seguros. */
    public void repairAll() {
        for (Territory t : plugin.territories.all()) {
            if (t.bukkitWorld() == null || t.resetting) continue;
            removeAll(t);
        }
        syncAll();
        if (plugin.models != null) plugin.models.tick();
    }

    public int countLoaded() {
        int n = 0;
        for (World w : Bukkit.getWorlds()) for (Villager v : w.getEntitiesByClass(Villager.class)) if (roleOf(v) != null) n++;
        return n;
    }
}
