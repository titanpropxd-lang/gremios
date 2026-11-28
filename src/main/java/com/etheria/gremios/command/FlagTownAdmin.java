package com.etheria.gremios.command;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.FlagManager;
import com.etheria.gremios.manager.FlagManager.Flag;
import com.etheria.gremios.manager.TownManager.Town;
import com.etheria.gremios.manager.TownManager.War;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.util.Msg;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.Locale;

/** /gremioadmin bandera ... y /gremioadmin pueblo ... */
public class FlagTownAdmin {
    private final GremiosPlugin plugin;

    public FlagTownAdmin(GremiosPlugin plugin) {
        this.plugin = plugin;
    }

    private static String join(String[] a, int from) {
        return from >= a.length ? "" : String.join(" ", Arrays.copyOfRange(a, from, a.length));
    }

    public void flag(CommandSender s, String[] a) {
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "lista";
        FlagManager fm = plugin.flags;
        Player p = s instanceof Player pl ? pl : null;
        switch (sub) {
            case "crear" -> {
                if (p == null || a.length < 3) {
                    s.sendMessage("§e/gremioadmin bandera crear <id> [nombre...] §7(en el punto donde estás)");
                    return;
                }
                String err = fm.create(a[2], a.length > 3 ? join(a, 3) : a[2], p.getLocation());
                s.sendMessage(err == null ? "§aBandera creada: §f" + a[2] + "§a. Ajusta con §f/gremioadmin bandera set " + a[2] + " <radio|precio|captura|horas|monedas> <n>" : "§c" + err);
            }
            case "borrar", "eliminar" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null) s.sendMessage("§c/gremioadmin bandera borrar <id>");
                else {
                    fm.delete(f);
                    s.sendMessage("§7Bandera borrada.");
                }
            }
            case "lista" -> {
                if (fm.all().isEmpty()) s.sendMessage("§7No hay banderas. Crea una con /gremioadmin bandera crear <id>");
                for (Flag f : fm.all()) {
                    Guild g = fm.ownerOf(f);
                    s.sendMessage("§6" + f.id + " §7— §f" + f.name + " §7— r" + f.radius + " — " + (g == null ? "§aneutral §7(" + Msg.num(f.price) + ")" : "§6" + g.name) + " §7— " + fm.statusOf(f));
                }
            }
            case "info" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null) {
                    s.sendMessage("§c/gremioadmin bandera info <id>");
                    return;
                }
                Guild g = fm.ownerOf(f);
                s.sendMessage("§6⚑ " + f.name + " §7(" + f.id + ") " + f.world + " " + (int) f.x + "," + (int) f.y + "," + (int) f.z);
                s.sendMessage("§7Radio §f" + f.radius + " §7| precio §e" + Msg.num(f.price) + " §7| captura §f" + f.captureSeconds + "s");
                s.sendMessage("§7Mantenimiento cada §f" + f.upkeepHours + "h§7: " + fm.upkeepText(f));
                s.sendMessage("§7Dueño: " + (g == null ? "§aneutral" : "§6" + g.name) + " §7— " + fm.statusOf(f));
            }
            case "set" -> {
                Flag f = a.length > 4 ? fm.get(a[2]) : null;
                if (f == null) {
                    s.sendMessage("§c/gremioadmin bandera set <id> <nombre|radio|precio|captura|horas|monedas> <valor>");
                    return;
                }
                String err = fm.setField(f, a[3], join(a, 4));
                s.sendMessage(err == null ? "§aActualizado." : "§c" + err);
            }
            case "item" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null || p == null) {
                    s.sendMessage("§c/gremioadmin bandera item <id> §7(con el recurso y la cantidad en la mano)");
                    return;
                }
                String err = fm.addUpkeepItem(f, p.getInventory().getItemInMainHand());
                s.sendMessage(err == null ? "§aRecurso de mantenimiento añadido." : "§c" + err);
            }
            case "limpiaritems" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null) s.sendMessage("§c/gremioadmin bandera limpiaritems <id>");
                else {
                    fm.clearUpkeepItems(f);
                    s.sendMessage("§7Mantenimiento solo en monedas.");
                }
            }
            case "neutral" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null) s.sendMessage("§c/gremioadmin bandera neutral <id>");
                else {
                    fm.setNeutral(f);
                    s.sendMessage("§7Ahora es neutral.");
                }
            }
            case "dar" -> {
                Flag f = a.length > 3 ? fm.get(a[2]) : null;
                Guild g = a.length > 3 ? plugin.guilds.byName(join(a, 3)) : null;
                if (f == null || g == null) s.sendMessage("§c/gremioadmin bandera dar <id> <gremio>");
                else {
                    fm.give(f, g);
                    s.sendMessage("§aEntregada a " + g.name + ".");
                }
            }
            case "tp" -> {
                Flag f = a.length > 2 ? fm.get(a[2]) : null;
                if (f == null || p == null || org.bukkit.Bukkit.getWorld(f.world) == null) s.sendMessage("§c/gremioadmin bandera tp <id>");
                else p.teleport(new Location(org.bukkit.Bukkit.getWorld(f.world), f.x, f.y + 1, f.z));
            }
            case "ranking" -> {
                int i = 1;
                for (FlagManager.Domain d : fm.ranking())
                    s.sendMessage("§6#" + i++ + " §f" + d.guild.name + " §7— §e" + (int) d.total() + " §7bloques² (" + d.count + " banderas)");
            }
            default -> s.sendMessage("§e/gremioadmin bandera <crear|borrar|lista|info|set|item|limpiaritems|neutral|dar|tp|ranking>");
        }
    }

    private String faction(String name) {
        Guild g = plugin.guilds.byName(name);
        if (g != null) return "G:" + g.id;
        Town t = plugin.towns.byName(name);
        return t == null ? null : "T:" + t.id;
    }

    public void town(CommandSender s, String[] a) {
        String sub = a.length > 1 ? a[1].toLowerCase(Locale.ROOT) : "lista";
        var tm = plugin.towns;
        switch (sub) {
            case "lista" -> {
                if (tm.all().isEmpty()) s.sendMessage("§7No hay pueblos.");
                for (Town t : tm.all()) {
                    Guild l = tm.lordOf(t);
                    s.sendMessage("§6" + t.id + " §7— §f" + t.name + " §7— " + t.members.size() + " miembros — tesoro " + Msg.num(t.treasury) + " — " + (l == null ? "§aindependiente" : "§6vasallo de " + l.name));
                }
            }
            case "info" -> {
                Town t = a.length > 2 ? tm.byName(join(a, 2)) : null;
                if (t == null) s.sendMessage("§c/gremioadmin pueblo info <nombre>");
                else {
                    s.sendMessage("§6" + t.name + " §7(" + t.id + ") " + t.world + " " + t.bx + "," + t.by + "," + t.bz);
                    s.sendMessage("§7Miembros: §f" + String.join(", ", t.members.values()));
                    for (War w : tm.warsOf("T:" + t.id)) s.sendMessage("§c⚔ " + tm.factionName(w.a) + " vs " + tm.factionName(w.b));
                }
            }
            case "borrar" -> {
                Town t = a.length > 2 ? tm.byName(join(a, 2)) : null;
                if (t == null) s.sendMessage("§c/gremioadmin pueblo borrar <nombre>");
                else {
                    tm.dissolve(t, "Lo decide un admin.");
                    s.sendMessage("§7Pueblo disuelto.");
                }
            }
            case "vasallo" -> {
                Town t = a.length > 3 ? tm.byName(a[2]) : null;
                Guild g = a.length > 3 ? plugin.guilds.byName(join(a, 3)) : null;
                if (t == null || g == null) s.sendMessage("§c/gremioadmin pueblo vasallo <pueblo> <gremio> §7(usa guiones bajos si el pueblo tiene espacios: o su id)");
                else {
                    tm.adminSetVassal(t, g);
                    s.sendMessage("§aHecho.");
                }
            }
            case "liberar" -> {
                Town t = a.length > 2 ? tm.byName(join(a, 2)) : null;
                if (t == null) s.sendMessage("§c/gremioadmin pueblo liberar <pueblo>");
                else tm.release(t, t.name + " queda libre por decisión de un admin.");
            }
            case "tesoro" -> {
                Town t = a.length > 3 ? tm.byName(a[2]) : null;
                if (t == null) s.sendMessage("§c/gremioadmin pueblo tesoro <id-pueblo> <cantidad>");
                else {
                    try {
                        t.treasury = Math.max(0, Long.parseLong(a[3]));
                        tm.save();
                        s.sendMessage("§aTesoro fijado.");
                    } catch (NumberFormatException e) {
                        s.sendMessage("§cNúmero no válido.");
                    }
                }
            }
            case "guerra", "paz" -> {
                // /gremioadmin pueblo guerra <idA> <idB>   (ids de pueblo o nombres de gremio con _ en vez de espacios)
                if (a.length < 4) {
                    s.sendMessage("§c/gremioadmin pueblo " + sub + " <A> <B> §7(nombre o id; usa _ en lugar de espacios)");
                    return;
                }
                String fa = faction(a[2].replace('_', ' ')), fb = faction(a[3].replace('_', ' '));
                if (fa == null) fa = faction(a[2]);
                if (fb == null) fb = faction(a[3]);
                if (fa == null || fb == null) {
                    s.sendMessage("§cNo encuentro alguno de los dos bandos.");
                    return;
                }
                String err = sub.equals("guerra") ? tm.startWar(fa, fb, true) : tm.endWar(fa, fb);
                s.sendMessage(err == null ? "§aHecho." : "§c" + err);
            }
            default -> s.sendMessage("§e/gremioadmin pueblo <lista|info|borrar|vasallo|liberar|tesoro|guerra|paz>");
        }
    }
}
