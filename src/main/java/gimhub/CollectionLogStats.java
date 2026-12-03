package gimhub;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.Value;
import net.runelite.api.Client;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;

public class CollectionLogStats {
    private static final Map<String, List<String>> PERSONAL_BEST_SOURCES = Map.ofEntries(
            Map.entry("alchemical hydra|personal best", List.of("alchemical hydra")),
            Map.entry("amoxliatl|personal best", List.of("amoxliatl")),
            Map.entry("araxxor|personal best", List.of("araxxor")),
            Map.entry("brutus|personal best", List.of("brutus")),
            Map.entry("duke sucellus|personal best", List.of("duke sucellus")),
            Map.entry("fortis colosseum|personal best", List.of("sol heredit", "fortis colosseum")),
            Map.entry("the gauntlet|personal best", List.of("gauntlet", "the gauntlet")),
            Map.entry("the gauntlet|personal best corrupted", List.of("corrupted gauntlet", "the corrupted gauntlet")),
            Map.entry("grotesque guardians|personal best", List.of("grotesque guardian", "grotesque guardians")),
            Map.entry("hespori|personal best", List.of("hespori")),
            Map.entry("the hueycoatl|personal best", List.of("hueycoatl", "the hueycoatl")),
            Map.entry("the leviathan|personal best", List.of("leviathan", "the leviathan")),
            Map.entry("the mad angel|personal best", List.of("mad angel", "the mad angel")),
            Map.entry("maggot king|personal best", List.of("maggot king")),
            Map.entry("nex|personal best", List.of("nex")),
            Map.entry("the nightmare|personal best", List.of("nightmare", "the nightmare")),
            Map.entry("phantom muspah|personal best", List.of("phantom muspah")),
            Map.entry(
                    "royal titans|personal best",
                    List.of("royal titans", "the royal titans", "royal titan", "the royal titan")),
            Map.entry("shellbane gryphon|personal best", List.of("shellbane gryphon")),
            Map.entry("tempoross|personal best", List.of("tempoross")),
            Map.entry("vardorvis|personal best", List.of("vardorvis")),
            Map.entry("vorkath|personal best", List.of("vorkath")),
            Map.entry("the whisperer|personal best", List.of("whisperer", "the whisperer")),
            Map.entry("yama|personal best", List.of("yama")),
            Map.entry("zulrah|personal best", List.of("zulrah")));
    private final Map<String, Integer> values = new HashMap<>();
    private int lastProfileTick = Integer.MIN_VALUE;

    public void update(Client client, ConfigManager configManager) {
        if (lastProfileTick == Integer.MIN_VALUE
                || client.getTickCount() < lastProfileTick
                || client.getTickCount() - lastProfileTick >= 10) {
            lastProfileTick = client.getTickCount();
            readProfile(configManager);
            readGameVariables(client);
        }
    }

    private void readProfile(ConfigManager configManager) {
        if (configManager.getRSProfileKey() == null) {
            return;
        }

        PERSONAL_BEST_SOURCES.forEach((key, bosses) -> {
            for (String boss : bosses) {
                readPersonalBest(configManager, key, boss);
            }
        });
        readKillCount(configManager, "hunter guild|rumours completed", "hunter rumours");
        readKillCount(configManager, "hallowed sepulchre|grand hallowed coffins opened", "hallowed sepulchre");
        readKillCount(configManager, "guardians of the rift|rifts closed", "guardians of the rift");
        readKillCount(
                configManager, "theatre of blood|theatre of blood (entry) completions", "theatre of blood entry mode");
        readKillCount(
                configManager, "tombs of amascut|tombs of amascut (entry) completions", "tombs of amascut entry mode");
    }

    private void readPersonalBest(ConfigManager configManager, String key, String boss) {
        Double seconds = configManager.getRSProfileConfiguration("personalbest", boss, double.class);
        if (seconds != null && Double.isFinite(seconds) && seconds > 0 && seconds <= Integer.MAX_VALUE / 100.0) {
            int centiseconds = (int) Math.round(seconds * 100);
            if (centiseconds > 0 && centiseconds < Integer.MAX_VALUE) {
                values.merge(key, centiseconds, Math::min);
            }
        }
    }

    private void readKillCount(ConfigManager configManager, String key, String source) {
        Integer count = configManager.getRSProfileConfiguration("killcount", source, int.class);
        if (count != null) {
            recordCount(key, count);
        }
    }

    private void readGameVariables(Client client) {
        recordCount("barbarian assault|high-level gambles", client.getVarbitValue(VarbitID.BARBASSAULT_GAMBLECOUNT));
        recordCount(
                "gnome restaurant|gnome restaurant easy deliveries",
                client.getVarbitValue(VarbitID.COLLECTION_ALUFT_EASY_DELIVERIES));
        recordCount(
                "gnome restaurant|gnome restaurant hard deliveries",
                client.getVarbitValue(VarbitID.COLLECTION_ALUFT_HARD_DELIVERIES));
        recordCount(
                "hallowed sepulchre|grand hallowed coffins opened",
                client.getVarbitValue(VarbitID.HALLOWED_FINAL_CHEST_COUNT));
        recordCount(
                "theatre of blood|theatre of blood (entry) completions",
                client.getVarpValue(VarPlayerID.TOTAL_COMPLETED_THEATREOFBLOOD_STORY));
        recordCount(
                "tombs of amascut|tombs of amascut (entry) completions",
                client.getVarpValue(VarPlayerID.TOTAL_COMPLETED_TOMBSOFAMASCUT_ENTRY));
        recordCount("doom of mokhaiotl|total delves", client.getVarpValue(VarPlayerID.TOTAL_DOM_LEVELS));
        recordCount("mastering mixology|orders fulfilled", client.getVarpValue(VarPlayerID.TOTAL_MIXOLOGY_ORDERS));
        recordCount(
                "tormented demons|tormented demon kills",
                client.getVarpValue(VarPlayerID.WGS_TORMENTED_DEMON_KILLCOUNT));
    }

    private void recordCount(String key, int count) {
        if (count >= 0 && count < Integer.MAX_VALUE) {
            values.merge(key, count, Math::max);
        }
    }

    public void flatten(Map<String, APISerializable> flat) {
        if (!values.isEmpty()) {
            flat.put("collection_log_stats", new Snapshot(Map.copyOf(values)));
        }
    }

    @Value
    private static class Snapshot implements APISerializable {
        Map<String, Integer> values;

        @Override
        public Object serialize() {
            return values.entrySet().stream()
                    .map(entry -> Map.of("key", entry.getKey(), "value", entry.getValue()))
                    .collect(Collectors.toList());
        }
    }
}
