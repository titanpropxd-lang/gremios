package com.etheria.gremios.listener;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.ZoneManager;
import com.etheria.gremios.util.Msg;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerInteractEvent;

/**
 * Protección de las zonas de recursos: solo el bando dueño de la zona puede romper, poner,
 * cosechar o pisar cultivos. Los demás no pueden tocar nada (así no roban la comida de la zona).
 */
public class ZoneProtectionListener implements Listener {
    private final GremiosPlugin plugin;

    public ZoneProtectionListener(GremiosPlugin plugin) {
        this.plugin = plugin;
    }

    private boolean on() {
        return plugin.getConfig().getBoolean("zonas.proteger-bloques", true);
    }

    private ZoneManager.Zone zoneAt(Location l) {
        if (l == null || l.getWorld() == null) return null;
        for (ZoneManager.Zone z : plugin.zones.all()) if (z.contains(l)) return z;
        return null;
    }

    private boolean allowed(Player p, ZoneManager.Zone z) {
        if (plugin.bypass.contains(p.getUniqueId())) return true;
        if (p.hasPermission("gremios.admin") && p.getGameMode() == GameMode.CREATIVE) return true;
        if (z.owner != null && plugin.getConfig().getBoolean("zonas.dueno-construye", true) && plugin.zones.isOwner(p, z)) return true;
        return false;
    }

    private void deny(Player p, ZoneManager.Zone z) {
        String own = z.owner == null ? "§aLibre" : "§6" + plugin.zones.factionName(z.owner);
        Msg.actionbar(p, "§cZona de recursos §e" + z.name + " §8(" + own + "§8)§c: no puedes tocar esto.");
    }

    /** Devuelve true si hay que cancelar. */
    private boolean block(Player p, Location l) {
        if (!on()) return false;
        ZoneManager.Zone z = zoneAt(l);
        if (z == null || allowed(p, z)) return false;
        deny(p, z);
        return true;
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (block(e.getPlayer(), e.getBlock().getLocation())) {
            e.setCancelled(true);
            e.setDropItems(false);
            e.setExpToDrop(0);
            com.etheria.gremios.util.DenyGuard.mark(e.getBlock());
        }
    }

    /** Si otro plugin suelta loot de un bloque cuya rotura se denegó, se borra (anti-duplicación). */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onItemSpawn(org.bukkit.event.entity.ItemSpawnEvent e) {
        if (com.etheria.gremios.util.DenyGuard.recent(e.getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (block(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketEmpty(PlayerBucketEmptyEvent e) {
        if (block(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBucketFill(PlayerBucketFillEvent e) {
        if (block(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHarvest(PlayerHarvestBlockEvent e) {
        if (block(e.getPlayer(), e.getHarvestedBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFertilize(BlockFertilizeEvent e) {
        Player p = e.getPlayer();
        if (p != null && block(p, e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null || !on()) return;
        Player p = e.getPlayer();
        if (e.getAction() == Action.PHYSICAL) {
            Material m = b.getType();
            if (m == Material.FARMLAND || m == Material.TURTLE_EGG || m == Material.SNIFFER_EGG) {
                ZoneManager.Zone z = zoneAt(b.getLocation());
                if (z != null && !allowed(p, z)) e.setCancelled(true);
            }
            return;
        }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Material m = b.getType();
        boolean crop = b.getBlockData() instanceof Ageable || m == Material.SWEET_BERRY_BUSH || m == Material.CAVE_VINES
                || m == Material.CAVE_VINES_PLANT || m == Material.COMPOSTER;
        if (!crop) return;
        if (block(p, b.getLocation())) e.setUseInteractedBlock(Event.Result.DENY);
    }

    /** Mobs (aldeanos, ovejas, enderman, zombis que pisan) no deben tocar los cultivos de una zona. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        if (!on() || e.getEntity() instanceof Player) return;
        Block b = e.getBlock();
        if (!(b.getBlockData() instanceof Ageable) && b.getType() != Material.FARMLAND && b.getType() != Material.TURTLE_EGG) return;
        if (zoneAt(b.getLocation()) != null) e.setCancelled(true);
    }

    /** El agua o la lava que viene de fuera no arrastra los cultivos de la zona. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (!on()) return;
        Block to = e.getToBlock();
        if (!(to.getBlockData() instanceof Ageable)) return;
        if (zoneAt(to.getLocation()) != null) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        if (on()) e.blockList().removeIf(b -> zoneAt(b.getLocation()) != null);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        if (on()) e.blockList().removeIf(b -> zoneAt(b.getLocation()) != null);
    }
}
