package com.etheria.gremios.gui;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.SchemManager;
import com.etheria.gremios.manager.SchemManager.Schem;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Menú de estructuras (.schem) para admins: elige una, gírala y pégala donde estás. */
public class SchemGui implements Listener {
    private static final int[] GRID = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34, 37, 38, 39, 40, 41, 42, 43};
    private static final Map<String, String> CAT_NAMES = new LinkedHashMap<>();

    static {
        CAT_NAMES.put("koth", "§6Colinas KOTH");
        CAT_NAMES.put("jefe", "§cArenas de jefe");
        CAT_NAMES.put("mina", "§7Minas");
        CAT_NAMES.put("pesca", "§bPesca");
        CAT_NAMES.put("tala", "§aTala");
        CAT_NAMES.put("cantera", "§eCanteras");
        CAT_NAMES.put("bandera", "§cBanderas de dominio");
    }

    private static final class Holder implements InventoryHolder {
        Inventory inv;
        String cat;        // null = categorías
        String selected;   // id del esquema en detalle
        int rot;           // 0..3
        boolean skipAir = true;
        boolean select = true;
        int page;
        final Map<Integer, String> slotCat = new HashMap<>();
        final Map<Integer, String> slotSchem = new HashMap<>();

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final GremiosPlugin plugin;

    public SchemGui(GremiosPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player p) {
        if (!p.hasPermission("gremios.admin")) {
            Msg.to(p, "§cSin permiso.");
            return;
        }
        Holder h = new Holder();
        h.inv = Bukkit.createInventory(h, 54, "§8🏗 §6Estructuras (.schem)");
        draw(h, p);
        p.openInventory(h.inv);
    }

    private ItemStack item(Material m, String name, List<String> lore, boolean glow) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        if (glow) meta.addEnchant(org.bukkit.enchantments.Enchantment.UNBREAKING, 1, true);
        it.setItemMeta(meta);
        return it;
    }

    private void draw(Holder h, Player p) {
        h.inv.clear();
        h.slotCat.clear();
        h.slotSchem.clear();
        SchemManager sm = plugin.schems;
        List<Schem> all = sm.all();
        if (h.selected != null) {
            Schem s = sm.find(h.selected);
            if (s == null) {
                h.selected = null;
            } else {
                h.inv.setItem(13, item(SchemManager.iconOf(s.cat), "§6§l" + s.name, List.of("§7Tamaño: §f" + s.w + "×" + s.h + "×" + s.l,
                        "§7Bloques: §f" + s.solid, "§7Archivo: §8" + s.id + ".schem"), true));
                h.inv.setItem(20, item(Material.COMPASS, "§eGiro: §f" + h.rot * 90 + "°", List.of("§7Clic para girar 90°.", "§8Las puertas/rampas giran con la estructura."), false));
                h.inv.setItem(22, item(h.skipAir ? Material.LIME_DYE : Material.GRAY_DYE, "§eRespetar el terreno", List.of(h.skipAir ? "§aSí §7(no borra lo que ya hay donde la estructura tiene aire)" : "§cNo §7(el aire de la estructura excava el terreno: útil en minas y canteras)", "§eClic: §falternar"), h.skipAir));
                h.inv.setItem(24, item(h.select ? Material.LIME_DYE : Material.GRAY_DYE, "§eSeleccionar la región al terminar", List.of(h.select ? "§aSí §7(luego usa /gremioadmin zona area <id> o evento zona <id>)" : "§cNo", "§eClic: §falternar"), h.select));
                h.inv.setItem(31, item(Material.EMERALD_BLOCK, "§a§lPEGAR AQUÍ", List.of("§7El centro de la estructura queda donde estás de pie,", "§7a nivel del suelo.", "", "§eClic: §fpegar"), true));
                h.inv.setItem(45, item(Material.ARROW, "§7« Volver", List.of(), false));
            }
        }
        if (h.selected == null && h.cat == null) {
            int[] slots = {19, 20, 21, 23, 24, 25};
            int i = 0;
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (Schem s : all) counts.merge(s.cat, 1, Integer::sum);
            for (String c : counts.keySet()) {
                if (i >= slots.length + 2) break;
                int slot = i < slots.length ? slots[i] : 31;
                h.inv.setItem(slot, item(SchemManager.iconOf(c), CAT_NAMES.getOrDefault(c, "§f" + c), List.of("§7" + counts.get(c) + " estructuras", "", "§eClic: §fver"), false));
                h.slotCat.put(slot, c);
                i++;
            }
            if (all.isEmpty()) h.inv.setItem(22, item(Material.BARRIER, "§7No hay esquemas", List.of("§8Copia archivos .schem en", "§8plugins/GremiosGUI/esquemas/", "§8y pulsa «Recargar»."), false));
            h.inv.setItem(45, item(Material.HOPPER, "§eRecargar carpeta", List.of("§7Vuelve a leer plugins/GremiosGUI/esquemas/"), false));
        } else if (h.selected == null) {
            List<Schem> list = new ArrayList<>();
            for (Schem s : all) if (s.cat.equals(h.cat)) list.add(s);
            for (int i = 0; i < list.size() && i < GRID.length; i++) {
                Schem s = list.get(i);
                h.inv.setItem(GRID[i], item(SchemManager.iconOf(s.cat), "§6" + s.name, List.of("§7" + s.w + "×" + s.h + "×" + s.l + " §8| §7" + s.solid + " bloques", "", "§eClic: §felegir"), false));
                h.slotSchem.put(GRID[i], s.id);
            }
            h.inv.setItem(45, item(Material.ARROW, "§7« Volver", List.of(), false));
        }
        boolean can = sm.canUndo(p);
        h.inv.setItem(49, item(can ? Material.RED_DYE : Material.GRAY_DYE, "§cDeshacer último pegado", List.of(can ? "§eClic: §fdeshacer" : "§8Nada que deshacer"), can));
        h.inv.setItem(53, item(Material.BARRIER, "§cCerrar", List.of(), false));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != h.inv) return;
        if (!p.hasPermission("gremios.admin")) return;
        int s = e.getRawSlot();
        if (s == 53) {
            p.closeInventory();
            return;
        }
        if (s == 49) {
            plugin.schems.undo(p);
            p.closeInventory();
            return;
        }
        if (h.selected != null) {
            switch (s) {
                case 20 -> h.rot = (h.rot + 1) % 4;
                case 22 -> h.skipAir = !h.skipAir;
                case 24 -> h.select = !h.select;
                case 45 -> h.selected = null;
                case 31 -> {
                    Schem sc = plugin.schems.find(h.selected);
                    if (sc == null) return;
                    p.closeInventory();
                    plugin.schems.place(p, sc, p.getLocation(), h.rot * 90, h.skipAir, h.select, null);
                    return;
                }
                default -> {
                    return;
                }
            }
            draw(h, p);
            return;
        }
        if (s == 45) {
            if (h.cat != null) h.cat = null;
            else {
                int n = plugin.schems.reload();
                Msg.to(p, "§aCarpeta recargada: §f" + n + " §aesquemas.");
            }
            draw(h, p);
            return;
        }
        if (h.slotCat.containsKey(s)) {
            h.cat = h.slotCat.get(s);
            draw(h, p);
        } else if (h.slotSchem.containsKey(s)) {
            h.selected = h.slotSchem.get(s);
            draw(h, p);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}
