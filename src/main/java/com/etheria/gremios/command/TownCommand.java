package com.etheria.gremios.command;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.manager.TownManager.Town;
import com.etheria.gremios.manager.TownManager.War;
import com.etheria.gremios.model.Guild;
import com.etheria.gremios.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** /pueblo: refugios para jugadores sin gremio + acciones de los gremios sobre pueblos. */
public class TownCommand implements CommandExecutor, TabCompleter {
    private final GremiosPlugin plugin;

    public TownCommand(GremiosPlugin plugin) {
        this.plugin = plugin;
    }

    private static String join(String[] a, int from) {
        return String.join(" ", Arrays.copyOfRange(a, from, a.length));
    }

    private void res(Player p, String err) {
        Msg.to(p, err == null ? "§aHecho." : "§c" + err);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] a) {
        if (!(s instanceof Player p)) {
            Msg.to(s, "Solo jugadores.");
            return true;
        }
        if (!plugin.towns.enabled()) {
            Msg.to(p, "§cLos pueblos están desactivados.");
            return true;
        }
        String sub = a.length == 0 ? "menu" : a[0].toLowerCase(Locale.ROOT);
        Town mine = plugin.towns.of(p.getUniqueId());
        Guild g = plugin.guilds.of(p);
        switch (sub) {
            case "menu", "info" -> {
                Town t = a.length > 1 ? plugin.towns.byName(join(a, 1)) : mine;
                if (t == null) help(p);
                else plugin.townGui.open(p, t);
            }
            case "campana" -> {
                String e = plugin.towns.giveBell(p);
                res(p, e);
                if (e == null) Msg.to(p, "§7Colócala donde quieras fundar el pueblo (radio de protección: §f" + plugin.towns.radius() + "§7).");
            }
            case "lista" -> {
                Msg.to(p, "§6Pueblos (" + plugin.towns.all().size() + "):");
                for (Town t : plugin.towns.all()) {
                    Guild l = plugin.towns.lordOf(t);
                    Msg.raw(p, " §e" + t.name + " §8| §7" + t.members.size() + " miembros §8| " + (l == null ? "§aindependiente" : "§6vasallo de " + l.name));
                }
            }
            case "invitar" -> {
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : null;
                if (t == null) Msg.to(p, "§cUso: /pueblo invitar <jugador en línea>");
                else res(p, plugin.towns.invite(p, t));
            }
            case "aceptar" -> res(p, plugin.towns.acceptInvite(p));
            case "salir" -> res(p, plugin.towns.leave(p));
            case "expulsar" -> res(p, a.length > 1 ? plugin.towns.kick(p, a[1]) : "Uso: /pueblo expulsar <nombre>");
            case "lider" -> res(p, a.length > 1 ? plugin.towns.setLeader(p, a[1]) : "Uso: /pueblo lider <nombre>");
            case "nombre" -> res(p, a.length > 1 ? plugin.towns.rename(p, join(a, 1)) : "Uso: /pueblo nombre <texto>");
            case "depositar" -> {
                try {
                    res(p, a.length > 1 ? plugin.towns.deposit(p, Long.parseLong(a[1])) : "Uso: /pueblo depositar <cantidad>");
                } catch (NumberFormatException e) {
                    Msg.to(p, "§cCantidad no válida.");
                }
            }
            case "aportar" -> res(p, plugin.towns.contribute(p));
            case "mantenimiento", "mant" -> {
                if (mine == null) Msg.to(p, "§cNo estás en un pueblo.");
                else {
                    Msg.raw(p, plugin.towns.upkeepText(mine));
                    Msg.raw(p, "§7Tesoro: §f" + Msg.num(mine.treasury) + " §7| Próximo pago en §f" + Msg.dur(Math.max(0, mine.upkeepDue - System.currentTimeMillis())));
                    String miss = plugin.towns.upkeepMissing(mine);
                    Msg.raw(p, miss.isEmpty() ? "§aTodo listo para el próximo pago." : "§cFalta: §f" + miss);
                    Msg.raw(p, "§7Pon monedas con §f/pueblo depositar <n>§7 y recursos con §f/pueblo aportar§7 (con el objeto en la mano).");
                }
            }
            case "disolver" -> {
                if (mine == null || !p.getUniqueId().equals(mine.leader)) Msg.to(p, "§cSolo el líder del pueblo.");
                else {
                    String err = plugin.towns.removeByLeader(p, mine, false);
                    if (err != null) Msg.to(p, "§c" + err);
                }
            }
            case "vasallaje" -> {
                if (a.length < 2 || !(a[1].equalsIgnoreCase("aceptar") || a[1].equalsIgnoreCase("rechazar"))) {
                    Msg.to(p, "§cUso: /pueblo vasallaje <aceptar|rechazar> [gremio]");
                } else res(p, plugin.towns.answer(p, a[1].equalsIgnoreCase("aceptar"), a.length > 2 ? join(a, 2) : null));
            }
            case "ofrecer" -> {
                Town t = a.length > 1 ? plugin.towns.byName(join(a, 1)) : null;
                if (g == null) Msg.to(p, "§cNecesitas un gremio.");
                else if (t == null) Msg.to(p, "§cUso: /pueblo ofrecer <pueblo>");
                else res(p, plugin.towns.offerVassal(p, g, t));
            }
            case "liberar" -> {
                Town t = a.length > 1 ? plugin.towns.byName(join(a, 1)) : null;
                if (t == null) Msg.to(p, "§cUso: /pueblo liberar <pueblo>");
                else res(p, plugin.towns.free(p, t));
            }
            case "guerra" -> {
                if (a.length < 2) {
                    Msg.to(p, "§cUso: /pueblo guerra <pueblo | gremio señor>");
                } else if (g != null) {
                    Town t = plugin.towns.byName(join(a, 1));
                    res(p, t == null ? "No encuentro ese pueblo." : plugin.towns.declareGuildOnTown(p, g, t));
                } else res(p, plugin.towns.declareTown(p, join(a, 1)));
            }
            case "guerras" -> {
                List<War> l = new ArrayList<>(plugin.towns.allWars());
                if (l.isEmpty()) Msg.to(p, "§7No hay guerras de pueblos activas.");
                for (War w : l)
                    Msg.raw(p, " §c⚔ §f" + plugin.towns.factionName(w.a) + " §7vs §f" + plugin.towns.factionName(w.b) + " §8| §7bajas " + w.scoreA + "-" + w.scoreB
                            + " §8| §7termina en " + Msg.dur(Math.max(0, w.end - System.currentTimeMillis())));
            }
            default -> help(p);
        }
        return true;
    }

    private void help(Player p) {
        Msg.raw(p, "§6§lPueblos §7(para jugadores sin gremio)");
        Msg.raw(p, "§e/pueblo campana §7- consigue la campana para fundar uno");
        Msg.raw(p, "§e/pueblo info [nombre] §7| §e/pueblo lista §7| §e/pueblo guerras");
        Msg.raw(p, "§e/pueblo invitar|aceptar|salir|expulsar|lider|nombre|depositar|disolver");
        Msg.raw(p, "§e/pueblo mantenimiento §7- qué pide el pueblo | §e/pueblo aportar §7- da el recurso de tu mano");
        Msg.raw(p, "§e/pueblo vasallaje <aceptar|rechazar> §7- ofertas de un gremio");
        Msg.raw(p, "§e/pueblo guerra <pueblo> §7- (gremio o pueblo) | §e/pueblo ofrecer|liberar <pueblo> §7(gremio)");
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) {
            for (String x : List.of("campana", "info", "lista", "guerras", "invitar", "aceptar", "salir", "expulsar", "lider", "nombre", "depositar", "aportar", "mantenimiento", "disolver", "vasallaje", "ofrecer", "liberar", "guerra"))
                if (x.startsWith(a[0].toLowerCase(Locale.ROOT))) out.add(x);
        } else if (a.length == 2 && List.of("info", "ofrecer", "liberar", "guerra").contains(a[0].toLowerCase(Locale.ROOT))) {
            for (Town t : plugin.towns.all()) if (t.name.toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(t.name);
        } else if (a.length == 2 && a[0].equalsIgnoreCase("vasallaje")) {
            out.add("aceptar");
            out.add("rechazar");
        } else if (a.length == 2 && List.of("invitar", "expulsar", "lider").contains(a[0].toLowerCase(Locale.ROOT))) {
            for (Player p : Bukkit.getOnlinePlayers()) if (p.getName().toLowerCase(Locale.ROOT).startsWith(a[1].toLowerCase(Locale.ROOT))) out.add(p.getName());
        }
        return out;
    }
}
