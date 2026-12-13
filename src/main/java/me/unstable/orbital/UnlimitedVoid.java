package me.unstable.orbital;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.time.Duration;
import java.util.*;

/** Domain Expansion: Unlimited Void. Left-click the nether star to trap everything within 10 blocks. */
public class UnlimitedVoid implements Listener, TabExecutor {

    private static final String PERM = "unlimitedvoid.admin";

    // ---- Tweak these ----
    private static final double CAPTURE_RADIUS = 10;      // who gets pulled in
    // Where the room is built (everyone is sent here, then sent back)
    private static final int DOMAIN_X = -100000;
    private static final int DOMAIN_Y = 200;
    private static final int DOMAIN_Z = 100000;
    private static final int DOMAIN_RADIUS = 16;          // inside radius of the sphere
    private static final int SHELL = 2;                   // wall thickness
    private static final int DOMAIN_TICKS = 20 * 15;      // how long the domain lasts (15 seconds)
    private static final int TRANSLATE_DELAY = 50;        // ticks between the Japanese text and the English translation
    private static final long COOLDOWN_MS = 10_000;       // cooldown for the user (10 seconds)
    private static final Material SHELL_BLOCK = Material.BLACK_CONCRETE;
    private static final Material STAR_BLOCK = Material.SEA_LANTERN;
    private static final Material FLOOR_BLOCK = Material.WHITE_CONCRETE;
    private static final int BLINDNESS_LEVEL = 0;
    private static final int SLOWNESS_LEVEL = 3;
    private static final int FATIGUE_LEVEL = 3;

    private final JavaPlugin plugin;
    private final NamespacedKey itemKey;
    private final Map<UUID, Long> cooldowns = new HashMap<>();
    private final Random random = new Random();
    private Session active;

    private static class Session {
        World world;
        Location center;
        UUID user;
        Location userOrigin;
        final Map<UUID, Location> origins = new LinkedHashMap<>();
        final List<Block> blocks = new ArrayList<>();
        final Set<Long> keys = new HashSet<>();
        final List<BukkitTask> tasks = new ArrayList<>();
        final List<int[]> chunks = new ArrayList<>();
    }

    public UnlimitedVoid(JavaPlugin plugin) {
        this.plugin = plugin;
        this.itemKey = new NamespacedKey(plugin, "domain_item");
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        PluginCommand cmd = plugin.getCommand("unlimited");
        if (cmd != null) {
            cmd.setExecutor(this);
            cmd.setTabCompleter(this);
        }
    }

