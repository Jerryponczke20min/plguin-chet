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
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.event.player.PlayerDropItemEvent;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class Skrzynki extends JavaPlugin implements Listener {

    private static final Map<String, String> COLORS = new LinkedHashMap<>();
    static {
        COLORS.put("pink", "&d"); COLORS.put("green", "&a"); COLORS.put("blue", "&9");
        COLORS.put("purple", "&5"); COLORS.put("gold", "&6"); COLORS.put("red", "&c");
        COLORS.put("aqua", "&b"); COLORS.put("white", "&f");
    }

    // kolejność = znaki \uE000.. w paczce tekstur
    private static final List<String> GUI_COLORS = List.of("pink", "green", "blue", "purple", "gold", "red", "aqua", "white", "brown");

    static final class Reward { ItemStack item; double chance; int slot;
        Reward(ItemStack i, double c, int s) { item = i; chance = c; slot = s; } }
    static final class Editor implements InventoryHolder {
        Inventory inv; String crate;
        @Override public Inventory getInventory() { return inv; }
    }
    static final class Prompt {
        final String crate; final int slot; Inventory anvil;
        Prompt(String c, int s) { crate = c; slot = s; }
    }
    static final class Crate {
        String name, holo, gui, holoColor; // holo = własny napis, null = nazwa // gui = kolor podglądu, null = zwykła skrzynia
        final List<String> blocks = new ArrayList<>();
        final List<Reward> rewards = new ArrayList<>();
    }
    record Key(String name, String color, String crate) {}

    static final class Menu implements InventoryHolder {
        Inventory inv;
        Crate crate; int page; boolean mass; // crate == null: trwa animacja
        @Override public Inventory getInventory() { return inv; }
    }

    private static final net.kyori.adventure.key.Key GUI_FONT = net.kyori.adventure.key.Key.key("skrzynki", "gui");

    final Map<String, Crate> crates = new LinkedHashMap<>();
    final Map<String, Key> keys = new LinkedHashMap<>();
    private final Map<String, TextDisplay> holograms = new HashMap<>();
    private final Map<UUID, Prompt> prompts = new HashMap<>();
    private NamespacedKey keyTag, chanceTag;
    private final Hologram hologram = new Hologram(this);
    private final Opisy opisy = new Opisy(this);
    private final Otwieranie otwieranie = new Otwieranie(this);

    @Override
    public void onEnable() {
        keyTag = new NamespacedKey(this, "key");
        chanceTag = new NamespacedKey(this, "chance");
        load();
        getServer().getPluginManager().registerEvents(opisy, this);
        getServer().getPluginManager().registerEvents(hologram, this);
        getServer().getPluginManager().registerEvents(otwieranie, this);
        getServer().getPluginManager().registerEvents(this, this);
        crates.values().forEach(this::refreshHolograms);
    }

    @Override
    public void onDisable() {
        opisy.shutdown();
        hologram.shutdown();
        otwieranie.shutdown();
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top.getHolder() instanceof Editor ed) { saveEditor(ed); p.closeInventory(); strip(p); }
            Prompt pr = prompts.remove(p.getUniqueId());
            if (pr != null) { pr.anvil.clear(); p.closeInventory(); }
        }
        holograms.values().forEach(TextDisplay::remove);
        holograms.clear();
    }

    // ---------- komendy ----------

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        if (!s.hasPermission("skrzynki.admin")) { msg(s, "&cBrak uprawnień."); return true; }
        if (cmd.getName().equalsIgnoreCase("skrzynka")) {
            Crate c = args.length == 2 && args[1].equalsIgnoreCase("drop") ? crates.get(id(args[0])) : null;
            if (!(s instanceof Player p) || args.length != 2 || !args[1].equalsIgnoreCase("drop")) msg(s, "&cUżycie w grze: /skrzynka <nazwa> drop");
            else if (c == null) msg(s, "&cNie ma skrzynki " + args[0] + ". Stwórz ją: /create podglad " + args[0] + " green");
            else openEditor(p, c);
            return true;
        }
        List<String> a = new ArrayList<>(Arrays.asList(args));
        if (!a.isEmpty() && a.get(0).equalsIgnoreCase("new")) a.remove(0);
        if (a.isEmpty()) { help(s); return true; }
        String sub = a.remove(0).toLowerCase(Locale.ROOT);
        switch (sub) {
            case "klucz", "klucze" -> createKey(s, a);
            case "skrzynka" -> createCrate(s, a);
            case "hologram" -> {
                Crate c = a.isEmpty() ? null : crates.get(id(a.get(0)));
                String option = a.size() > 1 ? a.get(1).toLowerCase(Locale.ROOT) : null;
                if (c == null || !(s instanceof Player p)) { msg(s, "&cUżycie w grze: /create hologram <skrzynka> [kolor]"); break; }
                if (option == null) hologram.openPicker(p, c);
                else if (option.equals("napis")) {
                    c.holo = a.size() > 2 ? String.join(" ", a.subList(2, a.size())) : null;
                    save(); refreshHolograms(c); msg(s, "&aZmieniono napis hologramu.");
                } else if (Hologram.STYLES.containsKey(option)) hologram.setColor(p, c, option);
                else msg(s, "&7Kolory: " + String.join(", ", Hologram.STYLES.keySet()));
            }
            case "podglad" -> createPreview(s, a);
            case "opis" -> {
                Key k = a.size() == 1 ? keys.get(id(a.get(0))) : null;
                if (k == null || !(s instanceof Player p)) { msg(s, "&cUżycie w grze: /create opis <nazwa klucza>"); break; }
                opisy.open(p, id(k.name()));
            }
            case "item" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                if (c == null || !(s instanceof Player p)) { msg(s, "&cUżycie: /create item <skrzynka> <szansa>"); break; }
                double chance = number(a.get(1));
                ItemStack hand = p.getInventory().getItemInMainHand();
                if (!(chance > 0) || chance > 1_000_000 || hand.getType().isAir()) { msg(s, "&cTrzymaj item i podaj szansę większą od 0."); break; }
                if (c.rewards.size() >= 54) { msg(s, "&cMaksymalnie 54 nagrody."); break; }
                if (editing(id(c.name))) { msg(s, "&cZamknij najpierw edytor dropu."); break; }
                c.rewards.add(new Reward(hand.clone(), chance, freeSlot(c)));
                c.rewards.sort(Comparator.comparingInt(r -> r.slot));
                save(); msg(s, "&aDodano nagrodę nr " + c.rewards.size());
            }
            case "usunitem" -> {
                Crate c = a.size() < 2 ? null : crates.get(id(a.get(0)));
                int n = a.size() < 2 ? 0 : (int) number(a.get(1));
                if (c == null || n < 1 || n > c.rewards.size()) { msg(s, "&cUżycie: /create usunitem <skrzynka> <numer>"); break; }
                if (editing(id(c.name))) { msg(s, "&cZamknij najpierw edytor dropu."); break; }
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
                    opisy.remove(id(a.get(1)));
                    msg(s, keys.remove(id(a.get(1))) != null ? "&aUsunięto klucz." : "&cNie ma takiego klucza.");
                } else if (a.get(0).equalsIgnoreCase("skrzynka")) {
                    Crate c = crates.remove(id(a.get(1)));
                    if (c != null) c.blocks.forEach(this::removeHologram);
                    msg(s, c != null ? "&aUsunięto skrzynkę." : "&cNie ma takiej skrzynki.");
                } else msg(s, "&cWybierz: skrzynka albo klucz.");
                save();
            }
            case "lista" -> {
                crates.values().forEach(c -> msg(s, "&eSkrzynka " + c.name + " &7(nagród: " + c.rewards.size() + ", podgląd: " + (c.gui == null ? "zwykły" : c.gui) + ")"));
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
                "podglad <skrzynka> <kolor>",
                "hologram <skrzynka> [kolor]",
                "hologram <skrzynka> napis <tekst>",
                "usun <skrzynka|klucz> <nazwa>",
                "opis <nazwa klucza>",
                "lista"}) msg(s, "&e/create " + line);
    }

    private Crate newCrate(String name) {
        Crate n = new Crate();
        n.name = name;
        return n;
    }

    private void createPreview(CommandSender s, List<String> a) {
        String color = a.size() == 2 ? a.get(1).toLowerCase(Locale.ROOT) : "";
        if (a.size() != 2 || !valid(a.get(0)) || !GUI_COLORS.contains(color)) {
            msg(s, "&cUżycie: /create podglad <nazwa> <kolor>");
            msg(s, "&7Kolory: " + String.join(", ", GUI_COLORS));
            return;
        }
        Crate c = crates.computeIfAbsent(id(a.get(0)), k -> newCrate(a.get(0)));
        c.gui = color;
        save(); refreshHolograms(c);
        msg(s, "&aUstawiono podgląd " + c.name + " (" + color + ").");
        if (s instanceof Player p) preview(p, c);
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
        Crate c = crates.computeIfAbsent(id(a.get(0)), k -> newCrate(a.get(0)));
        if (a.size() > 1) c.holo = String.join(" ", a.subList(1, a.size()));
        c.blocks.add(loc(b));
        save(); refreshHolograms(c);
        msg(s, "&aShulker jest teraz skrzynką " + c.name);
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String alias, String[] args) {
        if (!s.hasPermission("skrzynki.admin")) return List.of();
        List<String> out = new ArrayList<>();
        if (cmd.getName().equalsIgnoreCase("skrzynka")) {
            if (args.length == 1) crates.values().forEach(c -> out.add(c.name));
            else if (args.length == 2) out.add("drop");
            out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT)));
            return out;
        }
        String first = args[0].toLowerCase(Locale.ROOT);
        if (args.length == 1) out.addAll(List.of("skrzynka", "klucz", "item", "usunitem", "daj", "podglad", "opis", "hologram", "usun", "lista"));
        else if (args.length == 2 && List.of("item", "usunitem", "podglad", "hologram").contains(first)) crates.values().forEach(c -> out.add(c.name));
        else if (args.length == 3 && first.equals("hologram")) { out.addAll(Hologram.STYLES.keySet()); out.add("napis"); }
        else if (args.length == 2 && first.equals("opis")) keys.values().forEach(k -> out.add(k.name()));
        else if (args.length == 2 && first.equals("daj")) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        else if (args.length == 2 && first.equals("usun")) out.addAll(List.of("skrzynka", "klucz"));
        else if (args.length == 3 && first.equals("daj")) keys.values().forEach(k -> out.add(k.name()));
        else if (args.length == 3 && first.equals("klucz")) out.addAll(COLORS.keySet());
        else if (args.length == 3 && first.equals("podglad")) out.addAll(GUI_COLORS);
        else if (args.length == 4 && first.equals("klucz")) crates.values().forEach(c -> out.add(c.name));
        String last = args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    // ---------- klucze i podgląd ----------

    ItemStack keyItem(Key k) {
        ItemStack item = new ItemStack(Material.TRIPWIRE_HOOK);
        ItemMeta m = item.getItemMeta();
        m.displayName(text(COLORS.get(k.color()) + "&lKlucz " + k.name()));
        Crate c = crates.get(k.crate());
        m.lore(opisy.has(id(k.name())) ? opisy.lore(id(k.name()))
                : List.of(text("&7Otwiera skrzynkę: &f" + (c == null ? k.crate() : c.name))));
        m.setItemModel(new NamespacedKey("skrzynki", "key_" + k.color()));
        m.getPersistentDataContainer().set(keyTag, PersistentDataType.STRING, id(k.name()));
        item.setItemMeta(m);
        return item;
    }

    Key keyOf(ItemStack item) {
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
        if (e.getAction() == Action.LEFT_CLICK_BLOCK) preview(p, c);
        else if (e.getAction() == Action.RIGHT_CLICK_BLOCK) {
            Key k = keyOf(p.getInventory().getItemInMainHand());
            if (k == null) p.sendActionBar(text("&7Weź klucz do ręki i kliknij PPM albo kliknij LPM, aby zobaczyć drop."));
            else if (!k.crate().equals(id(c.name))) p.sendActionBar(text("&cTen klucz nie pasuje do tej skrzynki."));
            else otwieranie.open(p, c, 1, true);
        }
    }

    void give(Player p, ItemStack item) {
        if (p.isDead()) { p.getWorld().dropItem(p.getLocation(), item); return; }
        p.getInventory().addItem(item).values().forEach(left -> p.getWorld().dropItem(p.getLocation(), left));
    }

    private void preview(Player p, Crate c) { otwieranie.preview(p, c, 0); }

    @EventHandler public void onClick(InventoryClickEvent e) { if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true); }
    @EventHandler public void onDrag(InventoryDragEvent e) { if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true); }

    /** Tło GUI to obrazek z paczki tekstur wstawiony w tytuł, na nim nazwa skrzynki. */
    Component framedTitle(String colorName, String title) {
        int color = GUI_COLORS.indexOf(colorName);
        if (color < 0) return text("&8" + title);
        int width = textWidth(title);
        // tytuł zaczyna się na x=8, obrazek przesuwa kursor o 177, nazwę centrujemy na x=88
        String background = space(-8) + (char) (0xE000 + color);
        String back = space(88 - width / 2 - 177);
        return Component.text()
                .append(Component.text(background, NamedTextColor.WHITE).font(GUI_FONT))
                .append(Component.text(back).font(GUI_FONT))
                .append(Component.text(title, NamedTextColor.WHITE))
                .build();
    }

    /** Ujemne przesunięcie złożone ze znaków \uF800 (-1) do \uF807 (-128). */
    private static String space(int pixels) {
        StringBuilder out = new StringBuilder();
        int left = -pixels;
        for (int bit = 7; bit >= 0; bit--)
            while (left >= 1 << bit) { out.append((char) (0xF800 + bit)); left -= 1 << bit; }
        return out.toString();
    }

    private static int textWidth(String s) {
        int w = 0;
        for (char ch : s.toCharArray())
            w += ch == 'i' ? 2 : ch == 'l' ? 3 : ch == 'I' || ch == 't' ? 4 : ch == 'f' || ch == 'k' ? 5 : 6;
        return w;
    }

    // ---------- edytor dropu ----------

    private boolean editing(String crate) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Editor e && e.crate.equals(crate)) return true;
            Prompt pr = prompts.get(p.getUniqueId());
            if (pr != null && pr.crate.equals(crate)) return true;
        }
        return false;
    }

    private int freeSlot(Crate c) {
        int slot = 0;
        for (Reward r : c.rewards) { if (r.slot != slot) break; slot++; }
        return slot;
    }

    private void openEditor(Player p, Crate c) {
        if (editing(id(c.name))) { msg(p, "&cKtoś już edytuje tę skrzynkę."); return; }
        Editor ed = new Editor();
        ed.crate = id(c.name);
        ed.inv = Bukkit.createInventory(ed, 54, text("&8Drop: " + c.name));
        for (Reward r : c.rewards) ed.inv.setItem(r.slot, tag(r.item, r.chance));
        p.openInventory(ed.inv);
        msg(p, "&7Układaj itemy jak chcesz. &eShift + klik &7na itemie ustawia procent. Nowy item ma 1%.");
    }

    private ItemStack tag(ItemStack original, double chance) {
        ItemStack item = original.clone();
        ItemMeta m = item.getItemMeta();
        m.getPersistentDataContainer().set(chanceTag, PersistentDataType.DOUBLE, chance);
        item.setItemMeta(m);
        return item;
    }

    private ItemStack untag(ItemStack original) {
        if (original == null || !original.hasItemMeta()
                || !original.getItemMeta().getPersistentDataContainer().has(chanceTag)) return original;
        ItemStack item = original.clone();
        ItemMeta m = item.getItemMeta();
        m.getPersistentDataContainer().remove(chanceTag);
        item.setItemMeta(m);
        return item;
    }

    private double chanceOf(ItemStack item) {
        if (!item.hasItemMeta()) return 1;
        return item.getItemMeta().getPersistentDataContainer().getOrDefault(chanceTag, PersistentDataType.DOUBLE, 1.0);
    }

    /** Usuwa ukryty znacznik z itemów, które trafiły z edytora do ekwipunku. */
    private void strip(Player p) {
        ItemStack[] all = p.getInventory().getContents();
        for (int i = 0; i < all.length; i++)
            if (all[i] != null) p.getInventory().setItem(i, untag(all[i]));
        p.setItemOnCursor(untag(p.getItemOnCursor()));
    }

    private void saveEditor(Editor ed) {
        Crate c = crates.get(ed.crate);
        if (c == null) return;
        c.rewards.clear();
        for (int i = 0; i < ed.inv.getSize(); i++) {
            ItemStack item = ed.inv.getItem(i);
            if (item != null && !item.getType().isAir()) c.rewards.add(new Reward(untag(item), chanceOf(item), i));
        }
        save();
    }

    private void openPrompt(Player p, Prompt pr) {
        InventoryView view = p.openAnvil(null, true);
        if (view == null) return;
        pr.anvil = view.getTopInventory();
        prompts.put(p.getUniqueId(), pr);
        ItemStack paper = new ItemStack(Material.PAPER);
        ItemMeta m = paper.getItemMeta();
        m.displayName(Component.text("1"));
        paper.setItemMeta(m);
        pr.anvil.setItem(0, paper);
        msg(p, "&7Wpisz procent (np. 0.0001) i kliknij papier po prawej. Esc anuluje.");
    }

    @EventHandler
    public void onAnvil(PrepareAnvilEvent e) {
        if (!(e.getView().getPlayer() instanceof Player p)) return;
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr == null || !e.getInventory().equals(pr.anvil)) return;
        ItemStack result = new ItemStack(Material.PAPER);
        ItemMeta m = result.getItemMeta();
        m.displayName(text("&aZapisz"));
        result.setItemMeta(m);
        e.setResult(result);
        if (e.getView() instanceof AnvilView view) view.setRepairCost(0);
    }

    @EventHandler
    public void onEditorClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        Inventory top = e.getView().getTopInventory();
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr != null && top.equals(pr.anvil)) {
            e.setCancelled(true);
            if (e.getRawSlot() != 2 || !(e.getView() instanceof AnvilView view)) return;
            String typed = view.getRenameText();
            double chance = typed == null ? -1 : number(typed.replace("%", "").trim());
            if (!(chance > 0 && chance <= 100)) { msg(p, "&cPodaj liczbę większą od 0, maksymalnie 100."); return; }
            getServer().getScheduler().runTask(this, () -> {
                p.closeInventory();
                Crate c = crates.get(pr.crate);
                if (c == null) return;
                for (Reward r : c.rewards) if (r.slot == pr.slot) r.chance = chance;
                save();
                double sum = c.rewards.stream().mapToDouble(r -> r.chance).sum();
                msg(p, "&aUstawiono " + percent(chance) + "%. Suma wszystkich: " + percent(sum) + "%");
                openEditor(p, c);
            });
            return;
        }
        if (top.getHolder() instanceof Editor ed && e.isShiftClick() && top.equals(e.getClickedInventory())) {
            e.setCancelled(true);
            ItemStack item = e.getCurrentItem();
            if (item == null || item.getType().isAir()) return;
            if (!e.getCursor().getType().isAir()) { msg(p, "&cNajpierw odłóż item z kursora."); return; }
            Prompt next = new Prompt(ed.crate, e.getSlot());
            getServer().getScheduler().runTask(this, () -> {
                p.closeInventory(); // zapisuje układ
                openPrompt(p, next);
            });
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent e) {
        if (!(e.getPlayer() instanceof Player p)) return;
        Prompt pr = prompts.get(p.getUniqueId());
        if (pr != null && e.getInventory().equals(pr.anvil)) {
            pr.anvil.clear(); // papier nie może wrócić do gracza
            prompts.remove(p.getUniqueId());
        } else if (e.getInventory().getHolder() instanceof Editor ed) {
            saveEditor(ed);
            strip(p);
            getServer().getScheduler().runTask(this, () -> strip(p));
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        e.getItemDrop().setItemStack(untag(e.getItemDrop().getItemStack()));
    }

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

    void refreshHolograms(Crate c) { c.blocks.forEach(s -> spawnHologram(c, s)); }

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
        holograms.put(s, w.spawn(new Location(w, x + 0.5, y + 1.2, z + 0.5), TextDisplay.class, d -> Hologram.style(d, c)));
    }

    // ---------- dane ----------

    static Component text(String s) {
        return LegacyComponentSerializer.legacyAmpersand().deserialize(s).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }
    static void msg(CommandSender s, String m) { s.sendMessage(text(m)); }
    static String id(String s) { return s.toLowerCase(Locale.ROOT); }
    private static boolean valid(String s) { return s.matches("[\\p{L}\\p{N}_-]{1,32}"); }
    private static String loc(Block b) { return b.getWorld().getName() + ";" + b.getX() + ";" + b.getY() + ";" + b.getZ(); }
    private static double number(String s) {
        try {
            double d = Double.parseDouble(s.replace(',', '.'));
            return Double.isFinite(d) ? d : -1;
        } catch (NumberFormatException e) { return -1; }
    }
    static String percent(double d) {
        return new java.math.BigDecimal(d).round(new java.math.MathContext(6)).stripTrailingZeros().toPlainString();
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
            c.holo = x.getString("holo");
            if (c.holo != null && c.holo.startsWith("&6&lSkrzynka ")) c.holo = null; // stary domyślny napis
            c.holoColor = x.getString("holoColor");
            c.gui = x.getString("gui");
            c.blocks.addAll(x.getStringList("blocks"));
            ConfigurationSection rs = x.getConfigurationSection("rewards");
            if (rs != null) for (String n : rs.getKeys(false)) {
                ItemStack item = rs.getItemStack(n + ".item");
                if (item != null) c.rewards.add(new Reward(item, rs.getDouble(n + ".chance"), rs.getInt(n + ".slot", c.rewards.size())));
            }
            c.rewards.sort(Comparator.comparingInt(r -> r.slot));
            crates.put(k, c);
        }
        opisy.load(y);
        ConfigurationSection ks = y.getConfigurationSection("keys");
        if (ks != null) for (String k : ks.getKeys(false))
            keys.put(k, new Key(ks.getString(k + ".name"), ks.getString(k + ".color"), ks.getString(k + ".crate")));
    }

    void save() {
        YamlConfiguration y = new YamlConfiguration();
        crates.forEach((k, c) -> {
            String base = "crates." + k + ".";
            y.set(base + "name", c.name);
            y.set(base + "holo", c.holo);
            y.set(base + "holoColor", c.holoColor);
            y.set(base + "gui", c.gui);
            y.set(base + "blocks", c.blocks);
            for (int i = 0; i < c.rewards.size(); i++) {
                y.set(base + "rewards." + i + ".item", c.rewards.get(i).item);
                y.set(base + "rewards." + i + ".chance", c.rewards.get(i).chance);
                y.set(base + "rewards." + i + ".slot", c.rewards.get(i).slot);
            }
        });
        keys.forEach((k, v) -> {
            y.set("keys." + k + ".name", v.name());
            y.set("keys." + k + ".color", v.color());
            y.set("keys." + k + ".crate", v.crate());
            opisy.save(y, k);
        });
        try { y.save(new File(getDataFolder(), "data.yml")); }
        catch (IOException e) { getLogger().severe("Nie można zapisać data.yml: " + e.getMessage()); }
    }
}
