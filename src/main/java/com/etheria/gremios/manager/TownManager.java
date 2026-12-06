package com.etheria.gremios.manager;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.model.Rank;
import com.etheria.gremios.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Pueblitos: refugios para jugadores sin gremio. Se fundan colocando una "Campana de refugio".
 * Un gremio puede PROPONERLES vasallaje (protección a cambio de tributo). Un pueblo vasallo solo puede ser atacado
 * con guerra declarada (su señor si está en mora, o un admin); el pueblo puede rebelarse contra su señor y los
 * pueblos pueden guerrear entre sí. Las guerras se ganan capturando la campana o por puntos de bajas.
 */
public class TownManager implements Listener {
    public static final class Town {
        public final String id;
        public String name;
        public UUID leader;
        public final Map<UUID, String> members = new LinkedHashMap<>();
        public String world;
        public int bx, by, bz;
        public long treasury;
        public long createdAt = System.currentTimeMillis();
        /** id del gremio señor (null = independiente). */
        public String lord;
        public long vassalSince;
        public long nextTribute;
        public int missed;
        public UUID standUuid;
        /** Mantenimiento: cuándo vence el próximo pago, fallos seguidos y recursos aportados. */
        public long upkeepDue;
        public int upkeepMissed;
        public final Map<String, Integer> stock = new LinkedHashMap<>();

        public Town(String id, String name) {
            this.id = id;
            this.name = name;
        }

        public boolean has(UUID u) {
            return members.containsKey(u);
        }

        public boolean inside(Location l, int radius) {
            if (l == null || l.getWorld() == null || !l.getWorld().getName().equals(world)) return false;
            double dx = l.getX() - (bx + 0.5), dz = l.getZ() - (bz + 0.5);
            return dx * dx + dz * dz <= (double) radius * radius;
        }
    }

    public static final class War {
        public String a, b; // "G:id" o "T:id"; a = quien declaró
        public long start, end;
        public int scoreA, scoreB;
        public boolean admin;
        // transitorio
        public int progress;

        public boolean has(String f) {
            return a.equals(f) || b.equals(f);
        }

        public String other(String f) {
            return a.equals(f) ? b : a;
        }
    }

    public static final class Proposal {
        public final String guildId, townId;
        public final long expires;

        Proposal(String g, String t, long e) {
            guildId = g;
            townId = t;
            expires = e;
        }
    }

    private final GremiosPlugin plugin;
    private final File file;
    private final Map<String, Town> towns = new LinkedHashMap<>();
    private final List<War> wars = new ArrayList<>();
    private final Map<String, Long> truces = new HashMap<>();
    private final List<Proposal> proposals = new ArrayList<>();
    private final Map<UUID, String[]> invites = new HashMap<>(); // jugador -> {townId, expira}
    private final NamespacedKey kBell, kStand;

