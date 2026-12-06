package com.etheria.gremios.manager;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.model.Rank;
import com.etheria.gremios.model.Territory;
import com.etheria.gremios.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Banderas de dominio. Las coloca un admin; un gremio la COMPRA y su territorio se extiende en un círculo
 * alrededor. Hay que mantenerla (monedas del banco + recursos) cada cierto tiempo o vuelve a ser neutral.
 * Otro gremio puede reconquistarla manteniéndose dentro del círculo sin que el dueño lo impida.
 */
public class FlagManager implements Listener {
    public static final class Flag {
        public final String id;
        public String name;
        public String world;
        public double x, y, z;
        public int radius = 48;
        public long price = 500;
        public int captureSeconds = 180;
        public int upkeepHours = 24;
        public long upkeepCoins = 100;
        public final List<ItemStack> upkeepItems = new ArrayList<>();
        /** id del gremio dueño (null = neutral). */
        public String owner;
        public long ownedSince;
        public long dueAt;
        public long protectedUntil;
        public UUID standUuid;

        // transitorio
        public String capturer;
        public int progress;
        public BossBar bar;

        public Flag(String id, String name) {
            this.id = id;
            this.name = name;
        }

        public boolean inside(Location l) {
            if (l == null || l.getWorld() == null || !l.getWorld().getName().equals(world)) return false;
            return inside(l.getX(), l.getZ());
        }

        public boolean inside(double px, double pz) {
            double dx = px - x, dz = pz - z;
            return dx * dx + dz * dz <= (double) radius * radius;
        }

        public double area() {
            return Math.PI * radius * (double) radius;
        }
    }

    private final GremiosPlugin plugin;
    private final File file;
    private final Map<String, Flag> flags = new LinkedHashMap<>();
    private final NamespacedKey kStand;

