package pl.skrzynki;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitRunnable;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/** Podgląd z przyciskami, otwieranie pojedyncze i masowe. */
final class Otwieranie implements Listener {

    private static final int PER_PAGE = 45, MAX_MASS = 8;

    private final Skrzynki plugin;
    private final Map<UUID, List<ItemStack>> pending = new HashMap<>(); // wygrane czekające na koniec animacji

    Otwieranie(Skrzynki plugin) { this.plugin = plugin; }

    // ---------- układ ----------

    /** Kolumny wyśrodkowane w rzędzie; przy parzystej liczbie środek zostaje pusty. */
    private static int[] columns(int n) {
        int[] out = new int[n];
        for (int i = 0; i < n; i++)
            out[i] = n % 2 == 1 || n == 9 ? (9 - n) / 2 + i : (i < n / 2 ? 4 - n / 2 + i : 5 + i - n / 2);
        return out;
    }

    /** Sloty dla nagród: wyśrodkowane w pionie i poziomie w pięciu górnych rzędach. */
    private static List<Integer> centered(int count) {
        int perRow = count <= 35 ? 7 : 9;
        int rows = (count + perRow - 1) / perRow;
        int top = (5 - rows) / 2;
        List<Integer> slots = new ArrayList<>();
        for (int r = 0; r < rows; r++)
            for (int col : columns(Math.min(perRow, count - r * perRow))) slots.add((top + r) * 9 + col);
        return slots;
    }

    private Skrzynki.Menu menu(Skrzynki.Crate c) {
        Skrzynki.Menu menu = new Skrzynki.Menu();
        menu.inv = Bukkit.createInventory(menu, 54, plugin.framedTitle(c.gui == null ? "brown" : c.gui, c.name));
        return menu;
    }

