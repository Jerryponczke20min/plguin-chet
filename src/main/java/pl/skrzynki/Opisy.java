package pl.skrzynki;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;

import java.util.*;

/** Napis nad wyrzuconym kluczem i kolorowe opisy kluczy z edytorem w GUI. */
final class Opisy implements Listener {

    private static final int LINES = 5, PARTS = 8;

    record Part(NamedTextColor color, String text) {}

    private record Swatch(NamedTextColor color, Material icon, String label) {}
    private static final List<Swatch> SWATCHES = List.of(
            new Swatch(NamedTextColor.WHITE, Material.WHITE_WOOL, "Biały"),
            new Swatch(NamedTextColor.GRAY, Material.LIGHT_GRAY_WOOL, "Szary"),
            new Swatch(NamedTextColor.DARK_GRAY, Material.GRAY_WOOL, "Ciemnoszary"),
            new Swatch(NamedTextColor.BLACK, Material.BLACK_WOOL, "Czarny"),
            new Swatch(NamedTextColor.RED, Material.RED_WOOL, "Czerwony"),
            new Swatch(NamedTextColor.DARK_RED, Material.RED_CONCRETE, "Bordowy"),
            new Swatch(NamedTextColor.GOLD, Material.ORANGE_WOOL, "Złoty"),
            new Swatch(NamedTextColor.YELLOW, Material.YELLOW_WOOL, "Żółty"),
            new Swatch(NamedTextColor.GREEN, Material.LIME_WOOL, "Zielony"),
            new Swatch(NamedTextColor.DARK_GREEN, Material.GREEN_WOOL, "Ciemnozielony"),
            new Swatch(NamedTextColor.AQUA, Material.LIGHT_BLUE_WOOL, "Błękitny"),
            new Swatch(NamedTextColor.DARK_AQUA, Material.CYAN_WOOL, "Morski"),
            new Swatch(NamedTextColor.BLUE, Material.BLUE_WOOL, "Niebieski"),
            new Swatch(NamedTextColor.DARK_BLUE, Material.BLUE_CONCRETE, "Granatowy"),
            new Swatch(NamedTextColor.LIGHT_PURPLE, Material.PINK_WOOL, "Różowy"),
            new Swatch(NamedTextColor.DARK_PURPLE, Material.PURPLE_WOOL, "Fioletowy"));

    private static final class Editor implements InventoryHolder {
        final String key; Inventory inv;
        Editor(String key) { this.key = key; }
        @Override public Inventory getInventory() { return inv; }
    }
    /** part == liczba części w linii oznacza nową część. */
    private static final class Picker implements InventoryHolder {
        final String key, text; final int line, part; Inventory inv;
        Picker(String key, int line, int part, String text) { this.key = key; this.line = line; this.part = part; this.text = text; }
        @Override public Inventory getInventory() { return inv; }
    }
    private record Typing(String key, int line, int part, Inventory anvil) {}

    private final Skrzynki plugin;
    private final Map<String, List<List<Part>>> descriptions = new HashMap<>();
    private final Map<UUID, Typing> typing = new HashMap<>();

    Opisy(Skrzynki plugin) { this.plugin = plugin; }

    // ---------- wygląd klucza ----------

    List<Component> lore(String key) {
        List<Component> lore = new ArrayList<>();
        for (List<Part> line : descriptions.getOrDefault(key, List.of())) {
            TextComponent.Builder b = Component.text().decoration(TextDecoration.ITALIC, false);
            line.forEach(p -> b.append(Component.text(p.text(), p.color())));
            lore.add(b.build());
        }
        return lore;
    }

    private void refresh(Inventory inv) {
        ItemStack[] all = inv.getContents();
        for (int i = 0; i < all.length; i++) {
            Skrzynki.Key k = plugin.keyOf(all[i]);
            if (k == null) continue;
            ItemStack fresh = all[i].clone();
            fresh.setItemMeta(plugin.keyItem(k).getItemMeta());
            if (!fresh.equals(all[i])) inv.setItem(i, fresh);
        }
    }

    @EventHandler
    public void onSpawn(ItemSpawnEvent e) {
        Skrzynki.Key k = plugin.keyOf(e.getEntity().getItemStack());
        if (k == null) return;
        e.getEntity().customName(plugin.keyItem(k).getItemMeta().displayName());
        e.getEntity().setCustomNameVisible(true);
    }

