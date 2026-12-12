package me.unstable.orbital;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;

import java.util.*;

public class OrbitalStrike extends JavaPlugin implements Listener, TabExecutor {

    private static final String PERM = "orbitalstrike.admin";
    private static final double MAX_RANGE = 300;
    private static final long COOLDOWN_MS = 5000;

    private NamespacedKey typeKey;
    private final Map<UUID, Long> cooldowns = new HashMap<>();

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

    // ---------- Item ----------

    private ItemStack createCannon(String type) {
        boolean nuke = type.equals("nuke");
        ItemStack item = new ItemStack(nuke ? Material.BLAZE_ROD : Material.END_ROD);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName((nuke ? ChatColor.DARK_RED : ChatColor.LIGHT_PURPLE) + "" + ChatColor.BOLD
                + "Orbital Strike Cannon " + ChatColor.GRAY + "[" + (nuke ? "NUKE" : "STAB") + "]");
        meta.setLore(List.of(
                ChatColor.GRAY + "Right-click to call down a strike",
                ChatColor.GRAY + "where you are looking.",
                ChatColor.RED + "Instantly kills players."));
        meta.addEnchant(org.bukkit.enchantments.Enchantment.UNBREAKING, 1, true);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS);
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

        long now = System.currentTimeMillis();
        long last = cooldowns.getOrDefault(p.getUniqueId(), 0L);
        if (now - last < COOLDOWN_MS) {
            p.sendMessage(ChatColor.RED + "Cannon recharging (" + ((COOLDOWN_MS - (now - last)) / 1000 + 1) + "s)");
            return;
        }

        RayTraceResult hit = p.getWorld().rayTraceBlocks(p.getEyeLocation(), p.getEyeLocation().getDirection(),
                MAX_RANGE, FluidCollisionMode.NEVER, true);
        if (hit == null || hit.getHitBlock() == null) {
            p.sendMessage(ChatColor.RED + "No target in range.");
            return;
        }

        cooldowns.put(p.getUniqueId(), now);
        Location target = hit.getHitBlock().getLocation().add(0.5, 1, 0.5);
        if (type.equals("nuke")) fireNuke(p, target); else fireStab(p, target);
    }

    // ---------- Shared helpers ----------

    private void beam(Location target, Particle particle, int ticksHeight) {
        World w = target.getWorld();
        int top = Math.min(w.getMaxHeight(), (int) target.getY() + ticksHeight);
        for (double y = target.getY(); y < top; y += 1.5) {
            w.spawnParticle(particle, target.getX(), y, target.getZ(), 2, 0.05, 0, 0.05, 0);
        }
    }

    private void killPlayersInSphere(Player shooter, Location c, double r) {
        for (Player v : c.getWorld().getPlayers()) {
            if (v.equals(shooter) || v.getGameMode() == GameMode.CREATIVE || v.getGameMode() == GameMode.SPECTATOR)
                continue;
            if (v.getLocation().distanceSquared(c) <= r * r) obliterate(v);
        }
    }

    private void killPlayersInColumn(Player shooter, Location c, double r, double below, double above) {
        for (Player v : c.getWorld().getPlayers()) {
            if (v.equals(shooter) || v.getGameMode() == GameMode.CREATIVE || v.getGameMode() == GameMode.SPECTATOR)
                continue;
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
        World w = target.getWorld();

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
                impactNuke(shooter, target);
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void impactNuke(Player shooter, Location target) {
        World w = target.getWorld();
        final double radius = 30;

        w.strikeLightningEffect(target);
        w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 20f, 0.5f);
        w.spawnParticle(Particle.EXPLOSION_EMITTER, target, 20, 6, 3, 6, 0);
        killPlayersInSphere(shooter, target, radius);

        // Expanding rings of explosions, one ring per tick
        new BukkitRunnable() {
            double r = 0;
            @Override public void run() {
                if (r > radius) { cancel(); return; }
                int points = Math.max(1, (int) (2 * Math.PI * r / 5));
                for (int i = 0; i < points; i++) {
                    double a = 2 * Math.PI * i / points;
                    Location l = target.clone().add(Math.cos(a) * r, 0, Math.sin(a) * r);
                    l.setY(w.getHighestBlockYAt(l) + 1);
                    w.createExplosion(l, 7f, false, true, shooter);
                }
                if (r == 0) w.createExplosion(target, 12f, true, true, shooter);
                r += 5;
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    // ---------- STAB ----------

    private void fireStab(Player shooter, Location target) {
        World w = target.getWorld();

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
        final int depth = 80;
        final double radius = 5;

        w.strikeLightningEffect(target);
        w.playSound(target, Sound.ENTITY_GENERIC_EXPLODE, 20f, 0.8f);
        killPlayersInColumn(shooter, target, radius, depth, 20);

        // Drill straight down, one explosion every tick
        new BukkitRunnable() {
            int d = 0;
            @Override public void run() {
                if (d > depth || target.getY() - d < w.getMinHeight()) { cancel(); return; }
                Location l = target.clone().subtract(0, d, 0);
                w.createExplosion(l, 6f, false, true, shooter);
                w.spawnParticle(Particle.EXPLOSION, l, 3, 1.5, 1.5, 1.5, 0);
                d += 3;
            }
        }.runTaskTimer(this, 0L, 1L);
    }
}
