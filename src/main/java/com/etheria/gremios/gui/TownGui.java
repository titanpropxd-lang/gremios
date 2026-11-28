package com.etheria.gremios.gui;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.TownManager;
import com.etheria.gremios.manager.TownManager.Town;
import com.etheria.gremios.manager.TownManager.War;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.model.Rank;
import com.etheria.gremios.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Menú de un pueblo (clic derecho en su campana). */
public class TownGui implements Listener {
    private static final class Holder implements InventoryHolder {
        Inventory inv;
        Town town;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private final GremiosPlugin plugin;

    public TownGui(GremiosPlugin plugin) {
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

    public void open(Player p, Town t) {
        Holder h = new Holder();
        h.town = t;
        h.inv = Bukkit.createInventory(h, 27, "§8🔔 §6" + t.name);
        draw(h, p);
        p.openInventory(h.inv);
    }

    private boolean officer(Player p, Guild g) {
        Rank r = g == null ? null : g.rankOf(p.getUniqueId());
        return r != null && r.atLeast(Rank.MARISCAL);
    }

    private void draw(Holder h, Player p) {
        h.inv.clear();
        Town t = h.town;
        TownManager tm = plugin.towns;
        Guild lord = tm.lordOf(t);
        Guild mine = plugin.guilds.of(p);
        List<String> info = new ArrayList<>();
        info.add("§7Líder: §f" + (t.leader == null ? "?" : t.members.getOrDefault(t.leader, "?")));
        info.add("§7Miembros: §f" + t.members.size() + "§7/§f" + plugin.getConfig().getInt("pueblos.max-miembros", 10));
        info.add("§7Tesoro: §e" + Msg.num(t.treasury));
        info.add("§7Estado: " + (lord == null ? "§aIndependiente" : "§6Vasallo de " + lord.name));
        if (lord != null) {
            info.add("§7Tributo: §e" + Msg.num(tm.tribute()) + " §7cada §f" + plugin.getConfig().getInt("pueblos.tributo-horas", 24) + " h");
            info.add("§7Próximo pago en: §f" + Msg.dur(Math.max(0, t.nextTribute - System.currentTimeMillis())));
            if (tm.delinquent(t)) info.add("§c⚠ En mora: su señor puede declararle guerra.");
        }
        for (War w : tm.warsOf("T:" + t.id)) {
            String other = w.other("T:" + t.id);
            info.add("§c⚔ Guerra con §f" + tm.factionName(other) + " §7(" + Msg.dur(Math.max(0, w.end - System.currentTimeMillis())) + ")");
        }
        h.inv.setItem(11, item(Material.BELL, "§6🔔 §f" + t.name, info));

        // ofertas de vasallaje (solo el líder del pueblo)
        boolean leader = p.getUniqueId().equals(t.leader);
        List<TownManager.Proposal> props = tm.proposalsFor(t);
        if (leader && !props.isEmpty()) {
            Guild g = plugin.guilds.byId(props.get(0).guildId);
            List<String> l = new ArrayList<>();
            l.add("§7Os ofrecen protección a cambio de §e" + Msg.num(tm.tribute()) + " §7de tributo");
            l.add("§7cada §f" + plugin.getConfig().getInt("pueblos.tributo-horas", 24) + " h§7.");
            l.add("§7Si rechazáis, ese gremio podrá atacaros.");
            l.add("");
            l.add("§aClic izquierdo: §faceptar");
            l.add("§cClic derecho: §frechazar");
            h.inv.setItem(13, item(Material.GOLDEN_HELMET, "§6👑 Oferta de §f" + (g == null ? "?" : g.name), l));
        }

        // acciones del gremio visitante
        if (officer(p, mine)) {
            if (t.lord == null) {
                h.inv.setItem(15, item(Material.WRITABLE_BOOK, "§6Ofrecer vasallaje",
                        List.of("§7Protección a cambio de tributo.", "§7Si lo rechazan, podréis declararles guerra.", "", "§eClic: §fofrecer")));
                h.inv.setItem(16, item(Material.IRON_SWORD, "§cDeclarar guerra", List.of("§7Capturad su campana (§f" + plugin.getConfig().getInt("pueblos.captura-segundos", 120) + " s§7)", "§7o ganad por bajas.", "", "§eClic: §fdeclarar")));
            } else if (mine.id.equals(t.lord)) {
                h.inv.setItem(15, item(Material.WHITE_BANNER, "§aLiberar vasallo", List.of("§eClic: §fliberar")));
                if (tm.delinquent(t))
                    h.inv.setItem(16, item(Material.IRON_SWORD, "§cDeclarar guerra §7(en mora)", List.of("§eClic: §fdeclarar")));
            }
        }
        List<String> mem = new ArrayList<>();
        for (Map.Entry<UUID, String> en : t.members.entrySet()) mem.add((en.getKey().equals(t.leader) ? "§6★ " : "§7• ") + "§f" + en.getValue());
        h.inv.setItem(14, item(Material.PLAYER_HEAD, "§7Miembros", mem));
        if (t.has(p.getUniqueId()))
            h.inv.setItem(20, item(Material.GOLD_INGOT, "§eDepositar al tesoro", List.of("§7Con §f/pueblo depositar <cantidad>§7.", "§7Sirve para pagar el tributo.")));
        h.inv.setItem(22, item(Material.BARRIER, "§cCerrar", List.of()));
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || e.getClickedInventory() != h.inv) return;
        Town t = h.town;
        Guild mine = plugin.guilds.of(p);
        int s = e.getRawSlot();
        String err = null;
        boolean did = true;
        if (s == 22) {
            p.closeInventory();
            return;
        } else if (s == 13) {
            err = plugin.towns.answer(p, e.getClick() == ClickType.LEFT || e.getClick() == ClickType.SHIFT_LEFT, null);
        } else if (s == 15 && mine != null) {
            err = t.lord == null ? plugin.towns.offerVassal(p, mine, t) : plugin.towns.free(p, t);
        } else if (s == 16 && mine != null) {
            err = plugin.towns.declareGuildOnTown(p, mine, t);
        } else did = false;
        if (did) {
            Msg.to(p, err == null ? "§aHecho." : "§c" + err);
            draw(h, p);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
}
