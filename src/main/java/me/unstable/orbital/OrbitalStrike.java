package me.unstable.orbital;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

public class OrbitalStrike extends JavaPlugin implements Listener, TabExecutor {

    private static final String PERM = "orbitalstrike.admin";
    private static final double MAX_RANGE = 300;
    private static final Random RANDOM = new Random();

    // ---- Tweak these ----
    // NUKE
    private static final double NUKE_RADIUS = 40;     // perfect circle, in blocks
    private static final int NUKE_DEPTH = 6;          // crater depth at the center (max)
    private static final int NUKE_CLEAR_TICKS = 20;   // crater shockwave duration (20 = 1 second)
    private static final int NUKE_GROUND_FUSE = 40;   // ticks TNT sits on the ground before exploding (40 = 2 seconds)
    private static final double NUKE_RING_SPACING = 5.5; // gap between rings AND between TNT on a ring (~177 TNT)

    // STAB
    private static final int STAB_RADIUS = 5;                   // width of the hole
    private static final int[] STAB_WAVES = {10, 20, 30, 40};   // TNT per wave (100 total)
    private static final int STAB_WAVE_TICKS = 10;              // 0.5s between waves

    private NamespacedKey typeKey;
    private NamespacedKey tntKey;

    @Override
    public void onEnable() {
        typeKey = new NamespacedKey(this, "cannon_type");
        tntKey = new NamespacedKey(this, "cannon_tnt");
        getServer().getPluginManager().registerEvents(this, this);
        var cmd = getCommand("orbitalstrike");
        cmd.setExecutor(this);
        cmd.setTabCompleter(this);
        getLogger().info("OrbitalStrike enabled.");
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERM)) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to do that.");
            return true;
        }
        if (args.length < 1 || !(args[0].equalsIgnoreCase("nuke") || args[0].equalsIgnoreCase("stab"))) {
            sender.sendMessage(ChatColor.RED + "Usage: /" + label + " <nuke|stab> [player]");
            return true;
        }

        Player target;
        if (args.length >= 2) {
            target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                sender.sendMessage(ChatColor.RED + "Player not found.");
                return true;
            }
        } else if (sender instanceof Player p) {
            target = p;
        } else {
            sender.sendMessage(ChatColor.RED + "Console must specify a player.");
            return true;
        }

        String type = args[0].toLowerCase();
        target.getInventory().addItem(createCannon(type)).values()
                .forEach(i -> target.getWorld().dropItemNaturally(target.getLocation(), i));
        sender.sendMessage(ChatColor.GREEN + "Gave " + target.getName() + " an Orbital Strike Cannon (" + type + ").");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERM)) return List.of();
        if (args.length == 1) return List.of("nuke", "stab");
        if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return List.of();
    }

    // ---------- Item (fishing rod with 1 durability left) ----------

    private ItemStack createCannon(String type) {
        boolean nuke = type.equals("nuke");
        ItemStack item = new ItemStack(Material.FISHING_ROD);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName((nuke ? ChatColor.DARK_RED : ChatColor.LIGHT_PURPLE) + "" + ChatColor.BOLD
                + "Orbital Strike Cannon " + ChatColor.GRAY + "[" + (nuke ? "NUKE" : "STAB") + "]");
        meta.setLore(List.of(
                ChatColor.GRAY + "Right-click to call down a strike",
                ChatColor.GRAY + "where you are looking.",
                ChatColor.RED + "Single use. Breaks when fired."));
        meta.setEnchantmentGlintOverride(true);
        if (meta instanceof Damageable d) {
            d.setDamage(Material.FISHING_ROD.getMaxDurability() - 1); // 1 durability left
        }
        meta.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, type);
        item.setItemMeta(meta);
        return item;
    }

    private String getType(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return item.getItemMeta().getPersistentDataContainer().get(typeKey, PersistentDataType.STRING);
    }

    // ---------- Events ----------

    @EventHandler
    public void onFish(PlayerFishEvent e) {
        // stop the rod from casting a bobber
        if (getType(e.getPlayer().getInventory().getItemInMainHand()) != null
                || getType(e.getPlayer().getInventory().getItemInOffHand()) != null) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        // cannon TNT only hurts; the plugin clears blocks itself (perfect circle)
        if (e.getEntity() instanceof TNTPrimed t
                && t.getPersistentDataContainer().has(tntKey, PersistentDataType.BYTE)) {
            e.blockList().clear();
        }
    }

    @EventHandler
    public void onTntDamage(EntityDamageByEntityEvent e) {
        // cannon TNT one-shots players, even in full Protection 3 diamond armor
        if (e.getDamager() instanceof TNTPrimed t
                && t.getPersistentDataContainer().has(tntKey, PersistentDataType.BYTE)
                && e.getEntity() instanceof Player) {
            e.setDamage(1000.0);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;

        String type = getType(e.getItem());
        if (type == null) return;
        e.setCancelled(true);

        Player p = e.getPlayer();
        if (!p.hasPermission(PERM)) {
            p.sendMessage(ChatColor.RED + "You aren't allowed to use this.");
            return;
        }

        RayTraceResult hit = p.getWorld().rayTraceBlocks(p.getEyeLocation(), p.getEyeLocation().getDirection(),
                MAX_RANGE, FluidCollisionMode.NEVER, true);
        if (hit == null || hit.getHitBlock() == null) {
            p.sendMessage(ChatColor.RED + "No target. Look at a block (must be in loaded chunks).");
            return;
        }

        // Rod breaks when fired
        p.getInventory().setItemInMainHand(null);

        Location target = hit.getHitBlock().getLocation().add(0.5, 1, 0.5);
        if (type.equals("nuke")) fireNuke(p, target); else fireStab(p, target);
    }

    // ---------- Shared helpers ----------

    private void beam(Location target, Particle particle, int height) {
        World w = target.getWorld();
        int top = Math.min(w.getMaxHeight(), (int) target.getY() + height);
        for (double y = target.getY(); y < top; y += 3) {
            w.spawnParticle(particle, target.getX(), y, target.getZ(), 1, 0.05, 0, 0.05, 0);
        }
    }

    /** Keeps the chunks in a circle loaded + ticking so TNT works everywhere (no square cut-off). */
    private void holdChunks(World w, int tx, int tz, double radius, long releaseAfterTicks) {
        int cr = (int) Math.ceil(radius / 16.0) + 1;
        int ccx = tx >> 4, ccz = tz >> 4;
        List<int[]> held = new ArrayList<>();
        for (int cx = ccx - cr; cx <= ccx + cr; cx++) {
            for (int cz = ccz - cr; cz <= ccz + cr; cz++) {
                double dx = (cx * 16 + 8) - tx, dz = (cz * 16 + 8) - tz;
                if (Math.sqrt(dx * dx + dz * dz) > radius + 16) continue;
                if (w.addPluginChunkTicket(cx, cz, this)) held.add(new int[]{cx, cz});
            }
        }
        new BukkitRunnable() {
            @Override public void run() {
                for (int[] c : held) w.removePluginChunkTicket(c[0], c[1], OrbitalStrike.this);
            }
        }.runTaskLater(this, releaseAfterTicks);
    }

    private TNTPrimed spawnTnt(Location l, Player shooter, float yield, int fuse) {
        TNTPrimed t = l.getWorld().spawn(l, TNTPrimed.class);
        t.setFuseTicks(fuse);
        t.setYield(yield);
        t.setSource(shooter);
        t.setVelocity(new Vector(0, -2.5, 0));
        t.getPersistentDataContainer().set(tntKey, PersistentDataType.BYTE, (byte) 1);
        return t;
    }

    private int skyY(Location target) {
        return Math.min(target.getWorld().getMaxHeight() - 2, (int) target.getY() + 60);
    }

    /** Removes every block in one column between bottomY and the top of the terrain. Never removes bedrock. */
    private void clearColumn(World w, int x, int z, int bottomY, int topY) {
        for (int y = topY; y >= bottomY; y--) {
            Block b = w.getBlockAt(x, y, z);
            Material m = b.getType();
            if (m.isAir() || m == Material.BEDROCK) continue;
            b.setType(Material.AIR, false);
        }
    }

    // ---------- NUKE ----------

    private void fireNuke(Player shooter, Location target) {
        holdChunks(target.getWorld(), target.getBlockX(), target.getBlockZ(), NUKE_RADIUS, 400L);
        new BukkitRunnable() {
            int t = 0;
            @Override public void run() {
                if (t < 20) { // 1 second delay
                    beam(target, Particle.END_ROD, 200);
                    t++;
                    return;
                }
                cancel();
                impactNuke(shooter, target);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void impactNuke(Player shooter, Location target) {
        World w = target.getWorld();
        final int tx = target.getBlockX(), tz = target.getBlockZ();
        final int ground = target.getBlockY() - 1;
        final int sky = skyY(target);

        // TNT payload: concentric rings, evenly spaced, all falling together (like the real cannon)
        List<Location> payload = new ArrayList<>();
        payload.add(new Location(w, target.getX(), sky, target.getZ()));
        for (double r = NUKE_RING_SPACING; r <= NUKE_RADIUS; r += NUKE_RING_SPACING) {
            int count = (int) Math.round(2 * Math.PI * r / NUKE_RING_SPACING);
            for (int i = 0; i < count; i++) {
                double a = 2 * Math.PI * i / count;
                payload.add(new Location(w, target.getX() + Math.cos(a) * r, sky, target.getZ() + Math.sin(a) * r));
            }
        }

        // Long fuse while falling. The real countdown only starts once the TNT touches the ground.
        List<TNTPrimed> tnts = new ArrayList<>();
        for (Location l : payload) tnts.add(spawnTnt(l, shooter, 4f, 400));
        final TNTPrimed center = tnts.get(0);

        new BukkitRunnable() {
            final Set<UUID> landed = new HashSet<>();
            boolean crater = false;
            int age = 0;

            @Override public void run() {
                age++;
                boolean alive = false;
                for (TNTPrimed t : tnts) {
                    if (!t.isValid()) continue;
                    alive = true;
                    if (!landed.contains(t.getUniqueId()) && (t.isOnGround() || age > 200)) {
                        landed.add(t.getUniqueId());
                        t.setFuseTicks(NUKE_GROUND_FUSE); // explodes 2 seconds after landing
                    }
                }
                // When the center TNT explodes, the crater appears
                if (!crater && !center.isValid()) {
                    crater = true;
                    carveCrater(w, tx, tz, ground);
                }
                if (!alive) cancel();
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /** A perfect circle of terrain vanishes, expanding outward from the center. */
    private void carveCrater(World w, int tx, int tz, int ground) {
        new BukkitRunnable() {
            int k = 0;
            @Override public void run() {
                if (k >= NUKE_CLEAR_TICKS) { cancel(); return; }
                double rMin = k * NUKE_RADIUS / NUKE_CLEAR_TICKS;
                double rMax = (k + 1) * NUKE_RADIUS / NUKE_CLEAR_TICKS;
                int reach = (int) Math.ceil(rMax);
                for (int dx = -reach; dx <= reach; dx++) {
                    for (int dz = -reach; dz <= reach; dz++) {
                        double d2 = dx * dx + dz * dz;
                        if (d2 < rMin * rMin || d2 >= rMax * rMax) continue;
                        int x = tx + dx, z = tz + dz;
                        if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
                        double f = Math.sqrt(d2) / NUKE_RADIUS;
                        int depth = (int) Math.round(NUKE_DEPTH * (1 - f * f)); // shallow bowl
                        int bottom = Math.max(w.getMinHeight() + 1, ground - depth);
                        clearColumn(w, x, z, bottom, w.getHighestBlockYAt(x, z));
                    }
                }
                k++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    // ---------- STAB ----------

    private void fireStab(Player shooter, Location target) {
        holdChunks(target.getWorld(), target.getBlockX(), target.getBlockZ(), STAB_RADIUS + 8, 200L);
        new BukkitRunnable() {
            int t = 0;
            @Override public void run() {
                if (t < 20) { // 1 second delay
                    beam(target, Particle.SOUL_FIRE_FLAME, 150);
                    t++;
                    return;
                }
                cancel();
                impactStab(shooter, target);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void impactStab(Player shooter, Location target) {
        World w = target.getWorld();
        final int tx = target.getBlockX(), tz = target.getBlockZ();
        final int sky = skyY(target);

        // Instant: a perfectly round shaft all the way down to bedrock
        for (int dx = -STAB_RADIUS; dx <= STAB_RADIUS; dx++) {
            for (int dz = -STAB_RADIUS; dz <= STAB_RADIUS; dz++) {
                if (dx * dx + dz * dz > STAB_RADIUS * STAB_RADIUS) continue;
                int x = tx + dx, z = tz + dz;
                if (!w.isChunkLoaded(x >> 4, z >> 4)) continue;
                clearColumn(w, x, z, w.getMinHeight(), w.getHighestBlockYAt(x, z));
            }
        }

        // TNT waves falling down the shaft: 10, then 20, then 30, then 40.
        // Fuses are spread out so TNT explodes at every depth, including near the surface.
        for (int i = 0; i < STAB_WAVES.length; i++) {
            final int count = STAB_WAVES[i];
            new BukkitRunnable() {
                @Override public void run() {
                    for (int n = 0; n < count; n++) {
                        spawnTnt(new Location(w, target.getX(), sky + (n % 5), target.getZ()),
                                shooter, 6f, 25 + RANDOM.nextInt(50));
                    }
                }
            }.runTaskLater(this, (long) i * STAB_WAVE_TICKS);
        }
    }
}