    @EventHandler public void onJoin(PlayerJoinEvent e) { refresh(e.getPlayer().getInventory()); }

    @EventHandler
    public void onOpen(InventoryOpenEvent e) {
        InventoryHolder h = e.getInventory().getHolder();
        if (h instanceof Editor || h instanceof Picker) return;
        refresh(e.getPlayer().getInventory());
        if (!(h instanceof Skrzynki.Editor) && !(h instanceof Skrzynki.Menu)) refresh(e.getInventory()); // edytor dropu trzyma procenty w itemach
    }

    // ---------- GUI ----------

    boolean has(String key) { return !descriptions.getOrDefault(key, List.of()).isEmpty(); }

    void remove(String key) { descriptions.remove(key); }

    void open(Player p, String key) {
        Skrzynki.Key k = plugin.keys.get(key);
        if (k == null) return;
        Editor ed = new Editor(key);
        ed.inv = Bukkit.createInventory(ed, 54, plugin.framedTitle(k.color(), "Opis: " + k.name()));
        List<List<Part>> lines = descriptions.getOrDefault(key, List.of());
        for (int l = 0; l < LINES && l <= lines.size(); l++) {
            List<Part> line = l < lines.size() ? lines.get(l) : List.of();
            for (int i = 0; i < line.size(); i++) {
                Part part = line.get(i);
                ed.inv.setItem(l * 9 + i, icon(Material.PAPER, Component.text(part.text(), part.color()),
                        "&eLPM &7- zmień kolor", "&ePPM &7- zmień tekst", "&cShift + klik &7- usuń"));
            }
            if (line.size() < PARTS)
                ed.inv.setItem(l * 9 + line.size(), icon(Material.LIME_DYE,
                        Skrzynki.text(line.isEmpty() ? "&aNowa linijka " + (l + 1) : "&aDopisz kawałek w tej linijce")));
        }
        ed.inv.setItem(45, icon(Material.BARRIER, Skrzynki.text("&cWyczyść opis"), "&7Shift + klik"));
        ed.inv.setItem(49, plugin.keyItem(k));
        ed.inv.setItem(53, icon(Material.EMERALD, Skrzynki.text("&aGotowe"), "&7Opis zapisuje się sam"));
        p.openInventory(ed.inv);
    }

    private static ItemStack icon(Material type, Component name, String... lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta m = item.getItemMeta();
        m.displayName(name.decoration(TextDecoration.ITALIC, false));
        m.lore(Arrays.stream(lore).map(Skrzynki::text).toList());
        item.setItemMeta(m);
        return item;
    }

    private void pickColor(Player p, String key, int line, int part, String text) {
        Picker pick = new Picker(key, line, part, text);
        pick.inv = Bukkit.createInventory(pick, 18, Skrzynki.text("&8Wybierz kolor"));
        for (int i = 0; i < SWATCHES.size(); i++) {
            Swatch s = SWATCHES.get(i);
            pick.inv.setItem(i, icon(s.icon(), Component.text(text, s.color()), "&7" + s.label()));
        }
        p.openInventory(pick.inv);
    }

    private void type(Player p, String key, int line, int part, String current) {
        InventoryView view = p.openAnvil(null, true);
        if (view == null) return;
        Inventory anvil = view.getTopInventory();
        typing.put(p.getUniqueId(), new Typing(key, line, part, anvil));
        anvil.setItem(0, icon(Material.PAPER, Component.text(current)));
        p.sendMessage(Skrzynki.text("&7Wpisz tekst i kliknij papier po prawej. Spacje też się liczą. Esc anuluje."));
    }

    private void later(Runnable r) { Bukkit.getScheduler().runTask(plugin, r); }

