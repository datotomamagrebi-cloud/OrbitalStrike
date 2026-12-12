package me.unstable.orbital;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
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
    private static final boolean HIT_SHOOTER = false; // set true to test on yourself
    private static final int FALL_TICKS = 22;         // how long TNT falls before impact
    private static final Random RANDOM = new Random();

    // ---- Tweak these ----
    private static final double NUKE_RADIUS = 60;  // blocks
    private static final int NUKE_TNT = 400;       // total TNT in the nuke
    private static final int NUKE_PER_TICK = 16;   // TNT spawned per tick
    private static final int STAB_TNT = 100;       // total TNT in the stab
    private static final int STAB_PER_TICK = 5;    // TNT spawned per tick

    private NamespacedKey typeKey;

    @Override
    public void onEnable() {
        typeKey = new NamespacedKey(this, "cannon_type");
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

    // ---------- Firing ----------

    @EventHandler
    public void onFish(PlayerFishEvent e) {
        // stop the rod from casting a bobber
        if (getType(e.getPlayer().getInventory().getItemInMainHand()) != null
                || getType(e.getPlayer().getInventory().getItemInOffHand()) != null) {
            e.setCancelled(true);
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
        for (double y = target.getY(); y < top; y += 1.5) {
            w.spawnParticle(particle, target.getX(), y, target.getZ(), 2, 0.05, 0, 0.05, 0);
        }
    }

    private void spawnTnt(Location l, Player shooter, float yield) {
        TNTPrimed t = l.getWorld().spawn(l, TNTPrimed.class);
        t.setFuseTicks(FALL_TICKS + 3);
        t.setYield(yield);
        t.setSource(shooter);
        t.setVelocity(new Vector(0, -2.5, 0));
    }

    private int skyY(Location target) {
        return Math.min(target.getWorld().getMaxHeight() - 2, (int) target.getY() + 60);
    }

    private boolean skip(Player shooter, Player v) {
        if (!HIT_SHOOTER && v.equals(shooter)) return true;
        return v.getGameMode() == GameMode.CREATIVE || v.getGameMode() == GameMode.SPECTATOR;
    }

    private void killPlayersInSphere(Player shooter, Location c, double r) {
        for (Player v : c.getWorld().getPlayers()) {
            if (skip(shooter, v)) continue;
            if (v.getLocation().distanceSquared(c) <= r * r) obliterate(v);
        }
    }

    private void killPlayersInColumn(Player shooter, Location c, double r, double below, double above) {
        for (Player v : c.getWorld().getPlayers()) {
            if (skip(shooter, v)) continue;
            Location l = v.getLocation();
            double dx = l.getX() - c.getX(), dz = l.getZ() - c.getZ();
            if (dx * dx + dz * dz <= r * r && l.getY() >= c.getY() - below && l.getY() <= c.getY() + above)
                obliterate(v);
        }
    }

    /** Bypasses armor, protection enchants, absorption and totems. */
    private void obliterate(Player v) {
        v.setAbsorptionAmount(0);
        v.setHealth(0);
    }

    // ---------- NUKE ----------

    private void fireNuke(Player shooter, Location target) {
        new BukkitRunnable() {
            int t = 0;
            @Override public void run() {
                if (t < 20) { // 1 second delay
                    beam(target, Particle.END_ROD, 200);
                    beam(target, Particle.FLAME, 100);
                    t++;
                    return;
                }
                cancel();
                rainNuke(shooter, target);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void rainNuke(Player shooter, Location target) {
        World w = target.getWorld();
        final int sky = skyY(target);

        // TNT rain in an even circle (sunflower pattern) covering the whole radius
        new BukkitRunnable() {
            int spawned = 0;
            @Override public void run() {
                if (spawned >= NUKE_TNT) { cancel(); return; }
                for (int k = 0; k < NUKE_PER_TICK && spawned < NUKE_TNT; k++, spawned++) {
                    double r = NUKE_RADIUS * Math.sqrt((spawned + 0.5) / NUKE_TNT);
                    double a = spawned * 2.399963229728653; // golden angle
                    double x = target.getX() + Math.cos(a) * r + (RANDOM.nextDouble() - 0.5) * 2;
                    double z = target.getZ() + Math.sin(a) * r + (RANDOM.nextDouble() - 0.5) * 2;
                    spawnTnt(new Location(w, x, sky + RANDOM.nextInt(8), z), shooter, 6f);
                }
            }
        }.runTaskTimer(this, 0L, 1L);

        // Impact at the center + guaranteed kills in the whole radius
        new BukkitRunnable() {
            @Override public void run() {
                w.strikeLightningEffect(target);
                w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 20f, 0.5f);
                w.spawnParticle(Particle.EXPLOSION_EMITTER, target, 20, 6, 3, 6, 0);
                w.createExplosion(target, 15f, false, true, shooter);
                killPlayersInSphere(shooter, target, NUKE_RADIUS);
            }
        }.runTaskLater(this, FALL_TICKS);
    }

    // ---------- STAB ----------

    private void fireStab(Player shooter, Location target) {
        new BukkitRunnable() {
            int t = 0;
            @Override public void run() {
                if (t < 20) { // 1 second delay
                    beam(target, Particle.SOUL_FIRE_FLAME, 150);
                    t++;
                    return;
                }
                cancel();
                dropStab(shooter, target);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void dropStab(Player shooter, Location target) {
        World w = target.getWorld();
        final int sky = skyY(target);

        // 100 TNT falling in a straight column, in waves so they dig down into the hole
        new BukkitRunnable() {
            int spawned = 0;
            @Override public void run() {
                if (spawned >= STAB_TNT) { cancel(); return; }
                for (int k = 0; k < STAB_PER_TICK && spawned < STAB_TNT; k++, spawned++) {
                    spawnTnt(new Location(w, target.getX(), sky + k, target.getZ()), shooter, 6f);
                }
            }
        }.runTaskTimer(this, 0L, 2L);

        // Impact: kill everyone in the column, then drill all the way down
        new BukkitRunnable() {
            @Override public void run() {
                w.strikeLightningEffect(target);
                w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 20f, 0.8f);
                killPlayersInColumn(shooter, target, 6, 400, 40);
                drill(shooter, target);
            }
        }.runTaskLater(this, FALL_TICKS);
    }

    private void drill(Player shooter, Location target) {
        World w = target.getWorld();
        new BukkitRunnable() {
            int d = 0;
            @Override public void run() {
                for (int k = 0; k < 2; k++) {
                    double y = target.getY() - d;
                    if (y <= w.getMinHeight() + 1) { cancel(); return; }
                    Location l = new Location(w, target.getX(), y, target.getZ());
                    w.createExplosion(l, 7f, false, true, shooter);
                    d += 2;
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}