    public TownManager(GremiosPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "pueblos.yml");
        this.kBell = plugin.key("town_bell");
        this.kStand = plugin.key("town_stand");
        load();
    }

    // ------------------------------------------------------------------ utilidades

    public boolean enabled() {
        return plugin.getConfig().getBoolean("pueblos.activo", true);
    }

    public int radius() {
        return Math.max(8, plugin.getConfig().getInt("pueblos.radio", 24));
    }

    public java.util.Collection<Town> all() {
        return towns.values();
    }

    public Town get(String id) {
        return id == null ? null : towns.get(id.toLowerCase(Locale.ROOT));
    }

    public Town byName(String n) {
        if (n == null) return null;
        Town t = get(n);
        if (t != null) return t;
        for (Town x : towns.values()) if (x.name.equalsIgnoreCase(n)) return x;
        return null;
    }

    public Town of(UUID u) {
        for (Town t : towns.values()) if (t.has(u)) return t;
        return null;
    }

    public Town at(Location l) {
        for (Town t : towns.values()) if (t.inside(l, radius())) return t;
        return null;
    }

    public Guild lordOf(Town t) {
        return t.lord == null ? null : plugin.guilds.byId(t.lord);
    }

    public List<Town> vassalsOf(Guild g) {
        List<Town> l = new ArrayList<>();
        for (Town t : towns.values()) if (g.id.equals(t.lord)) l.add(t);
        return l;
    }

    public String faction(Player p) {
        Guild g = plugin.guilds.of(p);
        if (g != null) return "G:" + g.id;
        Town t = of(p.getUniqueId());
        return t == null ? null : "T:" + t.id;
    }

    public String factionName(String f) {
        if (f == null) return "?";
        if (f.startsWith("G:")) {
            Guild g = plugin.guilds.byId(f.substring(2));
            return g == null ? "Gremio desaparecido" : g.name;
        }
        Town t = towns.get(f.substring(2));
        return t == null ? "Pueblo desaparecido" : t.name;
    }

    private boolean factionExists(String f) {
        return f.startsWith("G:") ? plugin.guilds.byId(f.substring(2)) != null : towns.containsKey(f.substring(2));
    }

    private void tellTown(Town t, String msg) {
        for (UUID u : t.members.keySet()) {
            Player p = Bukkit.getPlayer(u);
            if (p != null) Msg.raw(p, Msg.PREFIX + msg);
        }
    }

    private void tellFaction(String f, String msg) {
        if (f.startsWith("G:")) {
            Guild g = plugin.guilds.byId(f.substring(2));
            if (g != null) plugin.guilds.broadcast(g, msg);
        } else {
            Town t = towns.get(f.substring(2));
            if (t != null) tellTown(t, msg);
        }
    }

    private static String slug(String s) {
        String r = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        return r.isEmpty() ? "pueblo" : (r.length() > 20 ? r.substring(0, 20) : r);
    }

    // ------------------------------------------------------------------ campana de refugio

    public ItemStack bellItem() {
        ItemStack it = new ItemStack(Material.BELL);
        ItemMeta m = it.getItemMeta();
        m.setDisplayName("§6🔔 Campana de refugio");
        m.setLore(List.of("§7Colócala para fundar un pueblo.", "§7Solo para jugadores sin gremio.", "§8Después, un gremio podrá proponerte vasallaje."));
        m.getPersistentDataContainer().set(kBell, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(m);
        return it;
    }

    private boolean isBellItem(ItemStack it) {
        return it != null && it.getType() == Material.BELL && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(kBell, PersistentDataType.BYTE);
    }

    /** Entrega la campana (con coste opcional en monedas). */
    public String giveBell(Player p) {
        if (!enabled()) return "Los pueblos están desactivados.";
        if (plugin.guilds.of(p) != null) return "Los pueblos son para jugadores sin gremio.";
        if (of(p.getUniqueId()) != null) return "Ya perteneces a un pueblo.";
        for (ItemStack it : p.getInventory().getContents()) if (isBellItem(it)) return "Ya tienes una campana de refugio.";
        long cost = plugin.getConfig().getLong("pueblos.coste-campana", 0);
        if (cost > 0 && !plugin.currency.take(p, cost)) return "Cuesta " + Msg.num(cost) + " " + plugin.currency.name() + ".";
        p.getInventory().addItem(bellItem());
        return null;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Player p = e.getPlayer();
        if (isBellItem(e.getItemInHand())) {
            String err = canFound(p, e.getBlock().getLocation());
            if (err != null) {
                e.setCancelled(true);
                Msg.to(p, "§c" + err);
                return;
            }
            Location l = e.getBlock().getLocation();
            String id = slug(p.getName() + "_refugio");
            String base = id;
            int k = 2;
            while (towns.containsKey(id)) id = base + "_" + k++;
            Town t = new Town(id, "Refugio de " + p.getName());
            t.leader = p.getUniqueId();
            t.members.put(p.getUniqueId(), p.getName());
            t.world = l.getWorld().getName();
            t.bx = l.getBlockX();
            t.by = l.getBlockY();
            t.bz = l.getBlockZ();
            t.upkeepDue = System.currentTimeMillis() + upkeepInterval();
            towns.put(id, t);
            syncStand(t);
            save();
            Bukkit.broadcastMessage(Msg.PREFIX + "§6🔔 " + p.getName() + " ha fundado un pueblo: §e" + t.name + "§7.");
            Msg.to(p, "§aPueblo fundado. Cámbiale el nombre con §f/pueblo nombre <texto>§a. Clic derecho en la campana para gestionarlo.");
            return;
        }
        if (!mayBuild(p, e.getBlock().getLocation())) {
            e.setCancelled(true);
            Msg.actionbar(p, "§cTerreno de un pueblo: no puedes construir aquí.");
        }
    }

    private String canFound(Player p, Location l) {
        if (!enabled()) return "Los pueblos están desactivados.";
        if (plugin.guilds.of(p) != null) return "Los pueblos son para jugadores sin gremio.";
        if (of(p.getUniqueId()) != null) return "Ya perteneces a un pueblo.";
        List<String> worlds = plugin.getConfig().getStringList("pueblos.mundos");
        if (!worlds.isEmpty() && !worlds.contains(l.getWorld().getName())) return "Aquí no se pueden fundar pueblos.";
        for (Town t : towns.values()) {
            if (t.world.equals(l.getWorld().getName()) && Math.hypot(t.bx - l.getX(), t.bz - l.getZ()) < radius() * 2.0 + plugin.getConfig().getInt("pueblos.separacion", 16))
                return "Hay otro pueblo demasiado cerca (" + t.name + ").";
        }
        if (plugin.territories.at(l) != null) return "No puedes fundar un pueblo dentro de un territorio de gremio.";
        if (plugin.flags != null && plugin.flags.ownedAt(l) != null) return "Esa tierra pertenece al dominio de un gremio.";
        return null;
    }

    // ------------------------------------------------------------------ miembros

    public String invite(Player leader, Player target) {
        Town t = of(leader.getUniqueId());
        if (t == null || !leader.getUniqueId().equals(t.leader)) return "Solo el líder del pueblo puede invitar.";
        if (plugin.guilds.of(target) != null) return target.getName() + " ya tiene gremio.";
        if (of(target.getUniqueId()) != null) return target.getName() + " ya está en un pueblo.";
        if (t.members.size() >= plugin.getConfig().getInt("pueblos.max-miembros", 10)) return "El pueblo está lleno.";
        invites.put(target.getUniqueId(), new String[]{t.id, String.valueOf(System.currentTimeMillis() + 300_000L)});
        Msg.to(target, "§6" + leader.getName() + " §7te invita al pueblo §e" + t.name + "§7. Acepta con §f/pueblo aceptar§7 (5 min).");
        return null;
    }

    public String acceptInvite(Player p) {
        String[] inv = invites.get(p.getUniqueId());
        if (inv == null || Long.parseLong(inv[1]) < System.currentTimeMillis()) return "No tienes invitaciones.";
        Town t = towns.get(inv[0]);
        if (t == null) return "Ese pueblo ya no existe.";
        if (plugin.guilds.of(p) != null) return "Ya tienes gremio.";
        if (of(p.getUniqueId()) != null) return "Ya estás en un pueblo.";
        if (t.members.size() >= plugin.getConfig().getInt("pueblos.max-miembros", 10)) return "El pueblo está lleno.";
        invites.remove(p.getUniqueId());
        t.members.put(p.getUniqueId(), p.getName());
        tellTown(t, "§a" + p.getName() + " §7se ha unido al pueblo.");
        save();
        return null;
    }

    public String leave(Player p) {
        Town t = of(p.getUniqueId());
        if (t == null) return "No estás en un pueblo.";
        if (p.getUniqueId().equals(t.leader)) {
            if (t.members.size() > 1) return "Eres el líder: traspasa el liderazgo (/pueblo lider <jugador>) o disuelve el pueblo.";
            dissolve(t, "El último miembro se marcha.");
            return null;
        }
        t.members.remove(p.getUniqueId());
        tellTown(t, "§7" + p.getName() + " ha dejado el pueblo.");
        save();
        return null;
    }

    public String kick(Player leader, String name) {
        Town t = of(leader.getUniqueId());
        if (t == null || !leader.getUniqueId().equals(t.leader)) return "Solo el líder puede expulsar.";
        UUID found = null;
        for (Map.Entry<UUID, String> en : t.members.entrySet()) if (en.getValue().equalsIgnoreCase(name)) found = en.getKey();
        if (found == null) return "No está en tu pueblo.";
        if (found.equals(t.leader)) return "No puedes expulsarte a ti mismo.";
        t.members.remove(found);
        tellTown(t, "§7" + name + " ha sido expulsado.");
        save();
        return null;
    }

    public String setLeader(Player leader, String name) {
        Town t = of(leader.getUniqueId());
        if (t == null || !leader.getUniqueId().equals(t.leader)) return "Solo el líder puede traspasar el mando.";
        for (Map.Entry<UUID, String> en : t.members.entrySet()) {
            if (en.getValue().equalsIgnoreCase(name)) {
                t.leader = en.getKey();
                tellTown(t, "§6" + en.getValue() + " §7es ahora el líder.");
                save();
                return null;
            }
        }
        return "No está en tu pueblo.";
    }

    public String rename(Player p, String name) {
        Town t = of(p.getUniqueId());
        if (t == null || !p.getUniqueId().equals(t.leader)) return "Solo el líder puede renombrar.";
        name = name.trim();
        if (name.length() < 3 || name.length() > 24) return "El nombre debe tener de 3 a 24 caracteres.";
        for (Town o : towns.values()) if (o != t && o.name.equalsIgnoreCase(name)) return "Ese nombre ya existe.";
        t.name = name.replace('§', ' ').replace('&', ' ');
        syncStand(t);
        save();
        return null;
    }

    public String deposit(Player p, long amount) {
        Town t = of(p.getUniqueId());
        if (t == null) return "No estás en un pueblo.";
        if (amount <= 0) return "Cantidad no válida.";
        if (!plugin.currency.take(p, amount)) return "No tienes tantas monedas.";
        t.treasury += amount;
        tellTown(t, "§a+" + Msg.num(amount) + " §7al tesoro (" + p.getName() + ").");
        save();
        return null;
    }

    /** El líder (o un admin) retira la campana: el pueblo se disuelve y el líder recupera la campana. */
    public String removeByLeader(Player p, Town t, boolean byAdmin) {
        if (!byAdmin && !p.getUniqueId().equals(t.leader)) return "Solo el líder del pueblo.";
        if (!byAdmin && !warsOf("T:" + t.id).isEmpty()) return "No puedes disolver el pueblo mientras está en guerra.";
        dissolve(t, byAdmin ? "Lo decide un administrador." : "El líder retiró la campana.");
        if (!byAdmin) {
            var left = p.getInventory().addItem(bellItem());
            for (ItemStack it : left.values()) p.getWorld().dropItemNaturally(p.getLocation(), it);
            Msg.to(p, "§7Pueblo disuelto. Recuperaste tu §6campana de refugio§7: puedes fundar otro pueblo en otro sitio.");
        }
        return null;
    }

    // ------------------------------------------------------------------ mantenimiento (monedas del tesoro + recursos)

    public boolean upkeepOn() {
        return plugin.getConfig().getBoolean("pueblos.mantenimiento.activo", true);
    }

    public long upkeepInterval() {
        return Math.max(1L, (long) (plugin.getConfig().getDouble("pueblos.mantenimiento.horas", 48.0) * 3600_000L));
    }

    public long upkeepCoins() {
        return Math.max(0, plugin.getConfig().getLong("pueblos.mantenimiento.monedas", 30));
    }

    /** Recursos que pide el mantenimiento (MATERIAL:cantidad en el config). */
    public Map<Material, Integer> upkeepItems() {
        Map<Material, Integer> m = new LinkedHashMap<>();
        for (String s : plugin.getConfig().getStringList("pueblos.mantenimiento.items")) {
            String[] p = s.split(":");
            Material mat = Material.matchMaterial(p[0].trim());
            if (mat == null || mat.isAir()) continue;
            int n = 1;
            try {
                if (p.length > 1) n = Math.max(1, Integer.parseInt(p[1].trim()));
            } catch (NumberFormatException ignored) {
            }
            m.merge(mat, n, Integer::sum);
        }
        return m;
    }

    /** Qué falta para el próximo pago (vacío = todo listo). */
    public String upkeepMissing(Town t) {
        StringBuilder b = new StringBuilder();
        long c = upkeepCoins();
        if (t.treasury < c) b.append(Msg.num(c - t.treasury)).append(" ").append(plugin.currency.name());
        for (Map.Entry<Material, Integer> en : upkeepItems().entrySet()) {
            int have = t.stock.getOrDefault(en.getKey().name(), 0);
            if (have < en.getValue()) {
                if (b.length() > 0) b.append(", ");
                b.append(en.getValue() - have).append("× ").append(en.getKey().name().toLowerCase(Locale.ROOT).replace('_', ' '));
            }
        }
        return b.toString();
    }

    public String upkeepText(Town t) {
        StringBuilder b = new StringBuilder("§7Mantenimiento cada §f" + Msg.dur(upkeepInterval()) + "§7: §f" + Msg.num(upkeepCoins()) + " " + plugin.currency.name());
        for (Map.Entry<Material, Integer> en : upkeepItems().entrySet())
            b.append("§7, §f").append(en.getValue()).append("× ").append(en.getKey().name().toLowerCase(Locale.ROOT).replace('_', ' '))
                    .append(" §8(").append(t.stock.getOrDefault(en.getKey().name(), 0)).append(")");
        return b.toString();
    }

    /** Aporta al almacén del pueblo el recurso que lleva en la mano (si el mantenimiento lo pide). */
    public String contribute(Player p) {
        Town t = of(p.getUniqueId());
        if (t == null) return "No estás en un pueblo.";
        ItemStack hand = p.getInventory().getItemInMainHand();
        if (hand == null || hand.getType().isAir()) return "Sostén en la mano el recurso que quieres aportar.";
        if (!upkeepItems().containsKey(hand.getType())) return "El mantenimiento no pide ese recurso. Mira /pueblo mantenimiento.";
        if (hand.hasItemMeta() && (hand.getItemMeta().hasDisplayName() || hand.getItemMeta().hasLore())) return "Ese objeto es especial; aporta recursos normales.";
        int n = hand.getAmount();
        t.stock.merge(hand.getType().name(), n, Integer::sum);
        p.getInventory().setItemInMainHand(null);
        tellTown(t, "§a+" + n + "× " + hand.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ') + " §7al almacén (" + p.getName() + ").");
        save();
        return null;
    }

    private void upkeepTick(long now) {
        if (!upkeepOn()) return;
        long iv = upkeepInterval();
        int maxFail = Math.max(0, plugin.getConfig().getInt("pueblos.mantenimiento.fallos-max", 2));
        long retry = Math.max(60_000L, (long) (plugin.getConfig().getDouble("pueblos.mantenimiento.reintento-horas", 6.0) * 3600_000L));
        for (Town t : new ArrayList<>(towns.values())) {
            if (t.upkeepDue == 0) {
                t.upkeepDue = now + iv;
                continue;
            }
            if (now < t.upkeepDue) continue;
            String miss = upkeepMissing(t);
            if (miss.isEmpty()) {
                t.treasury -= upkeepCoins();
                for (Map.Entry<Material, Integer> en : upkeepItems().entrySet()) {
                    int left = t.stock.getOrDefault(en.getKey().name(), 0) - en.getValue();
                    if (left <= 0) t.stock.remove(en.getKey().name());
                    else t.stock.put(en.getKey().name(), left);
                }
                t.upkeepMissed = 0;
                t.upkeepDue = now + iv;
                tellTown(t, "§a✔ Mantenimiento del pueblo pagado. Próximo en §f" + Msg.dur(iv) + "§a.");
            } else {
                t.upkeepMissed++;
                if (t.upkeepMissed > maxFail) {
                    dissolve(t, "No pudo pagar el mantenimiento.");
                    continue;
                }
                t.upkeepDue = now + retry;
                tellTown(t, "§c⚠ Falta el mantenimiento (" + t.upkeepMissed + "/" + (maxFail + 1) + "): §f" + miss
                        + "§c. Deposita con §f/pueblo depositar§c y aporta con §f/pueblo aportar§c o el pueblo se disolverá.");
            }
            save();
        }
    }

    public void dissolve(Town t, String why) {
        for (War w : new ArrayList<>(wars)) if (w.has("T:" + t.id)) wars.remove(w);
        proposals.removeIf(x -> x.townId.equals(t.id));
        World w = Bukkit.getWorld(t.world);
        if (w != null) {
            Location l = new Location(w, t.bx, t.by, t.bz);
            if (l.getBlock().getType() == Material.BELL) l.getBlock().setType(Material.AIR);
        }
        removeStand(t);
        tellTown(t, "§c" + t.name + " se disuelve. " + why);
        towns.remove(t.id);
        save();
    }

    // ------------------------------------------------------------------ vasallaje (lo propone el gremio)

    public String offerVassal(Player p, Guild g, Town t) {
        Rank r = g.rankOf(p.getUniqueId());
        if (r == null || !r.atLeast(Rank.MARISCAL)) return "Solo Mariscal o Líder pueden ofrecer vasallaje.";
        if (t.lord != null) return t.name + " ya es vasallo" + (t.lord.equals(g.id) ? " vuestro." : " de otro gremio.");
        if (vassalsOf(g).size() >= plugin.getConfig().getInt("pueblos.max-por-gremio", 5)) return "Vuestro gremio no puede tener más pueblos vasallos.";
        for (Proposal x : proposals) if (x.guildId.equals(g.id) && x.townId.equals(t.id)) return "Ya hay una oferta pendiente.";
        proposals.add(new Proposal(g.id, t.id, System.currentTimeMillis() + 24 * 3_600_000L));
        tellTown(t, "§6👑 " + g.name + " §7os ofrece vasallaje: protección a cambio de §e" + Msg.num(tribute()) + " §7de tributo cada §f"
                + plugin.getConfig().getInt("pueblos.tributo-horas", 24) + " h§7. Decide en la campana o con §f/pueblo vasallaje aceptar|rechazar§7.");
        plugin.guilds.broadcast(g, "§7Oferta de vasallaje enviada a §e" + t.name + "§7 (24 h).");
        return null;
    }

    public long tribute() {
        return Math.max(0, plugin.getConfig().getLong("pueblos.tributo-monedas", 50));
    }

    public List<Proposal> proposalsFor(Town t) {
        List<Proposal> l = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Proposal x : proposals) if (x.townId.equals(t.id) && x.expires > now) l.add(x);
        return l;
    }

    public String answer(Player p, boolean accept, String guildName) {
        Town t = of(p.getUniqueId());
        if (t == null || !p.getUniqueId().equals(t.leader)) return "Solo el líder del pueblo decide.";
        List<Proposal> l = proposalsFor(t);
        if (l.isEmpty()) return "No hay ofertas de vasallaje.";
        Proposal pr = null;
        for (Proposal x : l) {
            Guild g = plugin.guilds.byId(x.guildId);
            if (g != null && (guildName == null || g.name.equalsIgnoreCase(guildName))) {
                pr = x;
                break;
            }
        }
        if (pr == null) return "No encuentro esa oferta.";
        Guild g = plugin.guilds.byId(pr.guildId);
        proposals.remove(pr);
        if (!accept) {
            plugin.guilds.broadcast(g, "§c" + t.name + " ha rechazado vuestra oferta de vasallaje.");
            tellTown(t, "§7Oferta de " + g.name + " rechazada.");
            return null;
        }
        if (t.lord != null) return "Ya sois vasallos de otro gremio.";
        becomeVassal(t, g, false);
        return null;
    }

    private void becomeVassal(Town t, Guild g, boolean forced) {
        t.lord = g.id;
        t.vassalSince = System.currentTimeMillis();
        t.nextTribute = t.vassalSince + plugin.getConfig().getInt("pueblos.tributo-horas", 24) * 3_600_000L;
        t.missed = 0;
        proposals.removeIf(x -> x.townId.equals(t.id));
        Bukkit.broadcastMessage(Msg.PREFIX + "§6👑 " + t.name + " §7es ahora " + (forced ? "(por la fuerza) " : "") + "vasallo de §6" + g.name + "§7.");
        plugin.discord.announce("guerras", "👑 El pueblo " + t.name + " es ahora vasallo de " + g.name + ".");
        syncStand(t);
        save();
    }

    public String free(Player p, Town t) {
        Guild g = plugin.guilds.of(p);
        if (g == null || !g.id.equals(t.lord)) return "No es vasallo vuestro.";
        Rank r = g.rankOf(p.getUniqueId());
        if (r == null || !r.atLeast(Rank.MARISCAL)) return "Solo Mariscal o Líder.";
        release(t, g.name + " libera a " + t.name + ".");
        return null;
    }

    public void release(Town t, String msg) {
        t.lord = null;
        t.missed = 0;
        Bukkit.broadcastMessage(Msg.PREFIX + "§a" + msg);
        syncStand(t);
        save();
    }

    public void adminSetVassal(Town t, Guild g) {
        becomeVassal(t, g, true);
    }

    /** Tributo periódico. */
    private void tributeTick(long now) {
        for (Town t : new ArrayList<>(towns.values())) {
            if (t.lord == null || now < t.nextTribute) continue;
            Guild g = plugin.guilds.byId(t.lord);
            if (g == null) {
                t.lord = null;
                continue;
            }
            long amt = tribute();
            t.nextTribute = now + plugin.getConfig().getInt("pueblos.tributo-horas", 24) * 3_600_000L;
            if (t.treasury >= amt) {
                t.treasury -= amt;
                g.bank += amt;
                g.log("§a+" + Msg.num(amt) + " §7tributo de " + t.name);
                t.missed = 0;
                tellTown(t, "§7Habéis pagado §e" + Msg.num(amt) + " §7de tributo a " + g.name + ".");
            } else {
                t.missed++;
                tellTown(t, "§c¡No hay dinero para el tributo! (" + t.missed + "/" + plugin.getConfig().getInt("pueblos.tributo-fallos", 2) + ") Depositad en el tesoro con /pueblo depositar.");
                if (t.missed >= plugin.getConfig().getInt("pueblos.tributo-fallos", 2))
                    plugin.guilds.broadcast(g, "§e" + t.name + " está en mora con el tributo: ya podéis declararle guerra (/pueblo guerra " + t.name + ").");
            }
            plugin.guilds.save();
            save();
        }
    }

    public boolean delinquent(Town t) {
        return t.lord != null && t.missed >= plugin.getConfig().getInt("pueblos.tributo-fallos", 2);
    }

    // ------------------------------------------------------------------ guerras

    public War warBetween(String a, String b) {
        for (War w : wars) if (w.has(a) && w.has(b)) return w;
        return null;
    }

    public List<War> warsOf(String f) {
        List<War> l = new ArrayList<>();
        for (War w : wars) if (w.has(f)) l.add(w);
        return l;
    }

    public List<War> allWars() {
        return wars;
    }

    private String truceKey(String a, String b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }

    public long truceLeft(String a, String b) {
        Long e = truces.get(truceKey(a, b));
        return e == null ? 0 : Math.max(0, e - System.currentTimeMillis());
    }

    /** Un gremio le declara la guerra a un pueblo. */
    public String declareGuildOnTown(Player p, Guild g, Town t) {
        Rank r = g.rankOf(p.getUniqueId());
        if (r == null || !r.atLeast(Rank.MARISCAL)) return "Solo Mariscal o Líder pueden declarar guerras.";
        if (t.lord != null) {
            if (!t.lord.equals(g.id)) return t.name + " es vasallo de otro gremio: está protegido.";
            if (!delinquent(t)) return t.name + " es vuestro vasallo y está al día con el tributo.";
        }
        return startWar("G:" + g.id, "T:" + t.id, false);
    }

    /** Un pueblo se rebela contra su señor o ataca a otro pueblo. */
    public String declareTown(Player p, String targetName) {
        Town t = of(p.getUniqueId());
        if (t == null || !p.getUniqueId().equals(t.leader)) return "Solo el líder del pueblo declara guerras.";
        Guild g = plugin.guilds.byName(targetName);
        if (g != null) {
            if (!g.id.equals(t.lord)) return "Un pueblo solo puede rebelarse contra su señor.";
            return startWar("T:" + t.id, "G:" + g.id, false);
        }
        Town o = byName(targetName);
        if (o == null) return "No encuentro ese pueblo ni gremio.";
        if (o == t) return "Ese es tu pueblo.";
        return startWar("T:" + t.id, "T:" + o.id, false);
    }

    public String startWar(String a, String b, boolean admin) {
        if (!factionExists(a) || !factionExists(b)) return "Bando no encontrado.";
        if (a.equals(b)) return "Mismo bando.";
        if (warBetween(a, b) != null) return "Ya están en guerra.";
        if (!admin) {
            long tl = truceLeft(a, b);
            if (tl > 0) return "Hay tregua durante " + Msg.dur(tl) + ".";
            int max = plugin.getConfig().getInt("pueblos.guerras-max", 2);
            if (warsOf(a).size() >= max || warsOf(b).size() >= max) return "Alguno de los bandos ya tiene el máximo de guerras (" + max + ").";
        }
        War w = new War();
        w.a = a;
        w.b = b;
        w.start = System.currentTimeMillis();
        w.end = w.start + plugin.getConfig().getInt("pueblos.guerra-horas", 24) * 3_600_000L;
        w.admin = admin;
        wars.add(w);
        Bukkit.broadcastMessage(Msg.PREFIX + "§c⚔ " + factionName(a) + " §7declara la guerra a §c" + factionName(b) + "§7" + (admin ? " (por un admin)" : "") + ".");
        plugin.discord.announce("guerras", "⚔ " + factionName(a) + " vs " + factionName(b));
        save();
        return null;
    }

    public String endWar(String a, String b) {
        War w = warBetween(a, b);
        if (w == null) return "No hay guerra entre ellos.";
        wars.remove(w);
        truces.put(truceKey(a, b), System.currentTimeMillis() + plugin.getConfig().getInt("pueblos.tregua-horas", 24) * 3_600_000L);
        Bukkit.broadcastMessage(Msg.PREFIX + "§a☮ Paz entre §f" + factionName(a) + " §ay §f" + factionName(b) + "§a.");
        save();
        return null;
    }

    private void finish(War w, String winner) {
        wars.remove(w);
        String loser = w.other(winner);
        truces.put(truceKey(w.a, w.b), System.currentTimeMillis() + plugin.getConfig().getInt("pueblos.tregua-horas", 24) * 3_600_000L);
        Bukkit.broadcastMessage(Msg.PREFIX + "§6🏆 " + factionName(winner) + " §7vence a §c" + factionName(loser) + "§7.");
        Guild wg = winner.startsWith("G:") ? plugin.guilds.byId(winner.substring(2)) : null;
        Town wt = winner.startsWith("T:") ? towns.get(winner.substring(2)) : null;
        Guild lg = loser.startsWith("G:") ? plugin.guilds.byId(loser.substring(2)) : null;
        Town lt = loser.startsWith("T:") ? towns.get(loser.substring(2)) : null;
        if (wg != null && lt != null) {
            if (lt.lord == null && vassalsOf(wg).size() < plugin.getConfig().getInt("pueblos.max-por-gremio", 5)) becomeVassal(lt, wg, true);
            else indemnity(lt, wg, null);
        } else if (wt != null && lg != null) {
            if (lg.id.equals(wt.lord)) release(wt, wt.name + " se ha liberado de " + lg.name + ".");
        } else if (wt != null && lt != null) {
            indemnity(lt, null, wt);
        }
        save();
    }

    /** El perdedor (pueblo) paga un porcentaje del tesoro al ganador. */
    private void indemnity(Town loser, Guild wg, Town wt) {
        long amt = loser.treasury * Math.max(0, Math.min(100, plugin.getConfig().getInt("pueblos.botin-pct", 30))) / 100;
        if (amt <= 0) return;
        loser.treasury -= amt;
        if (wg != null) {
            wg.bank += amt;
            plugin.guilds.save();
        } else if (wt != null) wt.treasury += amt;
        Bukkit.broadcastMessage(Msg.PREFIX + "§7Botín de guerra: §e" + Msg.num(amt) + " §7monedas.");
    }

    // ------------------------------------------------------------------ protección

    /** ¿Puede construir/romper aquí? Miembros siempre; enemigos en guerra con el pueblo también. */
    public boolean mayBuild(Player p, Location l) {
        if (!enabled()) return true;
        Town t = at(l);
        if (t == null) return true;
        if (t.has(p.getUniqueId())) return true;
        if (p.hasPermission("gremios.admin") && p.getGameMode() == GameMode.CREATIVE) return true;
        String f = faction(p);
        return f != null && warBetween(f, "T:" + t.id) != null;
    }

    // ------------------------------------------------------------------ avisos de entrada / salida
    private final Map<UUID, String> inside = new HashMap<>();

    @EventHandler
    public void onMoveTown(org.bukkit.event.player.PlayerMoveEvent e) {
        Location f = e.getFrom(), to = e.getTo();
        if (to == null) return;
        if (f.getWorld() == to.getWorld() && f.getBlockX() == to.getBlockX() && f.getBlockZ() == to.getBlockZ()) return;
        if (!enabled() || !plugin.getConfig().getBoolean("pueblos.avisos-entrada", true)) return;
        Player p = e.getPlayer();
        Town now = at(to);
        String nowId = now == null ? null : now.id;
        String was = inside.get(p.getUniqueId());
        if (java.util.Objects.equals(was, nowId)) return;
        if (nowId == null) inside.remove(p.getUniqueId());
        else inside.put(p.getUniqueId(), nowId);
        if (was != null) {
            Town old = towns.get(was);
            if (old != null) p.sendMessage("§7➜ Sales del pueblo §f" + old.name + "§7.");
        }
        if (now != null) {
            Guild lord = now.lord == null ? null : plugin.guilds.byId(now.lord);
            String who = now.leader == null ? null : now.members.get(now.leader);
            p.sendMessage("§6➜ Entras al pueblo §e" + now.name + "§6" + (who != null ? " §7(líder: §f" + who + "§7)" : "")
                    + (lord != null ? " §7· vasallo de §f" + lord.name : " §7· independiente"));
        }
    }

    @EventHandler
    public void onQuitTown(org.bukkit.event.player.PlayerQuitEvent e) {
        inside.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Location l = e.getBlock().getLocation();
        for (Town t : towns.values()) {
            if (t.world.equals(l.getWorld().getName()) && t.bx == l.getBlockX() && t.by == l.getBlockY() && t.bz == l.getBlockZ()) {
                e.setCancelled(true);
                Player bp = e.getPlayer();
                boolean leader = bp.getUniqueId().equals(t.leader);
                boolean admin = bp.hasPermission("gremios.admin") && bp.getGameMode() == GameMode.CREATIVE;
                if (!leader && !admin) {
                    Msg.actionbar(bp, "§cLa campana solo la retira el líder, o cae si conquistan el pueblo en guerra.");
                } else if (!bp.isSneaking()) {
                    Msg.actionbar(bp, "§eAgáchate (Shift) y rómpela para disolver el pueblo y recuperar la campana.");
                } else {
                    String err = removeByLeader(bp, t, admin && !leader);
                    if (err != null) Msg.actionbar(bp, "§c" + err);
                }
                return;
            }
        }
        if (!mayBuild(e.getPlayer(), l)) {
            e.setCancelled(true);
            Msg.actionbar(e.getPlayer(), "§cTerreno de un pueblo: no puedes romper aquí.");
        }
    }

    /** Cofres/barriles/hornos y puertas: solo miembros del pueblo (o enemigos en guerra con él). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onUseInTown(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getClickedBlock() == null) return;
        if (!enabled()) return;
        org.bukkit.block.Block b = e.getClickedBlock();
        Material m = b.getType();
        if (m == Material.BELL) return;
        boolean door = org.bukkit.Tag.DOORS.isTagged(m) || org.bukkit.Tag.TRAPDOORS.isTagged(m) || org.bukkit.Tag.FENCE_GATES.isTagged(m);
        boolean cont = m == Material.ENDER_CHEST ? false : (b.getState() instanceof org.bukkit.block.Container
                || m == Material.CHISELED_BOOKSHELF || m == Material.LECTERN || m == Material.JUKEBOX);
        if (door && !plugin.getConfig().getBoolean("pueblos.proteger-puertas", true)) return;
        if (cont && !plugin.getConfig().getBoolean("pueblos.proteger-cofres", true)) return;
        if (!door && !cont) return;
        if (mayBuild(e.getPlayer(), b.getLocation())) return;
        e.setCancelled(true);
        Msg.actionbar(e.getPlayer(), "§cTerreno de un pueblo: " + (door ? "no puedes abrir esta puerta." : "no puedes abrir esto."));
    }

    @EventHandler
    public void onBellClick(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || e.getHand() != EquipmentSlot.HAND || e.getClickedBlock() == null) return;
        if (e.getClickedBlock().getType() != Material.BELL) return;
        Location l = e.getClickedBlock().getLocation();
        for (Town t : towns.values()) {
            if (t.world.equals(l.getWorld().getName()) && t.bx == l.getBlockX() && t.by == l.getBlockY() && t.bz == l.getBlockZ()) {
                e.setCancelled(true);
                plugin.townGui.open(e.getPlayer(), t);
                return;
            }
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        Player v = e.getEntity(), k = v.getKiller();
        if (k == null) return;
        String fv = faction(v), fk = faction(k);
        if (fv == null || fk == null) return;
        War w = warBetween(fv, fk);
        if (w == null) return;
        if (w.a.equals(fk)) w.scoreA++;
        else w.scoreB++;
        int goal = plugin.getConfig().getInt("pueblos.puntos-victoria", 10);
        tellFaction(fk, "§6⚔ Baja enemiga: §f" + (w.a.equals(fk) ? w.scoreA : w.scoreB) + "§7/§f" + goal);
        if (w.scoreA >= goal) finish(w, w.a);
        else if (w.scoreB >= goal) finish(w, w.b);
    }

    // ------------------------------------------------------------------ holograma de la campana

    private void removeStand(Town t) {
        if (t.standUuid == null) return;
        Entity e = Bukkit.getEntity(t.standUuid);
        if (e != null) e.remove();
        t.standUuid = null;
    }

    private String title(Town t) {
        Guild g = lordOf(t);
        return "§6🔔 §e" + t.name + " §8| " + (g == null ? "§aIndependiente" : "§6Vasallo de " + g.name);
    }

    public void syncStand(Town t) {
        World w = Bukkit.getWorld(t.world);
        if (w == null || !w.isChunkLoaded(t.bx >> 4, t.bz >> 4)) return;
        Entity e = t.standUuid == null ? null : Bukkit.getEntity(t.standUuid);
        ArmorStand as;
        if (e instanceof ArmorStand ex && !e.isDead()) as = ex;
        else {
            as = w.spawn(new Location(w, t.bx + 0.5, t.by + 0.2, t.bz + 0.5), ArmorStand.class);
            as.setVisible(false);
            as.setGravity(false);
            as.setInvulnerable(true);
            as.setCustomNameVisible(true);
            as.setPersistent(true);
            as.getPersistentDataContainer().set(kStand, PersistentDataType.STRING, t.id);
            t.standUuid = as.getUniqueId();
        }
        as.setCustomName(title(t));
    }

    public void syncAll() {
        for (Town t : towns.values()) syncStand(t);
    }

    // ------------------------------------------------------------------ tick (cada segundo)

    public void tick() {
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        tributeTick(now);
        if ((now / 1000) % 10 == 0) upkeepTick(now);
        proposals.removeIf(x -> x.expires < now);
        invites.values().removeIf(v -> Long.parseLong(v[1]) < now);
        if ((now / 1000) % 20 == 0) for (Town t : towns.values()) syncStand(t);
        double rb = plugin.getConfig().getDouble("pueblos.radio-campana", 6);
        int need = Math.max(10, plugin.getConfig().getInt("pueblos.captura-segundos", 120));
        for (Iterator<War> it = new ArrayList<>(wars).iterator(); it.hasNext(); ) {
            War w = it.next();
            if (now >= w.end) {
                // sin vencedor: gana quien tenga más bajas; empate = tablas
                if (w.scoreA > w.scoreB) finish(w, w.a);
                else if (w.scoreB > w.scoreA) finish(w, w.b);
                else endWar(w.a, w.b);
                continue;
            }
            // captura de la campana: el que ataca un pueblo (o el pueblo que ataca) debe estar junto a la campana enemiga
            for (int side = 0; side < 2; side++) {
                String att = side == 0 ? w.a : w.b, def = w.other(att);
                if (!def.startsWith("T:")) continue;
                Town dt = towns.get(def.substring(2));
                if (dt == null) continue;
                World bw = Bukkit.getWorld(dt.world);
                if (bw == null) continue;
                Location bell = new Location(bw, dt.bx + 0.5, dt.by, dt.bz + 0.5);
                int attackers = 0, defenders = 0;
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.getWorld() != bw || p.isDead() || p.getLocation().distance(bell) > rb) continue;
                    if (p.getGameMode() != GameMode.SURVIVAL && p.getGameMode() != GameMode.ADVENTURE) continue;
                    String f = faction(p);
                    if (att.equals(f)) attackers++;
                    else if (def.equals(f) || (dt.lord != null && f != null && f.equals("G:" + dt.lord))) defenders++;
                }
                // el progreso se guarda en la guerra; si ataca el lado B lo reutilizamos con signo negativo
                int sign = side == 0 ? 1 : -1;
                int prog = w.progress * sign;
                if (attackers > 0 && defenders == 0) {
                    if (prog < 0) prog = 0;
                    prog++;
                    for (Player p : Bukkit.getOnlinePlayers())
                        if (p.getWorld() == bw && p.getLocation().distance(bell) <= rb && att.equals(faction(p)))
                            Msg.actionbar(p, "§6Conquistando §f" + dt.name + "§7: §e" + prog + "§7/§e" + need + "s");
                    if (prog == 1) tellTown(dt, "§c⚔ ¡" + factionName(att) + " está capturando vuestra campana!");
                    if (prog >= need) {
                        w.progress = 0;
                        finish(w, att);
                        break;
                    }
                } else if (prog > 0) {
                    prog = Math.max(0, prog - (defenders > 0 ? 3 : 1));
                }
                if (side == 0 || prog != 0) w.progress = prog * sign;
            }
        }
    }

    public void shutdown() {
    }

    /** Un jugador entra en un gremio: deja su pueblo (si es el líder, el mando pasa a otro o el pueblo se disuelve). */
    public void onJoinGuild(UUID u) {
        Town t = of(u);
        if (t == null) return;
        t.members.remove(u);
        if (t.members.isEmpty()) {
            dissolve(t, "Su último miembro entró en un gremio.");
            return;
        }
        if (u.equals(t.leader)) t.leader = t.members.keySet().iterator().next();
        tellTown(t, "§7Un miembro se ha unido a un gremio y deja el pueblo.");
        save();
    }

    public void onGuildGone(Guild g) {
        boolean ch = false;
        for (Town t : towns.values()) {
            if (g.id.equals(t.lord)) {
                t.lord = null;
                ch = true;
            }
        }
        String gf = "G:" + g.id;
        if (wars.removeIf(w -> w.has(gf))) ch = true;
        proposals.removeIf(x -> x.guildId.equals(g.id));
        if (ch) save();
    }

    /** Un gremio acaba de conseguir una bandera: avisa si un pueblo independiente queda dentro de su dominio. */
    public void onFlagTaken(FlagManager.Flag f, Guild g) {
        for (Town t : towns.values()) {
            if (t.lord != null || !t.world.equals(f.world)) continue;
            if (!f.inside(t.bx + 0.5, t.bz + 0.5)) continue;
            plugin.guilds.broadcast(g, "§e🔔 El pueblo §f" + t.name + "§e queda dentro de vuestro dominio: podéis ofrecerle vasallaje (/pueblo ofrecer " + t.name + ").");
            tellTown(t, "§e" + g.name + " ha ganado la bandera " + f.name + ", que cubre vuestro pueblo. Puede que os ofrezca vasallaje.");
        }
    }

    // ------------------------------------------------------------------ persistencia

    public void save() {
        YamlConfiguration y = new YamlConfiguration();
        ConfigurationSection root = y.createSection("pueblos");
        for (Town t : towns.values()) {
            ConfigurationSection s = root.createSection(t.id);
            s.set("nombre", t.name);
            s.set("lider", t.leader == null ? null : t.leader.toString());
            ConfigurationSection m = s.createSection("miembros");
            for (Map.Entry<UUID, String> en : t.members.entrySet()) m.set(en.getKey().toString(), en.getValue());
            s.set("mundo", t.world);
            s.set("campana", List.of(t.bx, t.by, t.bz));
            s.set("tesoro", t.treasury);
            s.set("creado", t.createdAt);
            s.set("senor", t.lord);
            s.set("vasallo-desde", t.vassalSince);
            s.set("tributo", t.nextTribute);
            s.set("moras", t.missed);
            s.set("stand", t.standUuid == null ? null : t.standUuid.toString());
            s.set("mant-vence", t.upkeepDue);
            s.set("mant-fallos", t.upkeepMissed);
            ConfigurationSection rs = s.createSection("reserva");
            for (Map.Entry<String, Integer> en : t.stock.entrySet()) rs.set(en.getKey(), en.getValue());
        }
        List<String> ws = new ArrayList<>();
        for (War w : wars) ws.add(w.a + ";" + w.b + ";" + w.start + ";" + w.end + ";" + w.scoreA + ";" + w.scoreB + ";" + w.admin);
        y.set("guerras", ws);
        ConfigurationSection tr = y.createSection("treguas");
        for (Map.Entry<String, Long> en : truces.entrySet()) if (en.getValue() > System.currentTimeMillis()) tr.set(en.getKey().replace('.', '_'), en.getValue());
        try {
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudo guardar pueblos.yml: " + e.getMessage());
        }
    }

    private void load() {
        if (!file.exists()) return;
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = y.getConfigurationSection("pueblos");
        if (root != null) {
            for (String id : root.getKeys(false)) {
                ConfigurationSection s = root.getConfigurationSection(id);
                if (s == null) continue;
                Town t = new Town(id, s.getString("nombre", id));
                try {
                    String l = s.getString("lider");
                    if (l != null) t.leader = UUID.fromString(l);
                } catch (IllegalArgumentException ignored) {
                }
                ConfigurationSection m = s.getConfigurationSection("miembros");
                if (m != null) {
                    for (String k : m.getKeys(false)) {
                        try {
                            t.members.put(UUID.fromString(k), m.getString(k, "?"));
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                t.world = s.getString("mundo", "world");
                List<Integer> c = s.getIntegerList("campana");
                if (c.size() >= 3) {
                    t.bx = c.get(0);
                    t.by = c.get(1);
                    t.bz = c.get(2);
                }
                t.treasury = s.getLong("tesoro");
                t.createdAt = s.getLong("creado", System.currentTimeMillis());
                t.lord = s.getString("senor");
                t.vassalSince = s.getLong("vasallo-desde");
                t.nextTribute = s.getLong("tributo");
                t.missed = s.getInt("moras");
                t.upkeepDue = s.getLong("mant-vence");
                t.upkeepMissed = s.getInt("mant-fallos");
                ConfigurationSection rs = s.getConfigurationSection("reserva");
                if (rs != null) for (String k : rs.getKeys(false)) t.stock.put(k, rs.getInt(k));
                String st = s.getString("stand");
                if (st != null) {
                    try {
                        t.standUuid = UUID.fromString(st);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                towns.put(id, t);
            }
        }
        for (String line : y.getStringList("guerras")) {
            String[] p = line.split(";");
            if (p.length < 7) continue;
            try {
                War w = new War();
                w.a = p[0];
                w.b = p[1];
                w.start = Long.parseLong(p[2]);
                w.end = Long.parseLong(p[3]);
                w.scoreA = Integer.parseInt(p[4]);
                w.scoreB = Integer.parseInt(p[5]);
                w.admin = Boolean.parseBoolean(p[6]);
                wars.add(w);
            } catch (NumberFormatException ignored) {
            }
        }
        ConfigurationSection tr = y.getConfigurationSection("treguas");
        if (tr != null) for (String k : tr.getKeys(false)) truces.put(k, tr.getLong(k));
    }
}