    public FlagManager(GremiosPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "dominio.yml");
        this.kStand = plugin.key("flag_stand");
        load();
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("banderas.activo", true);
    }

    public java.util.Collection<Flag> all() {
        return flags.values();
    }

    public Flag get(String id) {
        return id == null ? null : flags.get(id.toLowerCase(Locale.ROOT));
    }

    public Guild ownerOf(Flag f) {
        return f.owner == null ? null : plugin.guilds.byId(f.owner);
    }

    public List<Flag> ownedBy(Guild g) {
        List<Flag> l = new ArrayList<>();
        for (Flag f : flags.values()) if (g != null && g.id.equals(f.owner)) l.add(f);
        return l;
    }

    /** Bandera dueña de un punto (solo banderas con dueño). */
    public Flag ownedAt(Location l) {
        for (Flag f : flags.values()) if (f.owner != null && f.inside(l)) return f;
        return null;
    }

    /** Cualquier bandera (con o sin dueño) que cubre un punto. */
    public Flag anyAt(Location l) {
        for (Flag f : flags.values()) if (f.inside(l)) return f;
        return null;
    }

    // ------------------------------------------------------------------ administración

    public String create(String id, String name, Location l) {
        String key = id.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z0-9_\\-]{1,24}")) return "Id no válido (letras, números, _ y -; máx. 24).";
        if (flags.containsKey(key)) return "Ya existe una bandera con ese id.";
        Flag f = new Flag(key, name == null || name.isBlank() ? id : name);
        f.world = l.getWorld().getName();
        f.x = l.getBlockX() + 0.5;
        f.y = l.getBlockY();
        f.z = l.getBlockZ() + 0.5;
        f.radius = Math.max(8, plugin.getConfig().getInt("banderas.radio", 48));
        f.price = Math.max(0, plugin.getConfig().getLong("banderas.precio", 500));
        f.captureSeconds = Math.max(10, plugin.getConfig().getInt("banderas.captura-segundos", 180));
        f.upkeepHours = Math.max(1, plugin.getConfig().getInt("banderas.mantenimiento-horas", 24));
        f.upkeepCoins = Math.max(0, plugin.getConfig().getLong("banderas.mantenimiento-monedas", 100));
        for (String s : plugin.getConfig().getStringList("banderas.mantenimiento-items")) {
            String[] p = s.split(":");
            Material m = Material.matchMaterial(p[0].trim());
            int n = 16;
            try {
                if (p.length > 1) n = Integer.parseInt(p[1].trim());
            } catch (NumberFormatException ignored) {
            }
            if (m != null && n > 0) f.upkeepItems.add(new ItemStack(m, Math.min(n, 64 * 9)));
        }
        flags.put(key, f);
        syncStand(f);
        save();
        return null;
    }

    public void delete(Flag f) {
        removeStand(f);
        if (f.bar != null) f.bar.removeAll();
        flags.remove(f.id);
        save();
    }

    public String setField(Flag f, String field, String value) {
        try {
            switch (field.toLowerCase(Locale.ROOT)) {
                case "nombre" -> f.name = value;
                case "radio" -> f.radius = Math.max(8, Math.min(512, Integer.parseInt(value)));
                case "precio" -> f.price = Math.max(0, Long.parseLong(value));
                case "captura" -> f.captureSeconds = Math.max(10, Math.min(86400, Integer.parseInt(value)));
                case "horas" -> f.upkeepHours = Math.max(1, Math.min(720, Integer.parseInt(value)));
                case "monedas" -> f.upkeepCoins = Math.max(0, Long.parseLong(value));
                default -> {
                    return "Campos: nombre, radio, precio, captura, horas, monedas.";
                }
            }
        } catch (NumberFormatException e) {
            return "Número no válido.";
        }
        syncStand(f);
        save();
        return null;
    }

    public void setNeutral(Flag f) {
        f.owner = null;
        f.ownedSince = 0;
        f.dueAt = 0;
        f.capturer = null;
        f.progress = 0;
        syncStand(f);
        save();
    }

    public void onGuildGone(Guild g) {
        boolean ch = false;
        for (Flag f : flags.values()) {
            if (g.id.equals(f.owner)) {
                f.owner = null;
                f.ownedSince = 0;
                f.dueAt = 0;
                syncStand(f);
                ch = true;
            }
        }
        if (ch) save();
    }

    // ------------------------------------------------------------------ compra y mantenimiento

    private boolean canManage(Guild g, Player p) {
        Rank r = g.rankOf(p.getUniqueId());
        return r != null && r.atLeast(Rank.MARISCAL);
    }

    private static double distToRect(Territory t, double px, double pz) {
        double dx = Math.max(Math.max(t.minX - px, 0), px - t.maxX);
        double dz = Math.max(Math.max(t.minZ - pz, 0), pz - t.maxZ);
        return Math.sqrt(dx * dx + dz * dz);
    }

    /** ¿La bandera toca (o casi) el territorio del gremio o una bandera suya? */
    public boolean contiguous(Guild g, Flag f) {
        if (!plugin.getConfig().getBoolean("banderas.contiguidad", true)) return true;
        double gap = plugin.getConfig().getDouble("banderas.separacion-maxima", 16);
        Territory t = g.territoryId == null ? null : plugin.territories.get(g.territoryId);
        if (t != null && t.world != null && t.world.equals(f.world) && distToRect(t, f.x, f.z) <= f.radius + gap) return true;
        for (Flag o : ownedBy(g)) {
            if (o == f || !o.world.equals(f.world)) continue;
            if (Math.hypot(o.x - f.x, o.z - f.z) <= o.radius + f.radius + gap) return true;
        }
        return false;
    }

    public int maxPerGuild() {
        return plugin.getConfig().getInt("banderas.maximo-por-gremio", 10);
    }

    public String buy(Player p, Flag f) {
        if (!enabled()) return "Las banderas están desactivadas.";
        Guild g = plugin.guilds.of(p);
        if (g == null) return "Necesitas un gremio.";
        if (!canManage(g, p)) return "Solo Mariscal o Líder pueden comprar banderas.";
        if (f.owner != null) return f.owner.equals(g.id) ? "Ya es de tu gremio." : "Tiene dueño: para quitársela tienes que reconquistarla (mantente dentro de su círculo).";
        if (!g.hasTerritory()) return "Tu gremio necesita un territorio base antes de expandirse.";
        if (ownedBy(g).size() >= maxPerGuild()) return "Tu gremio ya tiene el máximo de banderas (" + maxPerGuild() + ").";
        if (!contiguous(g, f)) return "Tiene que tocar tu territorio o una bandera tuya.";
        if (g.bank < f.price) return "El banco del gremio no llega: faltan " + Msg.num(f.price - g.bank) + ".";
        if (!plugin.guilds.withdraw(g, p, f.price)) return "No se pudo pagar.";
        take(f, g, "compra");
        Bukkit.broadcastMessage(Msg.PREFIX + "§6⚑ " + g.name + " §7ha comprado la bandera §e" + f.name + "§7.");
        return null;
    }

    private void take(Flag f, Guild g, String how) {
        f.owner = g.id;
        f.ownedSince = System.currentTimeMillis();
        f.dueAt = f.ownedSince + f.upkeepHours * 3_600_000L;
        f.protectedUntil = f.ownedSince + plugin.getConfig().getLong("banderas.proteccion-tras-captura-segundos", 600) * 1000L;
        f.capturer = null;
        f.progress = 0;
        syncStand(f);
        save();
        plugin.audit.log(g, "sistema", "BANDERA_" + how.toUpperCase(Locale.ROOT), f.id);
        if (plugin.towns != null) plugin.towns.onFlagTaken(f, g);
    }

    /** Admin: entrega la bandera a un gremio sin pagar. */
    public void give(Flag f, Guild g) {
        take(f, g, "admin");
    }

    public long graceMs() {
        return plugin.getConfig().getLong("banderas.gracia-horas", 6) * 3_600_000L;
    }

    public String statusOf(Flag f) {
        if (f.owner == null) return "§aNeutral";
        long now = System.currentTimeMillis();
        if (now <= f.dueAt) return "§aAl día §7(" + Msg.dur(f.dueAt - now) + ")";
        return "§cEN MORA §7(se pierde en " + Msg.dur(Math.max(0, f.dueAt + graceMs() - now)) + ")";
    }

    private static int count(Player p, Material m) {
        int n = 0;
        for (ItemStack it : p.getInventory().getContents()) if (it != null && it.getType() == m) n += it.getAmount();
        return n;
    }

    private static void remove(Player p, Material m, int amount) {
        int left = amount;
        ItemStack[] c = p.getInventory().getContents();
        for (int i = 0; i < c.length && left > 0; i++) {
            ItemStack it = c[i];
            if (it == null || it.getType() != m) continue;
            int t = Math.min(left, it.getAmount());
            left -= t;
            if (it.getAmount() == t) p.getInventory().setItem(i, null);
            else it.setAmount(it.getAmount() - t);
        }
    }

    public String pay(Player p, Flag f) {
        Guild g = plugin.guilds.of(p);
        if (g == null || !g.id.equals(f.owner)) return "Esta bandera no es de tu gremio.";
        Rank r = g.rankOf(p.getUniqueId());
        if (r == null || !r.atLeast(Rank.OFICIAL)) return "Necesitas ser Oficial o superior.";
        long period = f.upkeepHours * 3_600_000L;
        long now = System.currentTimeMillis();
        if (f.dueAt - now > period) return "Ya está pagada por adelantado.";
        if (g.bank < f.upkeepCoins) return "El banco del gremio no llega: faltan " + Msg.num(f.upkeepCoins - g.bank) + ".";
        for (ItemStack it : f.upkeepItems) {
            if (count(p, it.getType()) < it.getAmount())
                return "Te faltan recursos: " + it.getAmount() + "× " + it.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ') + ".";
        }
        if (f.upkeepCoins > 0 && !plugin.guilds.withdraw(g, p, f.upkeepCoins)) return "No se pudo cobrar del banco.";
        for (ItemStack it : f.upkeepItems) remove(p, it.getType(), it.getAmount());
        f.dueAt = Math.max(f.dueAt, now) + period;
        syncStand(f);
        save();
        plugin.guilds.broadcast(g, "§6⚑ §7" + p.getName() + " ha pagado el mantenimiento de §e" + f.name + "§7.");
        return null;
    }

    public String upkeepText(Flag f) {
        StringBuilder b = new StringBuilder();
        if (f.upkeepCoins > 0) b.append("§e").append(Msg.num(f.upkeepCoins)).append(" monedas §7(banco)");
        for (ItemStack it : f.upkeepItems) {
            if (b.length() > 0) b.append("§7, ");
            b.append("§f").append(it.getAmount()).append("× ").append(it.getType().name().toLowerCase(Locale.ROOT).replace('_', ' '));
        }
        return b.length() == 0 ? "§7nada" : b.toString();
    }

    public String addUpkeepItem(Flag f, ItemStack hand) {
        if (hand == null || hand.getType().isAir()) return "Sostén el recurso en la mano.";
        f.upkeepItems.removeIf(i -> i.getType() == hand.getType());
        f.upkeepItems.add(new ItemStack(hand.getType(), Math.max(1, hand.getAmount())));
        save();
        return null;
    }

    public void clearUpkeepItems(Flag f) {
        f.upkeepItems.clear();
        save();
    }

    // ------------------------------------------------------------------ dominio (ranking)

    public static final class Domain implements Comparable<Domain> {
        public final Guild guild;
        public double base, banderas;
        public int count;

        Domain(Guild g) {
            this.guild = g;
        }

        public double total() {
            return base + banderas;
        }

        @Override
        public int compareTo(Domain o) {
            return Double.compare(o.total(), total());
        }
    }

    public List<Domain> ranking() {
        Map<String, Domain> m = new HashMap<>();
        for (Guild g : plugin.guilds.all()) {
            Domain d = new Domain(g);
            Territory t = g.territoryId == null ? null : plugin.territories.get(g.territoryId);
            if (t != null) d.base = (double) (t.maxX - t.minX + 1) * (t.maxZ - t.minZ + 1);
            m.put(g.id, d);
        }
        for (Flag f : flags.values()) {
            Domain d = f.owner == null ? null : m.get(f.owner);
            if (d == null) continue;
            d.banderas += f.area();
            d.count++;
        }
        List<Domain> l = new ArrayList<>();
        for (Domain d : m.values()) if (d.total() > 0) l.add(d);
        java.util.Collections.sort(l);
        return l;
    }

    public double totalArea(Guild g) {
        for (Domain d : ranking()) if (d.guild == g) return d.total();
        return 0;
    }

    // ------------------------------------------------------------------ holograma

    private void removeStand(Flag f) {
        if (f.standUuid == null) return;
        Entity e = Bukkit.getEntity(f.standUuid);
        if (e != null) e.remove();
        f.standUuid = null;
    }

    private String title(Flag f) {
        Guild g = ownerOf(f);
        String col = f.owner == null ? "§7" : "§6";
        return "§6⚑ §e" + f.name + " §8| " + (g == null ? "§aNeutral §7(se compra)" : col + g.name);
    }

    public void syncStand(Flag f) {
        World w = Bukkit.getWorld(f.world);
        if (w == null) return;
        if (!w.isChunkLoaded((int) Math.floor(f.x) >> 4, (int) Math.floor(f.z) >> 4)) return;
        Entity e = f.standUuid == null ? null : Bukkit.getEntity(f.standUuid);
        ArmorStand as;
        if (e instanceof ArmorStand ex && !e.isDead()) as = ex;
        else {
            as = w.spawn(new Location(w, f.x, f.y + 1.0, f.z), ArmorStand.class);
            as.setVisible(false);
            as.setGravity(false);
            as.setMarker(false);
            as.setInvulnerable(true);
            as.setCustomNameVisible(true);
            as.setPersistent(true);
            as.getPersistentDataContainer().set(kStand, PersistentDataType.STRING, f.id);
            f.standUuid = as.getUniqueId();
        }
        as.setCustomName(title(f));
    }

    public Flag flagOfStand(Entity e) {
        if (!(e instanceof ArmorStand)) return null;
        String id = e.getPersistentDataContainer().get(kStand, PersistentDataType.STRING);
        return id == null ? null : flags.get(id);
    }

    @EventHandler
    public void onStandClick(PlayerInteractAtEntityEvent e) {
        Flag f = flagOfStand(e.getRightClicked());
        if (f == null) return;
        e.setCancelled(true);
        plugin.flagGui.open(e.getPlayer(), f);
    }

    public void syncAll() {
        for (Flag f : flags.values()) syncStand(f);
    }

    // ------------------------------------------------------------------ protección

    /** Gremio con el que juega el jugador: el suyo, o el gremio señor de su pueblo vasallo. */
    private Guild effGuild(Player p) {
        Guild g = plugin.guilds.of(p);
        if (g != null) return g;
        TownManager.Town t = plugin.towns.of(p.getUniqueId());
        return t == null ? null : plugin.towns.lordOf(t);
    }

    private boolean mayBuild(Player p, Location l) {
        if (!enabled() || !plugin.getConfig().getBoolean("banderas.proteger-construccion", true)) return true;
        if (p.hasPermission("gremios.admin") && p.getGameMode() == GameMode.CREATIVE) return true;
        Flag f = ownedAt(l);
        if (f == null) return true;
        Guild g = effGuild(p);
        if (g == null) return false;
        if (g.id.equals(f.owner)) return true;
        Guild o = ownerOf(f);
        return o != null && plugin.guilds.isAllied(g, o);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            e.setDropItems(false);
            e.setExpToDrop(0);
            com.etheria.gremios.util.DenyGuard.mark(e.getBlock());
            Msg.actionbar(e.getPlayer(), "§cTerritorio de " + ownerName(e.getBlock().getLocation()) + "§c: no puedes construir aquí.");
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (!mayBuild(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            Msg.actionbar(e.getPlayer(), "§cTerritorio de " + ownerName(e.getBlock().getLocation()) + "§c: no puedes construir aquí.");
        }
    }

    private String ownerName(Location l) {
        Flag f = ownedAt(l);
        Guild g = f == null ? null : ownerOf(f);
        return g == null ? "?" : g.name;
    }

    // ------------------------------------------------------------------ tick (cada segundo)

    public void tick() {
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        boolean dirty = false;
        for (Flag f : new ArrayList<>(flags.values())) {
            // pérdida por falta de mantenimiento
            if (f.owner != null && now > f.dueAt + graceMs()) {
                Guild g = ownerOf(f);
                if (g != null) plugin.guilds.broadcast(g, "§c⚑ Habéis perdido §f" + f.name + "§c por no pagar el mantenimiento: vuelve a ser neutral.");
                Bukkit.broadcastMessage(Msg.PREFIX + "§7La bandera §e" + f.name + " §7ha vuelto a ser §aneutral§7.");
                setNeutral(f);
                continue;
            }
            // aviso de mora (una vez cada ciclo de 30 min aprox.)
            if (f.owner != null && now > f.dueAt && (now / 1000) % 1800 == 0) {
                Guild g = ownerOf(f);
                if (g != null) plugin.guilds.broadcast(g, "§e⚑ §f" + f.name + " §etiene el mantenimiento vencido: paga en el menú de la bandera (" + Msg.dur(f.dueAt + graceMs() - now) + ").");
            }
            if (!f.world.isEmpty() && Bukkit.getWorld(f.world) != null && (now / 1000) % 15 == 0) syncStand(f);
            if (f.owner == null) {
                if (f.bar != null) {
                    f.bar.removeAll();
                    f.bar = null;
                }
                continue;
            }
            // presencia dentro del círculo
            Map<String, List<Player>> inside = new HashMap<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
                if (p.isDead() || !f.inside(p.getLocation())) continue;
                Guild pg = effGuild(p);
                if (pg == null) continue;
                String key = pg.id;
                // los aliados del dueño cuentan como defensores
                Guild og = ownerOf(f);
                if (og != null && !key.equals(og.id) && plugin.guilds.isAllied(pg, og)) key = og.id;
                inside.computeIfAbsent(key, k -> new ArrayList<>()).add(p);
            }
            boolean ownerHere = inside.containsKey(f.owner);
            String attacker = null;
            for (String k : inside.keySet()) if (!k.equals(f.owner)) attacker = attacker == null ? k : "*";
            if (attacker == null) {
                if (f.progress > 0) f.progress = Math.max(0, f.progress - (ownerHere ? 3 : 1));
                if (f.progress == 0) f.capturer = null;
            } else if (attacker.equals("*") || ownerHere) {
                // disputa o defensa activa: el progreso baja
                if (f.progress > 0) f.progress = Math.max(0, f.progress - 3);
                if (f.progress == 0) f.capturer = null;
            } else if (now < f.protectedUntil) {
                for (Player p : inside.get(attacker)) Msg.actionbar(p, "§7La bandera está protegida " + Msg.dur(f.protectedUntil - now) + ".");
            } else {
                if (f.capturer == null || !f.capturer.equals(attacker)) {
                    f.capturer = attacker;
                    f.progress = 0;
                }
                f.progress++;
                Guild ag = plugin.guilds.byId(attacker);
                String an = ag == null ? "?" : ag.name;
                for (Player p : inside.get(attacker))
                    Msg.actionbar(p, "§6Reconquistando §f" + f.name + "§7: §e" + f.progress + "§7/§e" + f.captureSeconds + "s");
                if (f.progress == 1) {
                    Guild og = ownerOf(f);
                    if (og != null) plugin.guilds.broadcast(og, "§c⚔ ¡" + an + " está atacando la bandera §f" + f.name + "§c!");
                }
                if (f.progress >= f.captureSeconds && ag != null) {
                    Guild old = ownerOf(f);
                    take(f, ag, "reconquista");
                    Bukkit.broadcastMessage(Msg.PREFIX + "§6⚑ " + ag.name + " §7ha reconquistado §e" + f.name + (old != null ? " §7(antes de " + old.name + ")" : "") + "§7.");
                    for (Player p : inside.get(attacker)) p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
                    if (old != null) plugin.guilds.broadcast(old, "§c¡Habéis perdido la bandera §f" + f.name + "§c!");
                    dirty = true;
                }
            }
            // barra de progreso solo para los que están dentro
            if (f.progress > 0 && f.capturer != null) {
                if (f.bar == null) f.bar = Bukkit.createBossBar("", BarColor.YELLOW, BarStyle.SEGMENTED_10);
                Guild cg = plugin.guilds.byId(f.capturer);
                f.bar.setTitle("§6⚑ " + f.name + " §8| §eReconquista: " + (cg == null ? "?" : cg.name));
                f.bar.setProgress(Math.max(0, Math.min(1, f.progress / (double) f.captureSeconds)));
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (f.inside(p.getLocation())) f.bar.addPlayer(p);
                    else f.bar.removePlayer(p);
                }
            } else if (f.bar != null) {
                f.bar.removeAll();
                f.bar = null;
            }
        }
        if (dirty) save();
    }

    public void shutdown() {
        for (Flag f : flags.values()) if (f.bar != null) f.bar.removeAll();
    }

    // ------------------------------------------------------------------ persistencia

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        ConfigurationSection root = y.createSection("banderas");
        for (Flag f : flags.values()) {
            ConfigurationSection s = root.createSection(f.id);
            s.set("nombre", f.name);
            s.set("mundo", f.world);
            s.set("pos", List.of(f.x, f.y, f.z));
            s.set("radio", f.radius);
            s.set("precio", f.price);
            s.set("captura", f.captureSeconds);
            s.set("horas", f.upkeepHours);
            s.set("monedas", f.upkeepCoins);
            s.set("items", f.upkeepItems);
            s.set("dueno", f.owner);
            s.set("desde", f.ownedSince);
            s.set("vence", f.dueAt);
            s.set("proteccion", f.protectedUntil);
            s.set("stand", f.standUuid == null ? null : f.standUuid.toString());
        }
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar dominio.yml: " + e.getMessage());
        }
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = y.getConfigurationSection("banderas");
        if (root == null) return;
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;
            Flag f = new Flag(id, s.getString("nombre", id));
            f.world = s.getString("mundo", "world");
            List<Double> p = s.getDoubleList("pos");
            if (p.size() >= 3) {
                f.x = p.get(0);
                f.y = p.get(1);
                f.z = p.get(2);
            }
            f.radius = s.getInt("radio", 48);
            f.price = s.getLong("precio", 500);
            f.captureSeconds = s.getInt("captura", 180);
            f.upkeepHours = s.getInt("horas", 24);
            f.upkeepCoins = s.getLong("monedas", 100);
            List<?> items = s.getList("items");
            if (items != null) for (Object o : items) if (o instanceof ItemStack it) f.upkeepItems.add(it);
            f.owner = s.getString("dueno");
            f.ownedSince = s.getLong("desde");
            f.dueAt = s.getLong("vence");
            f.protectedUntil = s.getLong("proteccion");
            String st = s.getString("stand");
            if (st != null) {
                try {
                    f.standUuid = UUID.fromString(st);
                } catch (IllegalArgumentException ignored) {
                }
            }
            flags.put(id, f);
        }
    }
}
