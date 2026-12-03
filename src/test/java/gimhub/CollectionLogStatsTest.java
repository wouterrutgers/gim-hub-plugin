package gimhub;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.Client;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import org.junit.Test;

public class CollectionLogStatsTest {
    @Test
    public void collectsKnownProfileAndGameValuesWithoutOpeningTheLog() {
        Client client = mock(Client.class);
        ConfigManager config = mock(ConfigManager.class);
        CollectionLogStats stats = new CollectionLogStats();
        when(config.getRSProfileKey()).thenReturn("rsprofile.alice");
        when(config.getRSProfileConfiguration("personalbest", "corrupted gauntlet", double.class))
                .thenReturn(123.45);
        when(config.getRSProfileConfiguration("personalbest", "tempoross", double.class))
                .thenReturn(341.4);
        when(config.getRSProfileConfiguration("killcount", "hunter rumours", int.class))
                .thenReturn(120);
        when(client.getVarbitValue(VarbitID.BARBASSAULT_GAMBLECOUNT)).thenReturn(70);
        when(client.getVarbitValue(VarbitID.COLLECTION_ALUFT_EASY_DELIVERIES)).thenReturn(1);
        when(client.getVarbitValue(VarbitID.HALLOWED_FINAL_CHEST_COUNT)).thenReturn(48);
        when(client.getVarpValue(VarPlayerID.TOTAL_COMPLETED_THEATREOFBLOOD_STORY))
                .thenReturn(1);
        when(client.getVarpValue(VarPlayerID.TOTAL_DOM_LEVELS)).thenReturn(726);
        when(client.getVarpValue(VarPlayerID.TOTAL_MIXOLOGY_ORDERS)).thenReturn(808);
        when(client.getVarpValue(VarPlayerID.WGS_TORMENTED_DEMON_KILLCOUNT)).thenReturn(806);

        stats.update(client, config);

        Map<String, APISerializable> flat = new HashMap<>();
        stats.flatten(flat);
        assertEquals(
                Set.of(
                        Map.of("key", "the gauntlet|personal best corrupted", "value", 12345),
                        Map.of("key", "hunter guild|rumours completed", "value", 120),
                        Map.of("key", "barbarian assault|high-level gambles", "value", 70),
                        Map.of("key", "tempoross|personal best", "value", 34140),
                        Map.of("key", "gnome restaurant|gnome restaurant easy deliveries", "value", 1),
                        Map.of("key", "gnome restaurant|gnome restaurant hard deliveries", "value", 0),
                        Map.of("key", "hallowed sepulchre|grand hallowed coffins opened", "value", 48),
                        Map.of("key", "theatre of blood|theatre of blood (entry) completions", "value", 1),
                        Map.of("key", "tombs of amascut|tombs of amascut (entry) completions", "value", 0),
                        Map.of("key", "doom of mokhaiotl|total delves", "value", 726),
                        Map.of("key", "mastering mixology|orders fulfilled", "value", 808),
                        Map.of("key", "tormented demons|tormented demon kills", "value", 806)),
                Set.copyOf((List<?>) flat.get("collection_log_stats").serialize()));
    }
}
