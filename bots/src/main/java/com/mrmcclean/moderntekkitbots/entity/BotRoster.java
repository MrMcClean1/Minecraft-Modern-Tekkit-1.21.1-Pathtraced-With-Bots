package com.mrmcclean.moderntekkitbots.entity;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Cross-chapter persistent companion roster compatible with BetaPT and TekkitSMP BotRoster files.
 * Allows Ada, Steve, Brock, and custom companions to carry over into Chapter 6 (Modern Tekkit 1.21.1).
 */
public final class BotRoster {
    public record Entry(String name, String archetype, String owner, int chaptersCompleted, String notes,
                        int lastX, int lastY, int lastZ, boolean hasPos) {
        public Entry(String name, String archetype, String owner, int chaptersCompleted, String notes) {
            this(name, archetype, owner, chaptersCompleted, notes, 0, 0, 0, false);
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Path file;
    private final Path sharedTtaRoster;

    public BotRoster(Path configDir) {
        this.file = configDir.resolve("moderntekkit-roster.properties");
        this.sharedTtaRoster = Path.of(System.getProperty("user.home", "."))
                .resolve(".minecraft-through-the-ages").resolve("bot-roster.properties");
        load();
    }

    public synchronized void load() {
        entries.clear();
        if (!Files.isRegularFile(file)) {
            seedDefaults();
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            p.load(in);
        } catch (IOException ignored) {
            seedDefaults();
            return;
        }
        String names = p.getProperty("bots", "");
        for (String raw : names.split(",")) {
            String n = raw.trim();
            if (n.isEmpty()) continue;
            String arch = p.getProperty(n + ".archetype", "engineer");
            String owner = p.getProperty(n + ".owner", "");
            int ch = parseInt(p.getProperty(n + ".chapters", "5"), 5);
            String notes = p.getProperty(n + ".notes", "");
            boolean hasPos = Boolean.parseBoolean(p.getProperty(n + ".hasPos", "false"));
            int lx = parseInt(p.getProperty(n + ".x", "0"), 0);
            int ly = parseInt(p.getProperty(n + ".y", "0"), 0);
            int lz = parseInt(p.getProperty(n + ".z", "0"), 0);
            entries.put(n, new Entry(n, arch, owner, ch, notes, lx, ly, lz, hasPos));
        }
        if (entries.isEmpty()) seedDefaults();
    }

    private void seedDefaults() {
        entries.put("Ada", new Entry("Ada", "tech-engineer", "", 6, "ATM10 Create, Mekanism, and AE2 automation"));
        entries.put("Steve", new Entry("Steve", "explorer", "", 6, "ATM10 Allthemodium, Twilight Forest, Aether, and mining"));
        entries.put("Brock", new Entry("Brock", "builder", "", 6, "ATM10 base architect and factory helper"));
        save();
    }

    public synchronized void updatePosition(String name, int x, int y, int z) {
        Entry prev = entries.get(name);
        if (prev != null) {
            entries.put(name, new Entry(prev.name(), prev.archetype(), prev.owner(), prev.chaptersCompleted(), prev.notes(), x, y, z, true));
        }
    }

    public synchronized void put(Entry entry) {
        entries.put(entry.name(), entry);
        save();
    }

    public synchronized Collection<Entry> all() {
        return new ArrayList<>(entries.values());
    }

    public synchronized Optional<Entry> get(String name) {
        return Optional.ofNullable(entries.get(name));
    }

    public synchronized void save() {
        Properties p = new Properties();
        p.setProperty("bots", String.join(",", entries.keySet()));
        for (Entry e : entries.values()) {
            p.setProperty(e.name() + ".archetype", e.archetype());
            p.setProperty(e.name() + ".owner", e.owner());
            p.setProperty(e.name() + ".chapters", Integer.toString(e.chaptersCompleted()));
            p.setProperty(e.name() + ".notes", e.notes());
            p.setProperty(e.name() + ".hasPos", Boolean.toString(e.hasPos()));
            if (e.hasPos()) {
                p.setProperty(e.name() + ".x", Integer.toString(e.lastX()));
                p.setProperty(e.name() + ".y", Integer.toString(e.lastY()));
                p.setProperty(e.name() + ".z", Integer.toString(e.lastZ()));
            }
        }
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                p.store(out, "Modern Tekkit PT Companion Roster (Chapter 6)");
            }
            if (Files.isDirectory(sharedTtaRoster.getParent())) {
                Properties shared = new Properties();
                if (Files.isRegularFile(sharedTtaRoster)) {
                    try (InputStream in = Files.newInputStream(sharedTtaRoster)) { shared.load(in); } catch (IOException ignored) {}
                }
                for (Entry e : entries.values()) {
                    shared.setProperty("bot." + e.name() + ".chapter6", "true");
                    shared.setProperty("bot." + e.name() + ".archetype", e.archetype());
                }
                try (OutputStream out = Files.newOutputStream(sharedTtaRoster)) {
                    shared.store(out, "Through the Ages Shared Companion Roster (Chapters 1-6)");
                }
            }
        } catch (IOException ignored) {}
    }

    private static int parseInt(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }
}
