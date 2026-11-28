package com.etheria.gremios.gui;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.FlagManager;
import com.etheria.gremios.manager.FlagManager.Flag;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Menús de banderas: lista (/gremio banderas), detalle de una bandera y ranking de dominio (/gremio dominio). */
public class FlagGui implements Listener {
    private static final int[] GRID = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};

    private static final class Holder implements InventoryHolder {
        Inventory inv;
        String mode; // LISTA, DETALLE, RANKING
        Flag flag;
        final Map<Integer, Flag> slots = new HashMap<>();

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final GremiosPlugin plugin;

    public FlagGui(GremiosPlugin plugin) {
        this.plugin = plugin;
    }

    private ItemStack item(Material m, String name, List<String> lore) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        it.setItemMeta(meta);
        return it;
    }

    public void open(Player p) {
        if (!plugin.flags.enabled()) {
            Msg.to(p, "§cLas banderas están desactivadas.");
            return;
        }
        Holder h = new Holder();
        h.mode = "LISTA";
        h.inv = Bukkit.createInventory(h, 54, "§8⚑ §6Banderas de dominio");
        draw(h, p);
        p.openInventory(h.inv);
    }

    public void open(Player p, Flag f) {
        Holder h = new Holder();
        h.mode = "DETALLE";
        h.flag = f;
        h.inv = Bukkit.createInventory(h, 27, "§8⚑ §6" + f.name);
        draw(h, p);
        p.openInventory(h.inv);
    }

    public void openRanking(Player p) {
        Holder h = new Holder();
        h.mode = "RANKING";
        h.inv = Bukkit.createInventory(h, 54, "§8⚑ §6Dominio: quién tiene más territorio");
        draw(h, p);
        p.openInventory(h.inv);
    }

    private static Material wool(int i) {
        Material[] m = {Material.RED_BANNER, Material.BLUE_BANNER, Material.GREEN_BANNER, Material.YELLOW_BANNER, Material.PURPLE_BANNER,
                Material.ORANGE_BANNER, Material.CYAN_BANNER, Material.PINK_BANNER};
        return m[Math.floorMod(i, m.length)];
    }

    private void draw(Holder h, Player p) {
        h.inv.clear();
        h.slots.clear();
        Guild mine = plugin.guilds.of(p);
        switch (h.mode) {
            case "LISTA" -> {
                int i = 0;
                for (Flag f : plugin.flags.all()) {
                    if (i >= GRID.length) break;
                    Guild o = plugin.flags.ownerOf(f);
                    List<String> lore = new ArrayList<>();
                    lore.add("§7Dueño: " + (o == null ? "§aNeutral" : "§6" + o.name));
                    lore.add("§7Estado: " + plugin.flags.statusOf(f));
                    lore.add("§7Radio: §f" + f.radius + " §7bloques");
                    if (o == null) lore.add("§7Precio: §e" + Msg.num(f.price));
                    if (p.getWorld().getName().equals(f.world))
                        lore.add("§7Distancia: §f" + (int) Math.hypot(p.getLocation().getX() - f.x, p.getLocation().getZ() - f.z) + " §7bloques");
                    lore.add("");
                    lore.add("§eClic: §fabrir");
                    h.slots.put(GRID[i], f);
                    h.inv.setItem(GRID[i++], item(o != null && mine != null && o.id.equals(mine.id) ? Material.LIME_BANNER : wool(f.id.hashCode()),
                            "§6⚑ §f" + f.name, lore));
                }
                if (i == 0) h.inv.setItem(22, item(Material.BARRIER, "§7Aún no hay banderas", List.of("§8Un admin las coloca con /gremioadmin bandera crear")));
                h.inv.setItem(48, item(Material.GOLD_BLOCK, "§6Ranking de dominio", List.of("§7Quién controla más territorio.")));
                h.inv.setItem(53, item(Material.BARRIER, "§cCerrar", List.of()));
            }
            case "RANKING" -> {
                int i = 0;
                for (FlagManager.Domain d : plugin.flags.ranking()) {
                    if (i >= GRID.length) break;
                    List<String> lore = new ArrayList<>();
                    lore.add("§7Territorio base: §f" + (int) d.base + " §7bloques²");
                    lore.add("§7Banderas: §f" + d.count + " §7(§f" + (int) d.banderas + " §7bloques²)");
                    lore.add("§7Total: §e" + (int) d.total() + " §7bloques²");
                    h.inv.setItem(GRID[i], item(i == 0 ? Material.GOLDEN_HELMET : Material.IRON_HELMET, "§6#" + (i + 1) + " §f" + d.guild.name, lore));
                    i++;
                }
                if (i == 0) h.inv.setItem(22, item(Material.BARRIER, "§7Nadie tiene territorio todavía", List.of()));
                h.inv.setItem(49, item(Material.ARROW, "§7Volver a banderas", List.of()));
                h.inv.setItem(53, item(Material.BARRIER, "§cCerrar", List.of()));
            }
            default -> {
                Flag f = h.flag;
                Guild o = plugin.flags.ownerOf(f);
                List<String> info = new ArrayList<>();
                info.add("§7Dueño: " + (o == null ? "§aNeutral" : "§6" + o.name));
                info.add("§7Estado: " + plugin.flags.statusOf(f));
                info.add("§7Radio: §f" + f.radius + " §7bloques (círculo)");
                info.add("§7Mantenimiento cada §f" + f.upkeepHours + " h§7:");
                info.add("  " + plugin.flags.upkeepText(f));
                info.add("§7Reconquista: §f" + f.captureSeconds + " s §7dentro del círculo");
                h.inv.setItem(11, item(Material.WHITE_BANNER, "§6⚑ §f" + f.name, info));
                if (o == null) {
                    h.inv.setItem(13, item(Material.EMERALD, "§aComprar §7— §e" + Msg.num(f.price),
                            List.of("§7Se paga del banco del gremio.", "§7Debe tocar tu territorio o una bandera tuya.", "", "§eClic: §fcomprar")));
                } else if (mine != null && mine.id.equals(o.id)) {
                    h.inv.setItem(13, item(Material.CHEST, "§aPagar mantenimiento",
                            List.of("§7Cuesta: " + plugin.flags.upkeepText(f), "§7Las monedas salen del banco; los recursos, de tu inventario.", "", "§eClic: §fpagar")));
                } else {
                    h.inv.setItem(13, item(Material.IRON_SWORD, "§cReconquistar",
                            List.of("§7Mantente dentro del círculo durante §f" + f.captureSeconds + " s", "§7sin que su gremio (o aliados) te lo impida.")));
                }
                h.inv.setItem(15, item(Material.COMPASS, "§7Dónde está",
                        List.of("§f" + f.world + " §7" + (int) f.x + ", " + (int) f.y + ", " + (int) f.z)));
                h.inv.setItem(22, item(Material.ARROW, "§7Volver", List.of()));
            }
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != h.inv) return;
        int s = e.getRawSlot();
        switch (h.mode) {
            case "LISTA" -> {
                if (s == 53) p.closeInventory();
                else if (s == 48) openRanking(p);
                else if (h.slots.containsKey(s)) open(p, h.slots.get(s));
            }
            case "RANKING" -> {
                if (s == 53) p.closeInventory();
                else if (s == 49) open(p);
            }
            default -> {
                if (s == 22) open(p);
                else if (s == 13) {
                    Flag f = h.flag;
                    Guild mine = plugin.guilds.of(p);
                    if (f.owner != null && (mine == null || !mine.id.equals(f.owner))) return; // los rivales solo pueden reconquistar en el sitio
                    String err = f.owner == null ? plugin.flags.buy(p, f) : plugin.flags.pay(p, f);
                    Msg.to(p, err == null ? "§aHecho." : "§c" + err);
                    draw(h, p);
                }
            }
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}
