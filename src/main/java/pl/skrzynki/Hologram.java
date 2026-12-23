package pl.skrzynki;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.*;

/** Wygląd hologramu nad skrzynką i GUI wyboru jego koloru. */
final class Hologram implements Listener {

    private record Style(int rgb, Material icon, String label) {}
    static final Map<String, Style> STYLES = new LinkedHashMap<>();
    static {
        STYLES.put("pink", new Style(0xFF4FAE, Material.PINK_WOOL, "Różowy"));
        STYLES.put("green", new Style(0x35D46A, Material.LIME_WOOL, "Zielony"));
        STYLES.put("blue", new Style(0x3D8BFF, Material.BLUE_WOOL, "Niebieski"));
        STYLES.put("purple", new Style(0xA95CFF, Material.PURPLE_WOOL, "Fioletowy"));
        STYLES.put("gold", new Style(0xFFAA1D, Material.ORANGE_WOOL, "Złoty"));
        STYLES.put("red", new Style(0xFF4040, Material.RED_WOOL, "Czerwony"));
        STYLES.put("aqua", new Style(0x2FE0E0, Material.LIGHT_BLUE_WOOL, "Błękitny"));
        STYLES.put("white", new Style(0xDADAE6, Material.WHITE_WOOL, "Biały"));
        STYLES.put("brown", new Style(0xC07A48, Material.BROWN_WOOL, "Brązowy"));
    }

    private static final class Picker implements InventoryHolder {
        final String crate; Inventory inv;
        Picker(String crate) { this.crate = crate; }
        @Override public Inventory getInventory() { return inv; }
    }

    private final Skrzynki plugin;

    Hologram(Skrzynki plugin) { this.plugin = plugin; }

    // ---------- wygląd ----------

    private static String colorOf(Skrzynki.Crate c) {
        if (c.holoColor != null && STYLES.containsKey(c.holoColor)) return c.holoColor;
        return c.gui != null && STYLES.containsKey(c.gui) ? c.gui : "gold";
    }

    /** Płynne przejście od koloru do jego jasnej wersji i z powrotem. */
    private static Component gradient(String s, int rgb, TextDecoration... decorations) {
        TextColor base = TextColor.color(rgb);
        TextColor light = TextColor.lerp(0.65f, base, NamedTextColor.WHITE);
        TextComponent.Builder out = Component.text();
        for (int i = 0; i < s.length(); i++) {
            float t = s.length() == 1 ? 0.5f : (float) i / (s.length() - 1);
            Component letter = Component.text(String.valueOf(s.charAt(i)), TextColor.lerp(1 - Math.abs(2 * t - 1), base, light));
            for (TextDecoration d : decorations) letter = letter.decorate(d);
            out.append(letter);
        }
        return out.build();
    }

    private static Component content(Skrzynki.Crate c) {
        int rgb = STYLES.get(colorOf(c)).rgb();
        TextColor color = TextColor.color(rgb);
        Component title;
        if (c.holo != null && c.holo.contains("&")) title = Skrzynki.text(c.holo.replace("|", "\n"));
        else title = gradient((c.holo == null ? c.name : c.holo.replace("|", "\n")).toUpperCase(Locale.ROOT), rgb, TextDecoration.BOLD);
        return Component.text()
                .append(Component.text("✦ ꜱᴋʀᴢʏɴᴋᴀ ✦\n", color))
                .append(title)
                .append(Component.text("\n"))
                .append(gradient("                    ", rgb, TextDecoration.STRIKETHROUGH))
                .append(Component.text("\n▶ ", color))
                .append(Component.text("Kliknij ", NamedTextColor.GRAY))
                .append(Component.text("LPM", NamedTextColor.WHITE, TextDecoration.BOLD))
                .append(Component.text(", aby otworzyć", NamedTextColor.GRAY))
                .build();
    }

    static void style(TextDisplay d, Skrzynki.Crate c) {
        d.text(content(c));
        d.setBillboard(Display.Billboard.CENTER);
        d.setAlignment(TextDisplay.TextAlignment.CENTER);
        d.setLineWidth(400);
        d.setShadowed(true);
        d.setDefaultBackground(false);
        d.setBackgroundColor(Color.fromARGB(110, 8, 8, 14));
        d.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(), new Vector3f(1.15f, 1.15f, 1.15f), new AxisAngle4f()));
        d.setPersistent(false);
    }

    // ---------- wybór koloru ----------

    void openPicker(Player p, Skrzynki.Crate c) {
        Picker pick = new Picker(Skrzynki.id(c.name));
        pick.inv = Bukkit.createInventory(pick, 27, Skrzynki.text("&8Kolor hologramu: " + c.name));
        int slot = 9;
        for (Style s : STYLES.values()) {
            ItemStack item = new ItemStack(s.icon());
            ItemMeta m = item.getItemMeta();
            m.displayName(Component.text(s.label(), TextColor.color(s.rgb())).decoration(TextDecoration.ITALIC, false));
            m.lore(List.of(Skrzynki.text("&7Kliknij, aby wybrać")));
            item.setItemMeta(m);
            pick.inv.setItem(slot++, item);
        }
        p.openInventory(pick.inv);
    }

    void setColor(Player p, Skrzynki.Crate c, String color) {
        c.holoColor = color;
        plugin.save();
        plugin.refreshHolograms(c);
        Skrzynki.msg(p, "&aZmieniono kolor hologramu " + c.name + ".");
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Picker pick)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int index = e.getRawSlot() - 9;
        Skrzynki.Crate c = plugin.crates.get(pick.crate);
        if (c == null || index < 0 || index >= STYLES.size()) return;
        setColor(p, c, new ArrayList<>(STYLES.keySet()).get(index));
        Bukkit.getScheduler().runTask(plugin, () -> p.closeInventory());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Picker) e.setCancelled(true);
    }

    void shutdown() {
        for (Player p : Bukkit.getOnlinePlayers())
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Picker) p.closeInventory();
    }
}
