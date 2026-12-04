package com.etheria.gremios.manager;

import com.etheria.gremios.GremiosPlugin;
import com.etheria.gremios.util.Msg;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.MultipleFacing;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.Rail;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.type.Wall;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.zip.GZIPInputStream;

/**
 * Colocador de esquemas .schem (formato Sponge v2/v3 de WorldEdit) SIN depender de WorldEdit.
 * Lee los archivos de plugins/GremiosGUI/esquemas/, los pega por lotes (sin lag) con rotación,
 * guarda un historial para deshacer y puede dejar la región seleccionada con la varita de territorios.
 */
public class SchemManager {
    public static final class Schem {
        public final String id;      // ruta relativa sin extensión, p. ej. "koth/koth_fuerte_colina"
        public final String cat;
        public final String name;
        public int w, h, l;
        public int ox, oy, oz;       // offset (min - origen)
        public String[] palette;
        public int[] data;
        public long solid;
        public File file;

        Schem(String id) {
            this.id = id;
            int i = id.lastIndexOf('/');
            this.cat = i < 0 ? "otros" : id.substring(0, i);
            this.name = i < 0 ? id : id.substring(i + 1);
        }
    }

    private record Undo(String world, int[] xyz, BlockData[] old, int n) {
    }

    private final GremiosPlugin plugin;
    private final File dir;
    private final Map<String, Schem> schems = new LinkedHashMap<>();
    private final Map<UUID, Deque<Undo>> history = new HashMap<>();
    private boolean busy;

    public SchemManager(GremiosPlugin plugin) {
        this.plugin = plugin;
        this.dir = new File(plugin.getDataFolder(), "esquemas");
        dir.mkdirs();
        extractBundled();
        reload();
    }

    public boolean busy() {
        return busy;
    }

    public File folder() {
        return dir;
    }

    // ------------------------------------------------------------------ archivos

