package pl.skrzynki;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class Skrzynki extends JavaPlugin implements Listener {

    private static final Map<String, String> COLORS = new LinkedHashMap<>();
    static {
        COLORS.put("pink", "&d"); COLORS.put("green", "&a"); COLORS.put("blue", "&9");
        COLORS.put("purple", "&5"); COLORS.put("gold", "&6"); COLORS.put("red", "&c");
        COLORS.put("aqua", "&b"); COLORS.put("white", "&f");
    }

    static final class Reward { ItemStack item; double chance; Reward(ItemStack i, double c) { item = i; chance = c; } }
    static final class Crate {
        String name, holo; boolean animation;
        final List<String> blocks = new ArrayList<>();
        final List<Reward> rewards = new ArrayList<>();
    }
    record Key(String name, String color, String crate) {}

    static final class Menu implements InventoryHolder {
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private final Map<String, Crate> crates = new LinkedHashMap<>();
    private final Map<String, Key> keys = new LinkedHashMap<>();
    private final Map<String, TextDisplay> holograms = new HashMap<>();
    private final Map<UUID, ItemStack> pending = new HashMap<>(); // nagrody w trakcie animacji
    private NamespacedKey keyTag;

    @Override
    public void onEnable() {
        keyTag = new NamespacedKey(this, "key");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        crates.values().forEach(this::refreshHolograms);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) finish(p);
        holograms.values().forEach(TextDisplay::remove);
        holograms.clear();
    }

    // ---------- komendy ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        if (!s.hasPermission("skrzynki.admin")) { msg(s, "&cBrak uprawnień."); return true; }
        List<String> a = new ArrayList<>(Arrays.asList(args));
        if (!a.isEmpty() && a.get(0).equalsIgnoreCase("new")) a.remove(0);
        if (a.isEmpty()) { help(s); return true; }
        String sub = a.remove(0).toLowerCase(Locale.ROOT);
        switch (sub) {
            case "klucz", "klucze" -> createKey(s, a);
            case "skrzynka" -> createCrate(s, a);
            case "hologram" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                if (c == null) { msg(s, "&cUżycie: /create hologram <skrzynka> <napis>"); break; }
                c.holo = String.join(" ", a.subList(1, a.size()));
                save(); refreshHolograms(c); msg(s, "&aZmieniono hologram.");
            }
            case "animacja" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                if (c == null || !(a.get(1).equalsIgnoreCase("tak") || a.get(1).equalsIgnoreCase("nie"))) {
                    msg(s, "&cUżycie: /create animacja <skrzynka> <tak|nie>"); break;
                }
                c.animation = a.get(1).equalsIgnoreCase("tak");
                save(); msg(s, "&aAnimacja: " + (c.animation ? "włączona" : "wyłączona"));
            }
            case "item" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                if (c == null || !(s instanceof Player p)) { msg(s, "&cUżycie: /create item <skrzynka> <szansa>"); break; }
                double chance = number(a.get(1));
                ItemStack hand = p.getInventory().getItemInMainHand();
                if (!(chance > 0) || chance > 1_000_000 || hand.getType().isAir()) { msg(s, "&cTrzymaj item i podaj szansę większą od 0."); break; }
                if (c.rewards.size() >= 54) { msg(s, "&cMaksymalnie 54 nagrody."); break; }
                c.rewards.add(new Reward(hand.clone(), chance));
                save(); msg(s, "&aDodano nagrodę nr " + c.rewards.size());
            }
            case "usunitem" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                int n = a.size() < 2 ? 0 : (int) number(a.get(1));
                if (c == null || n < 1 || n > c.rewards.size()) { msg(s, "&cUżycie: /create usunitem <skrzynka> <numer>"); break; }
                c.rewards.remove(n - 1); save(); msg(s, "&aUsunięto.");
            }
            case "daj" -> {
                Player target = a.size() < 2 ? null : Bukkit.getPlayerExact(a.get(0));
                Key k = a.size() < 2 ? null : keys.get(id(a.get(1)));
                if (target == null || k == null) { msg(s, "&cUżycie: /create daj <gracz> <klucz> [ilość]"); break; }
                int amount = a.size() > 2 ? (int) number(a.get(2)) : 1;
                if (amount < 1 || amount > 2304) { msg(s, "&cIlość od 1 do 2304."); break; }
                ItemStack item = keyItem(k);
                item.setAmount(amount);
                give(target, item);
                msg(s, "&aDano klucz.");
            }
            case "usun" -> {
                if (a.size() < 2) { msg(s, "&cUżycie: /create usun <skrzynka|klucz> <nazwa>"); break; }
                if (a.get(0).equalsIgnoreCase("klucz")) {
                    msg(s, keys.remove(id(a.get(1))) != null ? "&aUsunięto klucz." : "&cNie ma takiego klucza.");
                } else if (a.get(0).equalsIgnoreCase("skrzynka")) {
                    Crate c = crates.remove(id(a.get(1)));
                    if (c != null) c.blocks.forEach(this::removeHologram);
                    msg(s, c != null ? "&aUsunięto skrzynkę." : "&cNie ma takiej skrzynki.");
                } else msg(s, "&cWybierz: skrzynka albo klucz.");
                save();
            }
            case "lista" -> {
                crates.values().forEach(c -> msg(s, "&eSkrzynka " + c.name + " &7(nagród: " + c.rewards.size() + ", animacja: " + (c.animation ? "tak" : "nie") + ")"));
                keys.values().forEach(k -> msg(s, COLORS.get(k.color()) + "Klucz " + k.name() + " &7-> " + k.crate()));
            }
            default -> help(s);
        }
        return true;
    }

    private void help(CommandSender s) {
        for (String line : new String[]{
                "skrzynka <nazwa> [napis hologramu] &7(patrz na shulkera)",
                "klucz <nazwa> <kolor> <skrzynka>",
                "item <skrzynka> <szansa> &7(item w ręce)",
                "usunitem <skrzynka> <numer>",
                "daj <gracz> <klucz> [ilość]",
                "animacja <skrzynka> <tak|nie>",
                "hologram <skrzynka> <napis>",
                "usun <skrzynka|klucz> <nazwa>",
                "lista"}) msg(s, "&e/create " + line);
    }

    private void createKey(CommandSender s, List<String> a) {
        a.removeIf(x -> x.equalsIgnoreCase("opening"));
        if (a.size() != 3 || !valid(a.get(0)) || !COLORS.containsKey(a.get(1).toLowerCase(Locale.ROOT))) {
            msg(s, "&cUżycie: /create klucz <nazwa> <kolor> <skrzynka>");
            msg(s, "&7Kolory: " + String.join(", ", COLORS.keySet()));
            return;
        }
        if (!crates.containsKey(id(a.get(2)))) { msg(s, "&cNajpierw stwórz skrzynkę " + a.get(2)); return; }
        keys.put(id(a.get(0)), new Key(a.get(0), a.get(1).toLowerCase(Locale.ROOT), id(a.get(2))));
        save();
        msg(s, "&aStworzono klucz. Daj go: /create daj <gracz> " + a.get(0));
    }

    private void createCrate(CommandSender s, List<String> a) {
        if (!(s instanceof Player p)) { msg(s, "&cTylko w grze."); return; }
        if (a.isEmpty() || !valid(a.get(0))) { msg(s, "&cUżycie: /create skrzynka <nazwa> [napis]"); return; }
        Block b = p.getTargetBlockExact(5);
        if (b == null || !Tag.SHULKER_BOXES.isTagged(b.getType())) { msg(s, "&cMusisz patrzeć na shulkera."); return; }
        Crate old = crateAt(b);
        if (old != null) { msg(s, "&cTen shulker to już skrzynka " + old.name); return; }
        Crate c = crates.computeIfAbsent(id(a.get(0)), k -> {
            Crate n = new Crate();
            n.name = a.get(0);
            n.holo = "&6&lSkrzynka " + a.get(0) + "|&7PPM - otwórz &8| &7LPM - podgląd";
            return n;
        });
        if (a.size() > 1) c.holo = String.join(" ", a.subList(1, a.size()));
        c.blocks.add(loc(b));
        save(); refreshHolograms(c);
        msg(s, "&aShulker jest teraz skrzynką " + c.name);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] args) {
        if (!s.hasPermission("skrzynki.admin")) return List.of();
        List<String> out = new ArrayList<>();
        String first = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 1) out.addAll(List.of("skrzynka", "klucz", "item", "usunitem", "daj", "animacja", "hologram", "usun", "lista"));
        else if (args.length == 2 && List.of("item", "usunitem", "animacja", "hologram").contains(first)) crates.values().forEach(c -> out.add(c.name));
        else if (args.length == 2 && first.equals("daj")) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        else if (args.length == 2 && first.equals("usun")) out.addAll(List.of("skrzynka", "klucz"));
        else if (args.length == 3 && first.equals("daj")) keys.values().forEach(k -> out.add(k.name()));
        else if (args.length == 3 && first.equals("klucz")) out.addAll(COLORS.keySet());
        else if (args.length == 3 && first.equals("animacja")) out.addAll(List.of("tak", "nie"));
        else if (args.length == 4 && first.equals("klucz")) crates.values().forEach(c -> out.add(c.name));
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    // ---------- klucze i otwieranie ----------

    private ItemStack keyItem(Key k) {
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK);
        ItemMeta m = item.getItemMeta();
        m.displayName(text(COLORS.get(k.color()) + "&lKlucz " + k.name()));
        Crate c = crates.get(k.crate());
        m.lore(List.of(text("&7Otwiera skrzynkę: &f" + (c == null ? k.crate() : c.name))));
        m.setItemModel(new NamespacedKey("skrzynki", "key_" + k.color()));
        m.getPersistentDataContainer().set(keyTag, PersistentDataType.STRING, id(k.name()));
        item.setItemMeta(m);
        return item;
    }

    private Key keyOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        String v = item.getItemMeta().getPersistentDataContainer().get(keyTag, PersistentDataType.STRING);
        return v == null ? null : keys.get(v);
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        Block b = e.getClickedBlock();
        if (b == null) return;
        Crate c = crateAt(b);
        if (c == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) { preview(p, c); return; }
        ItemStack hand = p.getInventory().getItemInMainHand();
        Key k = keyOf(hand);
        if (k == null || !k.crate().equals(id(c.name))) { msg(p, "&cPotrzebujesz klucza do tej skrzynki."); return; }
        if (c.rewards.isEmpty()) { msg(p, "&cTa skrzynka jest pusta."); return; }
        if (pending.containsKey(p.getUniqueId())) return;
        hand.setAmount(hand.getAmount() - 1);
        ItemStack won = roll(c).item.clone();
        pending.put(p.getUniqueId(), won);
        if (c.animation) animate(p, c, won);
        else finish(p);
    }

    private Reward roll(Crate c) {
        double total = c.rewards.stream().mapToDouble(r -> r.chance).sum();
        double x = ThreadLocalRandom.current().nextDouble(total);
        for (Reward r : c.rewards) {
            x -= r.chance;
            if (x < 0) return r;
        }
        return c.rewards.get(c.rewards.size() - 1);
    }

    private void animate(Player p, Crate c, ItemStack won) {
        final int steps = 30;
        List<ItemStack> strip = new ArrayList<>();
        for (int i = 0; i < steps + 9; i++) strip.add(roll(c).item.clone());
        strip.set(steps + 4, won.clone()); // ląduje na środku
        Menu menu = new Menu();
        menu.inv = Bukkit.createInventory(menu, 27, text("&8Losowanie: " + c.name));
        ItemStack marker = new ItemStack(Material.LIME_STAINED_GLASS_PANE);
        menu.inv.setItem(4, marker);
        menu.inv.setItem(22, marker);
        p.openInventory(menu.inv);
        new BukkitRunnable() {
            int step = 0, wait = 0, end = 0;
            @Override public void run() {
                if (!p.isOnline() || pending.get(p.getUniqueId()) != won) { cancel(); return; }
                if (wait-- > 0) return;
                if (step > steps) {
                    if (++end >= 20) { finish(p); cancel(); }
                    return;
                }
                for (int i = 0; i < 9; i++) menu.inv.setItem(9 + i, strip.get(step + i));
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
                wait = step / 8;
                step++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void finish(Player p) {
        ItemStack won = pending.remove(p.getUniqueId());
        if (won == null) return;
        Component name = won.hasItemMeta() && won.getItemMeta().hasDisplayName()
                ? won.getItemMeta().displayName()
                : Component.translatable(won.getType().translationKey());
        p.sendMessage(Component.text("Wylosowałeś: ", NamedTextColor.GREEN)
                .append(name).append(Component.text(" x" + won.getAmount(), NamedTextColor.GRAY)));
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
        give(p, won);
    }

    private void give(Player p, ItemStack item) {
        if (p.isDead()) { p.getWorld().dropItem(p.getLocation(), item); return; }
        p.getInventory().addItem(item).values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
    }

    private void preview(Player p, Crate c) {
        Menu menu = new Menu();
        menu.inv = Bukkit.createInventory(menu, 54, text("&8Podgląd: " + c.name));
        double total = c.rewards.stream().mapToDouble(r -> r.chance).sum();
        for (int i = 0; i < c.rewards.size() && i < 54; i++) {
            ItemStack item = c.rewards.get(i).item.clone();
            ItemMeta m = item.getItemMeta();
            List<Component> lore = m.lore() == null ? new ArrayList<>() : new ArrayList<>(m.lore());
            lore.add(text(String.format("&7Nr %d, szansa: &e%.2f%%", i + 1, c.rewards.get(i).chance / total * 100)));
            m.lore(lore);
            item.setItemMeta(m);
            menu.inv.setItem(i, item);
        }
        p.openInventory(menu.inv);
    }

    @EventHandler public void onClick(InventoryClickEvent e) { if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true); }
    @EventHandler public void onDrag(InventoryDragEvent e) { if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true); }
    @EventHandler public void onQuit(PlayerQuitEvent e) { finish(e.getPlayer()); }

    // ---------- ochrona ----------

    @EventHandler(ignoreCancelled = true) public void onBreak(BlockBreakEvent e) { if (crateAt(e.getBlock()) != null) e.setCancelled(true); }
    @EventHandler public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(b -> crateAt(b) != null); }
    @EventHandler public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(b -> crateAt(b) != null); }
    @EventHandler public void onExtend(BlockPistonExtendEvent e) { if (e.getBlocks().stream().anyMatch(b -> crateAt(b) != null)) e.setCancelled(true); }
    @EventHandler public void onRetract(BlockPistonRetractEvent e) { if (e.getBlocks().stream().anyMatch(b -> crateAt(b) != null)) e.setCancelled(true); }
    @EventHandler public void onPlace(BlockPlaceEvent e) { if (keyOf(e.getItemInHand()) != null) e.setCancelled(true); }

    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        for (ItemStack i : e.getInventory().getMatrix())
            if (keyOf(i) != null) { e.getInventory().setResult(null); return; }
    }

    // ---------- hologramy ----------

    @EventHandler
    public void onChunk(ChunkLoadEvent e) {
        Chunk ch = e.getChunk();
        for (Crate c : crates.values())
            for (String s : c.blocks) {
                String[] p = s.split(";");
                if (p[0].equals(ch.getWorld().getName()) && Integer.parseInt(p[1]) >> 4 == ch.getX()
                        && Integer.parseInt(p[3]) >> 4 == ch.getZ()) spawnHologram(c, s);
            }
    }

    private void refreshHolograms(Crate c) { c.blocks.forEach(s -> spawnHologram(c, s)); }

    private void removeHologram(String s) {
        TextDisplay old = holograms.remove(s);
        if (old != null) old.remove();
    }

    private void spawnHologram(Crate c, String s) {
        removeHologram(s);
        String[] p = s.split(";");
        World w = Bukkit.getWorld(p[0]);
        if (w == null) return;
        int x = Integer.parseInt(p[1]), y = Integer.parseInt(p[2]), z = Integer.parseInt(p[3]);
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return;
        holograms.put(s, w.spawn(new Location(w, x + 0.5, y + 1.25, z + 0.5), TextDisplay.class, d -> {
            d.text(text(c.holo.replace("|", "\n")));
            d.setBillboard(Display.Billboard.CENTER);
            d.setPersistent(false);
        }));
    }

    // ---------- dane ----------

    private static Component text(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }
    private static void msg(CommandSender s, String m) { s.sendMessage(text(m)); }
    private static String id(String s) { return s.toLowerCase(Locale.ROOT); }
    private static boolean valid(String s) { return s.matches("[\\p{L}\\p{N}_-]{1,32}"); }
    private static String loc(Block b) { return b.getWorld().getName() + ";" + b.getX() + ";" + b.getY() + ";" + b.getZ(); }
    private static double number(String s) {
        try { return Double.parseDouble(s.replace(',', '.')); } catch (NumberFormatException e) { return -1; }
    }
    private Crate crateAt(Block b) {
        String s = loc(b);
        for (Crate c : crates.values()) if (c.blocks.contains(s)) return c;
        return null;
    }

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "data.yml"));
        ConfigurationSection cs = y.getConfigurationSection("crates");
        if (cs != null) for (String k : cs.getKeys(false)) {
            ConfigurationSection x = cs.getConfigurationSection(k);
            Crate c = new Crate();
            c.name = x.getString("name", k);
            c.holo = x.getString("holo", k);
            c.animation = x.getBoolean("animation");
            c.blocks.addAll(x.getStringList("blocks"));
            ConfigurationSection rs = x.getConfigurationSection("rewards");
            if (rs != null) for (String n : rs.getKeys(false)) {
                ItemStack item = rs.getItemStack(n + ".item");
                if (item != null) c.rewards.add(new Reward(item, rs.getDouble(n + ".chance")));
            }
            crates.put(k, c);
        }
        ConfigurationSection ks = y.getConfigurationSection("keys");
        if (ks != null) for (String k : ks.getKeys(false))
            keys.put(k, new Key(ks.getString(k + ".name"), ks.getString(k + ".color"), ks.getString(k + ".crate")));
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        crates.forEach((k, c) -> {
            String base = "crates." + k + ".";
            y.set(base + "name", c.name);
            y.set(base + "holo", c.holo);
            y.set(base + "animation", c.animation);
            y.set(base + "blocks", c.blocks);
            for (int i = 0; i < c.rewards.size(); i++) {
                y.set(base + "rewards." + i + ".item", c.rewards.get(i).item);
                y.set(base + "rewards." + i + ".chance", c.rewards.get(i).chance);
            }
        });
        keys.forEach((k, v) -> {
            y.set("keys." + k + ".name", v.name());
            y.set("keys." + k + ".color", v.color());
            y.set("keys." + k + ".crate", v.crate());
        });
        try { y.save(new File(getDataFolder(), "data.yml")); }
        catch (IOException e) { getLogger().severe("Nie można zapisać data.yml: " + e.getMessage()); }
    }
}