    private static ItemStack button(Material type, int amount, String name, TextColor color, String lore) {
        ItemStack item = new ItemStack(type, amount);
        ItemMeta m = item.getItemMeta();
        m.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        m.lore(List.of(Component.text(lore, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        item.setItemMeta(m);
        return item;
    }

    private static ItemStack marker() {
        ItemStack item = new ItemStack(Material.LIME_STAINED_GLASS_PANE);
        ItemMeta m = item.getItemMeta();
        m.setHideTooltip(true);
        item.setItemMeta(m);
        return item;
    }

    // ---------- menu ----------

    void preview(Player p, Skrzynki.Crate c, int page) {
        Skrzynki.Menu menu = menu(c);
        menu.crate = c;
        int pages = Math.max(1, (c.rewards.size() + PER_PAGE - 1) / PER_PAGE);
        menu.page = Math.max(0, Math.min(page, pages - 1));
        int from = menu.page * PER_PAGE;
        int count = Math.min(PER_PAGE, c.rewards.size() - from);
        double total = c.rewards.stream().mapToDouble(r -> r.chance).sum();
        List<Integer> slots = centered(count);
        for (int i = 0; i < count; i++) {
            Skrzynki.Reward reward = c.rewards.get(from + i);
            ItemStack item = reward.item.clone();
            ItemMeta m = item.getItemMeta();
            List<Component> lore = m.lore() == null ? new ArrayList<>() : new ArrayList<>(m.lore());
            lore.add(Skrzynki.text("&7Nr " + (from + i + 1) + ", szansa: &e" + Skrzynki.percent(reward.chance / total * 100) + "%"));
            m.lore(lore);
            item.setItemMeta(m);
            menu.inv.setItem(slots.get(i), item);
        }
        String hint = "Kliknij prawym przyciskiem myszy, aby otworzyć";
        ItemStack animated = button(Material.GREEN_BANNER, 1, "Otwórz z animacją", NamedTextColor.GREEN, hint);
        ItemStack instant = button(Material.PURPLE_BANNER, 1, "Otwórz bez animacji", NamedTextColor.LIGHT_PURPLE, hint);
        menu.inv.setItem(46, animated);
        menu.inv.setItem(47, animated);
        menu.inv.setItem(49, button(Material.CHEST_MINECART, 1, "Otwieranie masowe", NamedTextColor.GOLD, hint));
        menu.inv.setItem(51, instant);
        menu.inv.setItem(52, instant);
        if (menu.page > 0) menu.inv.setItem(45, button(Material.ARROW, 1, "Poprzednia strona", NamedTextColor.YELLOW, "Kliknij"));
        if (menu.page < pages - 1) menu.inv.setItem(53, button(Material.ARROW, 1, "Następna strona", NamedTextColor.YELLOW, "Kliknij"));
        p.openInventory(menu.inv);
    }

    private void massMenu(Player p, Skrzynki.Crate c) {
        Skrzynki.Menu menu = menu(c);
        menu.crate = c;
        menu.mass = true;
        int[] cols = columns(MAX_MASS - 1);
        for (int n = 2; n <= MAX_MASS; n++)
            menu.inv.setItem(18 + cols[n - 2], button(Material.CHEST_MINECART, n,
                    "Otwórz " + n + (n < 5 ? " skrzynki" : " skrzynek"), NamedTextColor.GOLD,
                    "Kliknij prawym przyciskiem myszy, aby otworzyć"));
        menu.inv.setItem(49, button(Material.ARROW, 1, "Wróć", NamedTextColor.YELLOW, "Kliknij"));
        p.openInventory(menu.inv);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        if (!(e.getView().getTopInventory().getHolder() instanceof Skrzynki.Menu menu)) return;
        e.setCancelled(true);
        Skrzynki.Crate c = menu.crate;
        int slot = e.getRawSlot();
        if (c == null || slot < 0 || slot >= 54 || e.getCurrentItem() == null) return; // animacja nie ma przycisków
        boolean right = e.isRightClick();
        Runnable action = null;
        if (menu.mass) {
            if (slot == 49) action = () -> preview(p, c, 0);
            else if (right && slot / 9 == 2) {
                int amount = e.getCurrentItem().getAmount();
                action = () -> open(p, c, amount, true);
            }
        } else if (slot == 45) action = () -> preview(p, c, menu.page - 1);
        else if (slot == 53) action = () -> preview(p, c, menu.page + 1);
        else if (right && (slot == 46 || slot == 47)) action = () -> open(p, c, 1, true);
        else if (right && slot == 49) action = () -> massMenu(p, c);
        else if (right && (slot == 51 || slot == 52)) action = () -> open(p, c, 1, false);
        if (action != null) Bukkit.getScheduler().runTask(plugin, action);
    }

    // ---------- otwieranie ----------

    private boolean matches(ItemStack item, Skrzynki.Crate c) {
        Skrzynki.Key k = plugin.keyOf(item);
        return k != null && k.crate().equals(Skrzynki.id(c.name));
    }

    private void open(Player p, Skrzynki.Crate c, int amount, boolean animated) {
        if (!p.isOnline() || plugin.crates.get(Skrzynki.id(c.name)) != c) { p.closeInventory(); return; }
        if (pending.containsKey(p.getUniqueId())) { Skrzynki.msg(p, "&cPoczekaj na koniec losowania."); return; }
        if (c.rewards.isEmpty()) { Skrzynki.msg(p, "&cTa skrzynka jest pusta."); return; }
        ItemStack[] contents = p.getInventory().getContents();
        int owned = 0;
        for (ItemStack item : contents) if (matches(item, c)) owned += item.getAmount();
        if (owned < amount) {
            p.closeInventory();
            p.showTitle(Title.title(
                    Component.text("Nie posiadasz klucza", NamedTextColor.RED),
                    Component.text("do tej skrzynki • Zakup go na serwerowym shopie", NamedTextColor.RED),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(1050), Duration.ZERO)));
            return;
        }
        int left = amount;
        for (int i = 0; i < contents.length && left > 0; i++) {
            if (!matches(contents[i], c)) continue;
            int take = Math.min(left, contents[i].getAmount());
            left -= take;
            ItemStack rest = contents[i].clone();
            rest.setAmount(rest.getAmount() - take);
            p.getInventory().setItem(i, rest.getAmount() > 0 ? rest : null);
        }
        List<ItemStack> won = new ArrayList<>();
        for (int i = 0; i < amount; i++) won.add(roll(c));
        pending.put(p.getUniqueId(), won);
        if (!animated) finish(p);
        else animate(p, c, won);
    }

    private ItemStack roll(Skrzynki.Crate c) {
        double x = ThreadLocalRandom.current().nextDouble(c.rewards.stream().mapToDouble(r -> r.chance).sum());
        for (Skrzynki.Reward r : c.rewards) {
            x -= r.chance;
            if (x < 0) return r.item.clone();
        }
        return c.rewards.get(c.rewards.size() - 1).item.clone();
    }

    /** Jedna skrzynka: poziomy pasek. Kilka: osobny pionowy bęben dla każdej. */
    private void animate(Player p, Skrzynki.Crate c, List<ItemStack> won) {
        Skrzynki.Menu menu = menu(c);
        Inventory inv = menu.inv;
        boolean single = won.size() == 1;
        int[] cols = columns(won.size());
        List<List<ItemStack>> reels = new ArrayList<>();
        int[] stops = new int[won.size()];
        for (int i = 0; i < won.size(); i++) {
            stops[i] = single ? 30 : 20 + 3 * i;
            List<ItemStack> reel = new ArrayList<>();
            for (int n = 0; n < stops[i] + (single ? 9 : 5); n++) reel.add(roll(c));
            reel.set(stops[i] + (single ? 4 : 2), won.get(i).clone()); // to zatrzyma się na środku
            reels.add(reel);
        }
        if (single) {
            inv.setItem(13, marker());
            inv.setItem(31, marker());
        } else {
            for (int col = 0; col < 9; col++) inv.setItem(18 + col, marker());
            for (int col : cols) inv.setItem(45 + col, marker());
        }
        p.openInventory(inv);
        int last = stops[stops.length - 1];
        new BukkitRunnable() {
            int step = 0, wait = 0, end = 0;
            @Override public void run() {
                if (!p.isOnline() || pending.get(p.getUniqueId()) != won) { cancel(); return; }
                if (wait-- > 0) return;
                if (step > last) {
                    if (++end >= 20) { finish(p); cancel(); }
                    return;
                }
                if (single) {
                    for (int i = 0; i < 9; i++) inv.setItem(18 + i, reels.get(0).get(step + i));
                } else {
                    for (int r = 0; r < reels.size(); r++) {
                        if (step > stops[r]) continue;
                        for (int row = 0; row < 5; row++) inv.setItem(row * 9 + cols[r], reels.get(r).get(step + row));
                    }
                }
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.4f, 1.5f);
                wait = step / 8;
                step++;
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    private void finish(Player p) {
        List<ItemStack> won = pending.remove(p.getUniqueId());
        if (won == null) return;
        for (ItemStack item : won) {
            Component name = item.hasItemMeta() && item.getItemMeta().hasDisplayName()
                    ? item.getItemMeta().displayName()
                    : Component.translatable(item.getType().translationKey());
            p.sendMessage(Component.text("Wylosowałeś: ", NamedTextColor.GREEN)
                    .append(name).append(Component.text(" x" + item.getAmount(), NamedTextColor.GRAY)));
            plugin.give(p, item);
        }
        p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
    }

    @EventHandler public void onQuit(PlayerQuitEvent e) { finish(e.getPlayer()); }

    void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            finish(p);
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Skrzynki.Menu) p.closeInventory();
        }
    }
}