    /** Copia los esquemas incluidos en el jar la primera vez (nunca pisa los que ya existan). */
    private void extractBundled() {
        try (InputStream in = plugin.getResource("esquemas/index.txt")) {
            if (in == null) return;
            String idx = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : idx.split("\\R")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                File out = new File(dir, line);
                if (out.exists()) continue;
                try (InputStream r = plugin.getResource("esquemas/" + line)) {
                    if (r == null) continue;
                    out.getParentFile().mkdirs();
                    Files.write(out.toPath(), r.readAllBytes());
                }
            }
        } catch (IOException e) {
            plugin.getLogger().warning("No se pudieron extraer los esquemas incluidos: " + e.getMessage());
        }
    }

    public int reload() {
        schems.clear();
        List<File> files = new ArrayList<>();
        collect(dir, files);
        files.sort(Comparator.comparing(File::getPath));
        for (File f : files) {
            String rel = dir.toPath().relativize(f.toPath()).toString().replace('\\', '/');
            rel = rel.substring(0, rel.length() - ".schem".length());
            Schem s = new Schem(rel.toLowerCase(Locale.ROOT));
            try {
                read(f, s);
                s.file = f;
                schems.put(s.id, s);
            } catch (Exception e) {
                plugin.getLogger().warning("Esquema inválido " + f.getName() + ": " + e.getMessage());
            }
        }
        return schems.size();
    }

    private void collect(File d, List<File> out) {
        File[] fs = d.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) collect(f, out);
            else if (f.getName().toLowerCase(Locale.ROOT).endsWith(".schem")) out.add(f);
        }
    }

    public List<Schem> all() {
        return new ArrayList<>(schems.values());
    }

    public List<String> ids() {
        return new ArrayList<>(schems.keySet());
    }

    /** Busca por id completo ("koth/koth_fuerte_colina") o por nombre suelto. */
    public Schem find(String q) {
        if (q == null) return null;
        q = q.toLowerCase(Locale.ROOT).replace(".schem", "");
        Schem s = schems.get(q);
        if (s != null) return s;
        Schem hit = null;
        for (Schem x : schems.values()) {
            if (x.name.equals(q)) return x;
            if (x.name.contains(q) || x.id.contains(q)) {
                if (hit != null) return null; // ambiguo
                hit = x;
            }
        }
        return hit;
    }

    // ------------------------------------------------------------------ lectura NBT

    private static Object readTag(DataInputStream in, int type) throws IOException {
        switch (type) {
            case 1:
                return in.readByte();
            case 2:
                return in.readShort();
            case 3:
                return in.readInt();
            case 4:
                return in.readLong();
            case 5:
                return in.readFloat();
            case 6:
                return in.readDouble();
            case 7: {
                byte[] b = new byte[in.readInt()];
                in.readFully(b);
                return b;
            }
            case 8:
                return in.readUTF();
            case 9: {
                int t = in.readByte();
                int n = in.readInt();
                List<Object> l = new ArrayList<>();
                for (int i = 0; i < n; i++) l.add(readTag(in, t));
                return l;
            }
            case 10: {
                Map<String, Object> m = new HashMap<>();
                while (true) {
                    int t = in.readByte();
                    if (t == 0) return m;
                    String k = in.readUTF();
                    m.put(k, readTag(in, t));
                }
            }
            case 11: {
                int[] a = new int[in.readInt()];
                for (int i = 0; i < a.length; i++) a[i] = in.readInt();
                return a;
            }
            case 12: {
                long[] a = new long[in.readInt()];
                for (int i = 0; i < a.length; i++) a[i] = in.readLong();
                return a;
            }
            default:
                throw new IOException("Tag NBT desconocido " + type);
        }
    }

    private static int num(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }

    @SuppressWarnings("unchecked")
    private void read(File f, Schem s) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(new FileInputStream(f))))) {
            int t = in.readByte();
            in.readUTF();
            Map<String, Object> root = (Map<String, Object>) readTag(in, t);
            if (root.get("Schematic") instanceof Map<?, ?> inner) root = (Map<String, Object>) inner; // v3
            int version = num(root.get("Version"));
            s.w = num(root.get("Width"));
            s.h = num(root.get("Height"));
            s.l = num(root.get("Length"));
            if (s.w <= 0 || s.h <= 0 || s.l <= 0) throw new IOException("tamaño inválido");
            if ((long) s.w * s.h * s.l > 40_000_000L) throw new IOException("demasiado grande");
            if (root.get("Offset") instanceof int[] off && off.length >= 3) {
                s.ox = off[0];
                s.oy = off[1];
                s.oz = off[2];
            }
            Map<String, Object> pal;
            byte[] bd;
            if (version >= 3) {
                Map<String, Object> blocks = (Map<String, Object>) root.get("Blocks");
                pal = (Map<String, Object>) blocks.get("Palette");
                bd = (byte[]) blocks.get("Data");
            } else {
                pal = (Map<String, Object>) root.get("Palette");
                bd = (byte[]) root.get("BlockData");
            }
            if (pal == null || bd == null) throw new IOException("faltan Palette/BlockData");
            int max = 0;
            for (Object v : pal.values()) max = Math.max(max, num(v));
            s.palette = new String[max + 1];
            for (var e : pal.entrySet()) s.palette[num(e.getValue())] = e.getKey();
            int total = s.w * s.h * s.l;
            s.data = new int[total];
            int p = 0;
            for (int i = 0; i < total; i++) {
                int v = 0, sh = 0;
                while (true) {
                    if (p >= bd.length) throw new IOException("BlockData truncado");
                    int b = bd[p++];
                    v |= (b & 0x7f) << sh;
                    sh += 7;
                    if ((b & 0x80) == 0) break;
                }
                s.data[i] = v;
            }
            long solid = 0;
            for (int v : s.data) {
                String n = v < s.palette.length ? s.palette[v] : null;
                if (n != null && !isAir(n)) solid++;
            }
            s.solid = solid;
        }
    }

    private static boolean isAir(String n) {
        return n.startsWith("minecraft:air") || n.startsWith("minecraft:cave_air") || n.startsWith("minecraft:void_air");
    }

    // ------------------------------------------------------------------ rotación de BlockData

    private static final BlockFace[] ROT16 = {BlockFace.NORTH, BlockFace.NORTH_NORTH_EAST, BlockFace.NORTH_EAST, BlockFace.EAST_NORTH_EAST,
            BlockFace.EAST, BlockFace.EAST_SOUTH_EAST, BlockFace.SOUTH_EAST, BlockFace.SOUTH_SOUTH_EAST, BlockFace.SOUTH, BlockFace.SOUTH_SOUTH_WEST,
            BlockFace.SOUTH_WEST, BlockFace.WEST_SOUTH_WEST, BlockFace.WEST, BlockFace.WEST_NORTH_WEST, BlockFace.NORTH_WEST, BlockFace.NORTH_NORTH_WEST};

    private static BlockFace cw(BlockFace f) {
        switch (f) {
            case NORTH:
                return BlockFace.EAST;
            case EAST:
                return BlockFace.SOUTH;
            case SOUTH:
                return BlockFace.WEST;
            case WEST:
                return BlockFace.NORTH;
            default:
                return f;
        }
    }

    private static BlockData rotate90(BlockData d) {
        d = d.clone();
        if (d instanceof Directional dir) {
            BlockFace f = dir.getFacing();
            BlockFace n = cw(f);
            if (n != f && dir.getFaces().contains(n)) dir.setFacing(n);
        }
        if (d instanceof Rotatable r) {
            BlockFace f = r.getRotation();
            for (int i = 0; i < ROT16.length; i++) {
                if (ROT16[i] == f) {
                    r.setRotation(ROT16[(i + 4) % 16]);
                    break;
                }
            }
        }
        if (d instanceof Orientable o) {
            if (o.getAxis() == Axis.X) o.setAxis(Axis.Z);
            else if (o.getAxis() == Axis.Z) o.setAxis(Axis.X);
        }
        if (d instanceof Wall w) {
            Wall.Height n = w.getHeight(BlockFace.NORTH), e = w.getHeight(BlockFace.EAST), s = w.getHeight(BlockFace.SOUTH), ww = w.getHeight(BlockFace.WEST);
            w.setHeight(BlockFace.EAST, n);
            w.setHeight(BlockFace.SOUTH, e);
            w.setHeight(BlockFace.WEST, s);
            w.setHeight(BlockFace.NORTH, ww);
        } else if (d instanceof MultipleFacing m) {
            boolean n = m.hasFace(BlockFace.NORTH), e = m.hasFace(BlockFace.EAST), s = m.hasFace(BlockFace.SOUTH), ww = m.hasFace(BlockFace.WEST);
            Set<BlockFace> allowed = m.getAllowedFaces();
            if (allowed.contains(BlockFace.EAST)) m.setFace(BlockFace.EAST, n);
            if (allowed.contains(BlockFace.SOUTH)) m.setFace(BlockFace.SOUTH, e);
            if (allowed.contains(BlockFace.WEST)) m.setFace(BlockFace.WEST, s);
            if (allowed.contains(BlockFace.NORTH)) m.setFace(BlockFace.NORTH, ww);
        }
        if (d instanceof Rail r) {
            String sh = r.getShape().name();
            String ns = switch (sh) {
                case "NORTH_SOUTH" -> "EAST_WEST";
                case "EAST_WEST" -> "NORTH_SOUTH";
                case "ASCENDING_NORTH" -> "ASCENDING_EAST";
                case "ASCENDING_EAST" -> "ASCENDING_SOUTH";
                case "ASCENDING_SOUTH" -> "ASCENDING_WEST";
                case "ASCENDING_WEST" -> "ASCENDING_NORTH";
                default -> sh;
            };
            try {
                r.setShape(Rail.Shape.valueOf(ns));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return d;
    }

    private BlockData[] palette(Schem s, int rot, int[] bad) {
        BlockData[] out = new BlockData[s.palette.length];
        for (int i = 0; i < out.length; i++) {
            String n = s.palette[i];
            if (n == null) {
                out[i] = null;
                continue;
            }
            try {
                BlockData d = Bukkit.createBlockData(n);
                for (int k = 0; k < rot; k++) d = rotate90(d);
                out[i] = d;
            } catch (IllegalArgumentException ex) {
                bad[0]++;
                out[i] = null;
                plugin.getLogger().warning("Bloque desconocido en esquema " + s.id + ": " + n);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ ejecución por lotes

    private long budgetNanos() {
        return plugin.getConfig().getLong("esquemas.ms-por-tick", 25) * 1_000_000L;
    }

    private void batches(World w, Set<Long> chunks, int total, IntConsumer step, Consumer<Integer> progress, Runnable done) {
        List<int[]> list = new ArrayList<>();
        for (long k : chunks) list.add(new int[]{(int) (k >> 32), (int) k});
        CompletableFuture<?>[] fs = new CompletableFuture<?>[list.size()];
        for (int i = 0; i < fs.length; i++) {
            int[] c = list.get(i);
            fs[i] = w.getChunkAtAsync(c[0], c[1]).thenAccept(ch -> ch.addPluginChunkTicket(plugin));
        }
        CompletableFuture.allOf(fs).whenComplete((v, ex) -> Bukkit.getScheduler().runTask(plugin, () -> new BukkitRunnable() {
            int i = 0;
            int last = -1;

            @Override
            public void run() {
                long start = System.nanoTime();
                long budget = budgetNanos();
                while (i < total) {
                    step.accept(i++);
                    if ((i & 255) == 0 && System.nanoTime() - start > budget) break;
                }
                int pct = (int) (100L * i / Math.max(1, total));
                if (pct / 10 != last) {
                    last = pct / 10;
                    progress.accept(pct);
                }
                if (i >= total) {
                    cancel();
                    for (int[] c : list) if (w.isChunkLoaded(c[0], c[1])) w.getChunkAt(c[0], c[1]).removePluginChunkTicket(plugin);
                    done.run();
                }
            }
        }.runTaskTimer(plugin, 1L, 1L)));
    }

    /**
     * Pega un esquema. origin = punto donde el esquema tiene su origen (el centro a nivel del suelo en los de Gremios).
     */
    public void place(Player who, Schem s, Location origin, int rotDeg, boolean skipAir, boolean selectAfter, Runnable onDone) {
        place(who, s, origin, rotDeg, skipAir, selectAfter, plugin.getConfig().getBoolean("esquemas.autoconfigurar", true), onDone);
    }

    /** auto = al terminar crea sola la zona o el evento (KOTH, jefe, mina, tala, cantera, pesca) ya configurado. */
    public void place(Player who, Schem s, Location origin, int rotDeg, boolean skipAir, boolean selectAfter, boolean auto, Runnable onDone) {
        if (busy) {
            Msg.to(who, "§cYa hay un esquema pegándose, espera a que termine.");
            return;
        }
        final int rot = ((rotDeg / 90) % 4 + 4) % 4;
        final World w = origin.getWorld();
        final int bx = origin.getBlockX(), by = origin.getBlockY(), bz = origin.getBlockZ();
        int[] bad = {0};
        final BlockData[] pal = palette(s, rot, bad);
        // límites en mundo
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (int cx : new int[]{0, s.w - 1}) {
            for (int cz : new int[]{0, s.l - 1}) {
                int[] r = rotXZ(cx + s.ox, cz + s.oz, rot);
                minX = Math.min(minX, bx + r[0]);
                maxX = Math.max(maxX, bx + r[0]);
                minZ = Math.min(minZ, bz + r[1]);
                maxZ = Math.max(maxZ, bz + r[1]);
            }
        }
        final int minY = by + s.oy, maxY = by + s.oy + s.h - 1;
        if (minY < w.getMinHeight() || maxY >= w.getMaxHeight()) {
            Msg.to(who, "§cSe saldría del mundo en vertical (Y " + minY + " a " + maxY + "). Colócate a otra altura.");
            return;
        }
        Set<Long> chunks = new HashSet<>();
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) chunks.add(((long) cx << 32) | (cz & 0xffffffffL));
        final int total = s.data.length;
        final int[] uxyz = new int[total * 3];
        final BlockData[] uold = new BlockData[total];
        final int[] n = {0};
        busy = true;
        Msg.to(who, "§7Pegando §f" + s.name + " §7(" + s.w + "×" + s.h + "×" + s.l + ", giro " + rot * 90 + "°)…");
        final int fminX = minX, fmaxX = maxX, fminZ = minZ, fmaxZ = maxZ;
        batches(w, chunks, total, i -> {
            int pi = s.data[i];
            BlockData bd = pi < pal.length ? pal[pi] : null;
            if (bd == null) return;
            if (skipAir && bd.getMaterial().isAir()) return;
            int x = i % s.w, z = (i / s.w) % s.l, y = i / (s.w * s.l);
            int[] r = rotXZ(x + s.ox, z + s.oz, rot);
            int wx = bx + r[0], wy = by + s.oy + y, wz = bz + r[1];
            Block b = w.getBlockAt(wx, wy, wz);
            BlockData old = b.getBlockData();
            if (old.equals(bd)) return;
            uxyz[n[0] * 3] = wx;
            uxyz[n[0] * 3 + 1] = wy;
            uxyz[n[0] * 3 + 2] = wz;
            uold[n[0]] = old;
            n[0]++;
            b.setBlockData(bd, false);
        }, pct -> Msg.actionbar(who, "§6Pegando esquema… §f" + pct + "%"), () -> {
            busy = false;
            Deque<Undo> h = history.computeIfAbsent(who.getUniqueId(), k -> new ArrayDeque<>());
            h.push(new Undo(w.getName(), uxyz, uold, n[0]));
            while (h.size() > plugin.getConfig().getInt("esquemas.deshacer-maximo", 3)) h.removeLast();
            if (selectAfter && plugin.territories != null) {
                Location[] sel = plugin.territories.sel(who.getUniqueId());
                sel[0] = new Location(w, fminX, minY, fminZ);
                sel[1] = new Location(w, fmaxX, maxY, fmaxZ);
            }
            Msg.to(who, "§a✔ Esquema §f" + s.name + " §apegado: §f" + n[0] + " §abloques cambiados."
                    + (bad[0] > 0 ? " §e(" + bad[0] + " tipos de bloque desconocidos se omitieron, mira la consola)" : "")
                    + (selectAfter ? " §7Región seleccionada: ya puedes usar §f/gremioadmin zona area <id>§7 o §f/gremioadmin evento zona <id>§7." : ""));
            if (auto) {
                try {
                    autoSetup(who, s, w, origin, fminX, minY, fminZ, fmaxX, maxY, fmaxZ);
                } catch (Exception ex) {
                    Msg.to(who, "§cNo pude autoconfigurar: " + ex.getMessage() + " (puedes hacerlo a mano con la región seleccionada).");
                }
            }
            if (onDone != null) onDone.run();
        });
    }

    // ------------------------------------------------------------------ autoconfiguración

    private static String pretty(String name) {
        String n = name.contains("_") ? name.substring(name.indexOf('_') + 1) : name;
        StringBuilder sb = new StringBuilder();
        for (String part : n.split("_")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    private String freeId(String base, boolean zone) {
        String id = base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "_");
        if (id.length() > 20) id = id.substring(0, 20);
        String cur = id;
        int k = 2;
        while (zone ? plugin.zones.get(cur) != null : plugin.events.get(cur) != null) cur = id + "_" + k++;
        return cur;
    }

    private static boolean passable(Block b) {
        return b.isPassable() && !b.isLiquid();
    }

    /** Busca un punto de pie libre (suelo + 2 de aire) cerca del origen. */
    private Location safeSpot(World w, int bx, int by, int bz) {
        for (int r = 0; r <= 8; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int dy = 0; dy <= 3; dy++) {
                        Block f = w.getBlockAt(bx + dx, by + dy, bz + dz);
                        if (passable(f) && passable(f.getRelative(0, 1, 0)) && f.getRelative(0, -1, 0).getType().isSolid())
                            return new Location(w, bx + dx + 0.5, by + dy, bz + dz + 0.5);
                    }
                }
            }
        }
        return new Location(w, bx + 0.5, by, bz + 0.5);
    }

    private void produce(com.etheria.gremios.manager.ZoneManager.Zone z, Material m, int n) {
        plugin.zones.addProduce(z, new org.bukkit.inventory.ItemStack(m), n);
    }

    /** Crea la zona de recursos o el evento correspondiente a la estructura recién pegada. */
    private void autoSetup(Player who, Schem s, World w, Location origin, int x1, int y1, int z1, int x2, int y2, int z2) {
        Location a = new Location(w, x1, y1, z1), b = new Location(w, x2, y2, z2);
        String nm = pretty(s.name);
        String key = s.name.toLowerCase(Locale.ROOT);
        switch (s.cat) {
            case "bandera" -> {
                // la bandera queda en el centro de la estructura, sobre su base (el mástil está en el centro)
                String id = key.replaceAll("[^a-z0-9_\\-]", "_");
                if (id.length() > 20) id = id.substring(0, 20);
                String cur = id;
                int k = 2;
                while (plugin.flags.get(cur) != null) cur = id + "_" + k++;
                Location c = new Location(w, (x1 + x2) / 2, y1 + 1, (z1 + z2) / 2);
                String err = plugin.flags.create(cur, nm, c);
                if (err != null) {
                    Msg.to(who, "§c" + err);
                    return;
                }
                Msg.to(who, "§a✔ Bandera §f" + nm + " §acreada y lista (id §f" + cur + "§a). Los gremios ya pueden comprarla: §f/gremio banderas"
                        + " §7| ajustar: §f/gremioadmin bandera set " + cur + " radio|precio|captura|horas|monedas <valor>");
            }
            case "koth", "jefe" -> {
                boolean koth = s.cat.equals("koth");
                String id = freeId(s.name, false);
                String err = plugin.events.create(id, koth ? com.etheria.gremios.model.EventDef.Type.KOTH : com.etheria.gremios.model.EventDef.Type.JEFE, koth ? "KOTH " + nm : nm);
                if (err != null) {
                    Msg.to(who, "§c" + err);
                    return;
                }
                var d = plugin.events.get(id);
                plugin.events.setZone(d, a, b);
                if (koth) {
                    plugin.events.setField(d, "mantener", "300");
                    plugin.events.setField(d, "duracion", "30");
                    plugin.events.setField(d, "xp", "500");
                    plugin.events.setField(d, "coronas", "25");
                } else {
                    double hp = key.contains("foso") ? 4000 : key.contains("cripta") ? 3000 : key.contains("helado") ? 3500 : 2500;
                    plugin.events.setField(d, "jefe", String.valueOf(hp));
                    plugin.events.setField(d, "duracion", "20");
                    plugin.events.setField(d, "xp", "800");
                    plugin.events.setField(d, "coronas", "50");
                }
                Msg.to(who, "§a✔ Evento §f" + d.name + " §acreado y listo (id §f" + id + "§a). Iniciarlo: §f/gremioadmin evento iniciar " + id
                        + " §7| programarlo solo: §f/gremioadmin evento cada " + id + " <min>");
            }
            case "mina", "tala", "cantera", "pesca" -> {
                String kind = s.cat.toUpperCase(Locale.ROOT);
                String id = freeId(s.name, true);
                String err = plugin.zones.create(id, kind, nm);
                if (err != null) {
                    Msg.to(who, "§c" + err);
                    return;
                }
                var z = plugin.zones.get(id);
                plugin.zones.setArea(z, a, b);
                switch (s.cat) {
                    case "mina" -> {
                        produce(z, Material.COAL, 12);
                        produce(z, Material.IRON_INGOT, 6);
                        if (key.contains("enana")) produce(z, Material.GOLD_INGOT, 4);
                        if (key.contains("cristales")) {
                            produce(z, Material.AMETHYST_SHARD, 8);
                            produce(z, Material.LAPIS_LAZULI, 8);
                        }
                        if (key.contains("profunda")) {
                            produce(z, Material.REDSTONE, 12);
                            produce(z, Material.DIAMOND, 1);
                        }
                    }
                    case "tala" -> {
                        produce(z, key.contains("antigua") ? Material.DARK_OAK_LOG : Material.OAK_LOG, 16);
                        produce(z, Material.SPRUCE_LOG, 8);
                        produce(z, Material.STICK, 16);
                    }
                    case "cantera" -> {
                        Material m = key.contains("arenisca") ? Material.SANDSTONE : key.contains("granito") ? Material.GRANITE
                                : key.contains("marmol") ? Material.CALCITE : Material.COBBLESTONE;
                        produce(z, m, 32);
                        produce(z, Material.STONE, 16);
                    }
                    default -> {
                        produce(z, Material.COD, 12);
                        produce(z, Material.SALMON, 8);
                        if (key.contains("faro")) produce(z, Material.PRISMARINE_SHARD, 4);
                    }
                }
                plugin.zones.setField(z, "cada", "30");
                plugin.zones.setField(z, "capacidad", "8");
                plugin.zones.setField(z, "captura", "120");
                plugin.zones.setNpc(z, safeSpot(w, origin.getBlockX(), origin.getBlockY(), origin.getBlockZ()));
                Msg.to(who, "§a✔ Zona §f" + z.name + " §acreada y lista (id §f" + id + "§a): área, aldeano y recursos puestos. Ajustar: §f/gremioadmin zona menu");
            }
            default -> {
            }
        }
    }

    private static int[] rotXZ(int x, int z, int rot) {
        for (int k = 0; k < rot; k++) {
            int nx = -z, nz = x;
            x = nx;
            z = nz;
        }
        return new int[]{x, z};
    }

    public boolean canUndo(Player p) {
        Deque<Undo> h = history.get(p.getUniqueId());
        return h != null && !h.isEmpty();
    }

    public void undo(Player who) {
        if (busy) {
            Msg.to(who, "§cEspera a que termine el trabajo en curso.");
            return;
        }
        Deque<Undo> h = history.get(who.getUniqueId());
        if (h == null || h.isEmpty()) {
            Msg.to(who, "§7No tienes nada que deshacer.");
            return;
        }
        Undo u = h.pop();
        World w = Bukkit.getWorld(u.world());
        if (w == null) {
            Msg.to(who, "§cEl mundo ya no está cargado.");
            return;
        }
        Set<Long> chunks = new HashSet<>();
        for (int i = 0; i < u.n(); i++) chunks.add(((long) (u.xyz()[i * 3] >> 4) << 32) | ((u.xyz()[i * 3 + 2] >> 4) & 0xffffffffL));
        busy = true;
        batches(w, chunks, u.n(), i -> w.getBlockAt(u.xyz()[(u.n() - 1 - i) * 3], u.xyz()[(u.n() - 1 - i) * 3 + 1], u.xyz()[(u.n() - 1 - i) * 3 + 2])
                        .setBlockData(u.old()[u.n() - 1 - i], false),
                pct -> Msg.actionbar(who, "§6Deshaciendo… §f" + pct + "%"),
                () -> {
                    busy = false;
                    Msg.to(who, "§a✔ Deshecho (" + u.n() + " bloques).");
                });
    }

    public static Material iconOf(String cat) {
        return switch (cat) {
            case "koth" -> Material.GOLDEN_HELMET;
            case "bandera" -> Material.RED_BANNER;
            case "jefe" -> Material.WITHER_SKELETON_SKULL;
            case "mina" -> Material.IRON_PICKAXE;
            case "pesca" -> Material.FISHING_ROD;
            case "tala" -> Material.IRON_AXE;
            case "cantera" -> Material.STONE_PICKAXE;
            default -> Material.STRUCTURE_BLOCK;
        };
    }
}