    // ---------- Command ----------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission(PERM)) {
            sender.sendMessage(ChatColor.RED + "You don't have permission to do that.");
            return true;
        }
        if (args.length < 1 || !args[0].equalsIgnoreCase("void")) {
            sender.sendMessage(ChatColor.RED + "Usage: /" + label + " void [player]");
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
        target.getInventory().addItem(createItem()).values()
                .forEach(i -> target.getWorld().dropItemNaturally(target.getLocation(), i));
        sender.sendMessage(ChatColor.GREEN + "Gave " + target.getName() + " the Unlimited Void star.");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(PERM)) return List.of();
        if (args.length == 1) return List.of("void");
        if (args.length == 2) return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        return List.of();
    }

    // ---------- Item ----------

    private ItemStack createItem() {
        ItemStack item = new ItemStack(Material.NETHER_STAR);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(ChatColor.AQUA + "" + ChatColor.BOLD + "Domain Expansion: Unlimited Void");
        meta.setLore(List.of(
                ChatColor.GRAY + "Left-click to trap everything",
                ChatColor.GRAY + "within 10 blocks in the Void."));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isDomainItem(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE);
    }

    // ---------- Triggering ----------

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.LEFT_CLICK_AIR && e.getAction() != Action.LEFT_CLICK_BLOCK) return;
        if (!isDomainItem(e.getItem())) return;
        e.setCancelled(true);
        tryStart(e.getPlayer());
    }

    @EventHandler
    public void onAttack(EntityDamageByEntityEvent e) {
        // hitting a mob/player with the star also opens the domain
        if (!(e.getDamager() instanceof Player p)) return;
        if (!isDomainItem(p.getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        tryStart(p);
    }

    private void tryStart(Player user) {
        if (!user.hasPermission(PERM)) {
            user.sendMessage(ChatColor.RED + "You aren't allowed to use this.");
            return;
        }
        if (active != null) {
            user.sendMessage(ChatColor.RED + "A domain is already active.");
            return;
        }
        long now = System.currentTimeMillis();
        long last = cooldowns.getOrDefault(user.getUniqueId(), 0L);
        if (now - last < COOLDOWN_MS) {
            user.sendMessage(ChatColor.RED + "Recharging (" + ((COOLDOWN_MS - (now - last)) / 1000 + 1) + "s)");
            return;
        }
        cooldowns.put(user.getUniqueId(), now);
        startDomain(user);
    }

    // ---------- Domain ----------

    private void startDomain(Player user) {
        World w = user.getWorld();
        Session s = new Session();
        s.world = w;
        s.user = user.getUniqueId();
        s.userOrigin = user.getLocation().clone();

        int cx = DOMAIN_X;
        int cy = DOMAIN_Y;
        int cz = DOMAIN_Z;
        s.center = new Location(w, cx + 0.5, cy, cz + 0.5);

        // Who gets pulled in (picked before anyone moves)
        List<LivingEntity> victims = new ArrayList<>();
        for (Entity e : user.getNearbyEntities(CAPTURE_RADIUS, CAPTURE_RADIUS, CAPTURE_RADIUS)) {
            if (!(e instanceof LivingEntity)) continue;
            if (e instanceof ArmorStand) continue;
            if (e.getLocation().distance(user.getLocation()) > CAPTURE_RADIUS) continue;
            if (e instanceof Player pl && pl.getGameMode() == GameMode.SPECTATOR) continue;
            victims.add((LivingEntity) e);
        }

        build(s, cx, cy, cz);
        active = s;

        // The user stands in the middle of the flat floor
        Location userLoc = s.center.clone().add(0, 1, 0);
        userLoc.setYaw(user.getLocation().getYaw());
        s.origins.put(user.getUniqueId(), s.userOrigin);
        user.leaveVehicle();
        user.teleport(userLoc);

        // Everyone else is placed around them on the floor, facing the user
        for (LivingEntity le : victims) {
            s.origins.put(le.getUniqueId(), le.getLocation().clone());
            double a = random.nextDouble() * Math.PI * 2;
            double d = 4 + random.nextDouble() * 7;
            Location l = new Location(w, s.center.getX() + Math.cos(a) * d, cy + 1, s.center.getZ() + Math.sin(a) * d);
            l.setDirection(s.center.toVector().subtract(l.toVector()));
            le.leaveVehicle();
            le.teleport(l);
        }

        // Stage 1: Japanese text
        Title jp = Title.title(
                Component.text("\u9818\u57df\u5c55\u958b", NamedTextColor.WHITE, TextDecoration.BOLD),   // 領域展開
                Component.text("\u7121\u91cf\u7a7a\u51e6", NamedTextColor.AQUA),                         // 無量空処
                Title.Times.times(Duration.ofMillis(300), Duration.ofMillis(2000), Duration.ofMillis(300)));
        for (Player p : participants(s)) {
            p.showTitle(jp);
            p.sendActionBar(Component.text("Ry\u014diki Tenkai: Mury\u014dk\u016bsho", NamedTextColor.GRAY));
        }
        w.playSound(s.center, Sound.BLOCK_BEACON_ACTIVATE, 8f, 0.6f);

        // Stage 2: English translation + lightning + effects
        s.tasks.add(plugin.getServer().getScheduler().runTaskLater(plugin, () -> translate(s), TRANSLATE_DELAY));

        // End
        s.tasks.add(plugin.getServer().getScheduler().runTaskLater(plugin, this::endDomain, DOMAIN_TICKS));
    }

    private void translate(Session s) {
        if (active != s) return;

        Title en = Title.title(
                Component.text("Domain Expansion", NamedTextColor.GOLD, TextDecoration.BOLD),
                Component.text("Unlimited Void", NamedTextColor.AQUA),
                Title.Times.times(Duration.ofMillis(500), Duration.ofMillis(2500), Duration.ofMillis(1000)));
        for (Player p : participants(s)) p.showTitle(en);

        s.world.playSound(s.center, Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 10f, 1f);
        s.world.strikeLightningEffect(s.center.clone().add(0, 1, 0));

        int duration = DOMAIN_TICKS - TRANSLATE_DELAY + 40;
        for (UUID id : s.origins.keySet()) {
            if (id.equals(s.user)) continue; // effects never hit the user
            Entity e = Bukkit.getEntity(id);
            if (e == null || !e.isValid() || !(e instanceof LivingEntity)) continue;
            LivingEntity le = (LivingEntity) e;
            le.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, duration, BLINDNESS_LEVEL, false, false));
            le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, duration, SLOWNESS_LEVEL, false, false));
            le.addPotionEffect(new PotionEffect(PotionEffectType.MINING_FATIGUE, duration, FATIGUE_LEVEL, false, false));
            s.world.strikeLightningEffect(le.getLocation());
        }
    }

    private List<Player> participants(Session s) {
        List<Player> out = new ArrayList<>();
        for (UUID id : s.origins.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) out.add(p);
        }
        return out;
    }

    private void clearEffects(LivingEntity le) {
        le.removePotionEffect(PotionEffectType.BLINDNESS);
        le.removePotionEffect(PotionEffectType.SLOWNESS);
        le.removePotionEffect(PotionEffectType.MINING_FATIGUE);
    }

    private void endDomain() {
        Session s = active;
        if (s == null) return;
        active = null;
        for (BukkitTask t : s.tasks) t.cancel();

        // Anything dropped inside goes back to where the user was
        for (Entity e : s.world.getNearbyEntities(s.center, DOMAIN_RADIUS + 2, DOMAIN_RADIUS + 2, DOMAIN_RADIUS + 2)) {
            if (e instanceof Item || e instanceof ExperienceOrb) e.teleport(s.userOrigin);
        }

        // Everyone goes home
        for (Map.Entry<UUID, Location> en : s.origins.entrySet()) {
            Entity e = Bukkit.getEntity(en.getKey());
            if (e == null || !e.isValid()) continue;
            if (e instanceof LivingEntity && !en.getKey().equals(s.user)) clearEffects((LivingEntity) e);
            e.teleport(en.getValue());
        }

        // The domain disappears
        for (Block b : s.blocks) b.setType(Material.AIR, false);

        // Let the far-away chunks unload again
        for (int[] c : s.chunks) s.world.removePluginChunkTicket(c[0], c[1], plugin);
    }

    // ---------- Building ----------

    private static long key(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    private static long key(Block b) {
        return key(b.getX(), b.getY(), b.getZ());
    }

    /**
     * A hollow sphere. A flat floor cuts through the middle: dome above, rounded bowl underneath.
     */
    private void build(Session s, int cx, int cy, int cz) {
        World w = s.world;
        int outer = DOMAIN_RADIUS + SHELL;

        for (int ccx = (cx - outer) >> 4; ccx <= (cx + outer) >> 4; ccx++) {
            for (int ccz = (cz - outer) >> 4; ccz <= (cz + outer) >> 4; ccz++) {
                w.getChunkAt(ccx, ccz); // load / generate it
                if (w.addPluginChunkTicket(ccx, ccz, plugin)) s.chunks.add(new int[]{ccx, ccz}); // keep it loaded
            }
        }

        double inner2 = DOMAIN_RADIUS * DOMAIN_RADIUS;
        double outer2 = outer * outer;
        for (int dx = -outer; dx <= outer; dx++) {
            for (int dy = -outer; dy <= outer; dy++) {
                for (int dz = -outer; dz <= outer; dz++) {
                    double d2 = dx * dx + dy * dy + dz * dz;
                    Material m = null;
                    if (d2 > inner2 && d2 <= outer2) {
                        m = random.nextInt(100) < 3 ? STAR_BLOCK : SHELL_BLOCK;
                    } else if (dy == 0 && dx * dx + dz * dz <= inner2) {
                        m = FLOOR_BLOCK;
                    }
                    if (m == null) continue;
                    Block b = w.getBlockAt(cx + dx, cy + dy, cz + dz);
                    b.setType(m, false);
                    s.blocks.add(b);
                    s.keys.add(key(b));
                }
            }
        }
    }

    // ---------- Protection + cleanup ----------

    @EventHandler
    public void onBreak(BlockBreakEvent e) {
        if (active != null && active.keys.contains(key(e.getBlock()))) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        if (active == null) return;
        e.blockList().removeIf(b -> active != null && active.keys.contains(key(b)));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        if (active == null) return;
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (id.equals(active.user)) {
            endDomain();
            return;
        }
        Location origin = active.origins.remove(id);
        if (origin != null) {
            clearEffects(p);
            p.teleport(origin);
        }
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        if (active == null) return;
        UUID id = e.getEntity().getUniqueId();
        active.origins.remove(id);
        if (id.equals(active.user)) {
            // the domain collapses when its user dies
            plugin.getServer().getScheduler().runTask(plugin, this::endDomain);
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent e) {
        if (e.getPlugin() == plugin) endDomain();
    }
}