    @EventHandler
    public void onAnvil(PrepareAnvilEvent e) {
        Typing t = typing.get(e.getView().getPlayer().getUniqueId());
        if (t == null || !e.getInventory().equals(t.anvil())) return;
        e.setResult(icon(Material.PAPER, Skrzynki.text("&aDalej: wybierz kolor")));
        if (e.getView() instanceof AnvilView view) view.setRepairCost(0);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        int slot = e.getRawSlot();
        Typing t = typing.get(p.getUniqueId());
        if (t != null && top.equals(t.anvil())) {
            e.setCancelled(true);
            if (slot != 2 || !(e.getView() instanceof AnvilView view)) return;
            String text = view.getRenameText();
            if (text == null || text.isBlank()) { p.sendMessage(Skrzynki.text("&cWpisz jakiś tekst.")); return; }
            later(() -> pickColor(p, t.key(), t.line(), t.part(), text));
        } else if (top.getHolder() instanceof Picker pick) {
            e.setCancelled(true);
            if (slot < 0 || slot >= SWATCHES.size() || !plugin.keys.containsKey(pick.key)) return;
            List<List<Part>> lines = descriptions.computeIfAbsent(pick.key, k -> new ArrayList<>());
            if (pick.line >= lines.size()) lines.add(new ArrayList<>());
            List<Part> line = lines.get(Math.min(pick.line, lines.size() - 1));
            Part part = new Part(SWATCHES.get(slot).color(), pick.text);
            if (pick.part < line.size()) line.set(pick.part, part);
            else if (line.size() < PARTS) line.add(part);
            changed();
            later(() -> open(p, pick.key));
        } else if (top.getHolder() instanceof Editor ed) {
            e.setCancelled(true);
            if (slot == 53) { later(p::closeInventory); return; }
            if (slot == 45) {
                if (e.isShiftClick()) { descriptions.remove(ed.key); changed(); later(() -> open(p, ed.key)); }
                return;
            }
            if (slot < 0 || slot >= LINES * 9 || slot % 9 >= PARTS || e.getCurrentItem() == null) return;
            int l = slot / 9, i = slot % 9;
            List<List<Part>> lines = descriptions.getOrDefault(ed.key, List.of());
            List<Part> line = l < lines.size() ? lines.get(l) : List.of();
            if (i >= line.size()) { later(() -> type(p, ed.key, l, i, "tekst")); return; }
            Part part = line.get(i);
            if (e.isShiftClick()) {
                line.remove(i);
                if (line.isEmpty()) lines.remove(l);
                changed();
                later(() -> open(p, ed.key));
            } else if (e.isRightClick()) later(() -> type(p, ed.key, l, i, part.text()));
            else if (e.isLeftClick()) later(() -> pickColor(p, ed.key, l, i, part.text()));
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        InventoryHolder h = e.getView().getTopInventory().getHolder();
        Typing t = typing.get(e.getWhoClicked().getUniqueId());
        if (h instanceof Editor || h instanceof Picker || (t != null && e.getView().getTopInventory().equals(t.anvil())))
            e.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        Typing t = typing.get(e.getPlayer().getUniqueId());
        if (t == null || !e.getInventory().equals(t.anvil())) return;
        t.anvil().clear(); // papier nie może wrócić do gracza
        typing.remove(e.getPlayer().getUniqueId());
    }

    /** Przy wyłączaniu pluginu zamyka GUI, żeby nie dało się z nich wyjąć itemów. */
    void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Typing t = typing.remove(p.getUniqueId());
            InventoryHolder h = p.getOpenInventory().getTopInventory().getHolder();
            if (t != null) t.anvil().clear();
            if (t != null || h instanceof Editor || h instanceof Picker) p.closeInventory();
        }
    }

    // ---------- dane ----------

    private void changed() {
        plugin.save();
        Bukkit.getOnlinePlayers().forEach(p -> refresh(p.getInventory()));
    }

    void load(YamlConfiguration y) {
        ConfigurationSection ks = y.getConfigurationSection("keys");
        if (ks == null) return;
        for (String key : ks.getKeys(false)) {
            List<List<Part>> lines = new ArrayList<>();
            for (Object raw : ks.getList(key + ".opis", List.of())) {
                if (!(raw instanceof List<?> parts)) continue;
                List<Part> line = new ArrayList<>();
                for (Object o : parts) {
                    String[] s = o.toString().split("\\|", 2);
                    NamedTextColor color = NamedTextColor.NAMES.value(s[0]);
                    if (s.length == 2 && color != null) line.add(new Part(color, s[1]));
                }
                if (!line.isEmpty()) lines.add(line);
            }
            if (!lines.isEmpty()) descriptions.put(key, lines);
        }
    }

    void save(YamlConfiguration y, String key) {
        if (!has(key)) return;
        y.set("keys." + key + ".opis", descriptions.get(key).stream()
                .map(line -> line.stream().map(p -> NamedTextColor.NAMES.key(p.color()) + "|" + p.text()).toList())
                .toList());
    }
}
