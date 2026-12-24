package gimhub;

import com.google.inject.Provides;
import gimhub.DataManager.PlayerState;
import gimhub.companion.CompanionClient;
import gimhub.companion.CompanionPanel;
import java.time.temporal.ChronoUnit;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.events.*;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SkillIconManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.task.Schedule;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(name = "GIM hub")
public class GimHubPlugin extends Plugin {
    static final String VERSION = "1.19.0";

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private DataManager dataManager;

    @Inject
    private ItemManager itemManager;

    @Inject
    private SkillIconManager skillIconManager;

    @Inject
    private SpriteManager spriteManager;

    @Inject
    private CollectionLogItemResolver collectionLogItemResolver;

    @Inject
    private CompanionClient companion;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private GimHubConfig config;

    @Inject
    private ConfigManager configManager;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private LiveStream live;

    private NavigationButton companionNavigation;
    private volatile int companionGeneration;

    private static final int SECONDS_BETWEEN_UPLOADS = 1;
    private static final int SECONDS_BETWEEN_INFREQUENT_DATA_CHANGES = 60;

    @Override
    protected void startUp() throws Exception {
        overlayManager.add(live);
        int generation = ++companionGeneration;
        SwingUtilities.invokeLater(() -> {
            if (generation != companionGeneration) {
                return;
            }
            CompanionPanel panel = new CompanionPanel(companion, itemManager, skillIconManager, spriteManager);
            companion.start(panel::update);
            companionNavigation = NavigationButton.builder()
                    .tooltip("GIM Hub")
                    .icon(ImageUtil.resizeImage(ImageUtil.loadImageResource(GimHubPlugin.class, "icon.png"), 16, 16))
                    .panel(panel)
                    .priority(5)
                    .build();
            updateCompanionNavigation();
        });
        log.info("GIM hub started!");
        clientThread.invoke(() -> {
            PlayerState state = dataManager.getMaybeResetState(client);
            if (state != null) {
                state.activityTimeline.initialize(client);
                state.achievementRepository.update(client);
                state.activityTimeline.achievements(
                        state.achievementRepository.quests, state.achievementRepository.diaries);
            }
        });
    }

    @Override
    protected void shutDown() throws Exception {
        live.stop();
        overlayManager.remove(live);
        companionGeneration++;
        companion.stop();
        SwingUtilities.invokeLater(() -> {
            if (companionNavigation != null) {
                clientToolbar.removeNavigation(companionNavigation);
                companionNavigation = null;
            }
        });
        dataManager.reset();
        log.info("GIM hub stopped!");
    }

    @Schedule(period = 5, unit = ChronoUnit.SECONDS, asynchronous = true)
    public void refreshCompanion() {
        companion.refresh();
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (!event.getGroup().equals("GimHub")) {
            return;
        }
        if (event.getKey().equals("hideSidebar")) {
            SwingUtilities.invokeLater(this::updateCompanionNavigation);
        } else if (event.getKey().equals("allowLiveViewing")) {
            live.stop();
        } else if (event.getKey().equals("groupName")
                || event.getKey().equals("groupToken")
                || event.getKey().equals("baseUrlOverride")) {
            live.stop();
            companion.refresh();
        }
    }

    private void updateCompanionNavigation() {
        if (companionNavigation == null) {
            return;
        }
        if (config.hideSidebar()) {
            clientToolbar.removeNavigation(companionNavigation);
        } else {
            clientToolbar.addNavigation(companionNavigation);
        }
    }

    @Schedule(period = SECONDS_BETWEEN_UPLOADS, unit = ChronoUnit.SECONDS, asynchronous = true)
    public void submitToApi() {
        String playerName = dataManager.getActivePlayerName();
        if (playerName != null) {
            dataManager.submitToApi(playerName);
        }
    }

    @Schedule(period = SECONDS_BETWEEN_INFREQUENT_DATA_CHANGES, unit = ChronoUnit.SECONDS)
    public void updateThingsThatDoNotChangeOften() {
        clientThread.invoke(() -> {
            PlayerState state = dataManager.getMaybeResetState(client);
            if (state != null) {
                state.achievementRepository.update(client);
                state.activityTimeline.achievements(
                        state.achievementRepository.quests, state.achievementRepository.diaries);
            }
        });
    }

    @Subscribe
    public void onVarbitChanged(VarbitChanged event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        final int varpId = event.getVarpId();
        final int varbitId = event.getVarbitId();

        state.achievementRepository.quests = null;
        state.collectionLogManager.onVarbitChanged(client, event);
        state.itemRepository.onVarbitChanged(client, varpId, varbitId, itemManager);
    }

    @Subscribe
    public void onGameTick(GameTick gameTick) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.activityTimeline.initialize(client);
        if (state.achievementRepository.quests == null) {
            state.achievementRepository.update(client);
            state.activityTimeline.achievements(
                    state.achievementRepository.quests, state.achievementRepository.diaries);
        }
        state.activityRepository.updateInteracting(client);
        state.activityRepository.updateResources(client);
        state.activityRepository.updateLocation(client);

        state.itemRepository.onGameTick(client, itemManager);

        state.collectionLogManager.onGameTick(client);
        state.collectionLogStats.update(client, configManager);

        // It seems onGameTick runs after all other subscribed callbacks, so this is a good spot to stage all the state
        // changes.
        dataManager.stageForSubmitToAPI();
    }

    @Subscribe
    public void onLootReceived(LootReceived event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.collectionLogManager.onLootReceived(client, event, itemManager);
    }

    @Subscribe
    public void onChatMessage(ChatMessage event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.collectionLogManager.onChatMessage(client, event, collectionLogItemResolver);
        state.itemRepository.onChatMessage(client, event, itemManager);
    }

    @Subscribe
    private void onStatChanged(StatChanged event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.itemRepository.onStatChanged(event, itemManager);
        state.activityTimeline.onStatChanged(client, event);
        state.activityRepository.updateSkills(client);
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        ItemContainer container = event.getItemContainer();
        state.itemRepository.onItemContainerChanged(container, itemManager);
    }

    @Subscribe
    private void onMenuOptionClicked(MenuOptionClicked event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.itemRepository.onMenuOptionClicked(client, event, itemManager);
    }

    @Subscribe(priority = 1)
    private void onScriptPreFired(ScriptPreFired event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.itemRepository.onScriptPreFired(client, event);
        state.collectionLogManager.onScriptPreFired(client, event, collectionLogItemResolver);
    }

    @Subscribe
    private void onScriptPostFired(ScriptPostFired event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.itemRepository.onScriptPostFired(client, event);
        state.collectionLogManager.onScriptPostFired(client, event);
    }

    @Subscribe
    public void onWidgetLoaded(WidgetLoaded event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;
        state.itemRepository.onWidgetLoaded(event);
    }

    @Subscribe
    private void onVarClientIntChanged(VarClientIntChanged event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null) return;

        state.itemRepository.onVarClientIntChanged(client, event);
    }

    @Subscribe
    private void onInteractingChanged(InteractingChanged event) {
        PlayerState state = dataManager.getMaybeResetState(client);
        if (state == null || event.getSource() != client.getLocalPlayer()) return;

        state.activityRepository.updateInteracting(client);
    }

    @Subscribe
    public void onClientTick(ClientTick event) {
        live.tick();
    }

    @Subscribe
    public void onGameObjectSpawned(GameObjectSpawned event) {
        live.sceneryChanged(event.getGameObject());
    }

    @Subscribe
    public void onGameObjectDespawned(GameObjectDespawned event) {
        live.sceneryChanged(event.getGameObject());
    }

    @Subscribe
    public void onWallObjectSpawned(WallObjectSpawned event) {
        live.sceneryChanged(event.getWallObject());
    }

    @Subscribe
    public void onWallObjectDespawned(WallObjectDespawned event) {
        live.sceneryChanged(event.getWallObject());
    }

    @Subscribe
    public void onGroundObjectSpawned(GroundObjectSpawned event) {
        live.sceneryChanged(event.getGroundObject());
    }

    @Subscribe
    public void onGroundObjectDespawned(GroundObjectDespawned event) {
        live.sceneryChanged(event.getGroundObject());
    }

    @Subscribe
    public void onDecorativeObjectSpawned(DecorativeObjectSpawned event) {
        live.sceneryChanged(event.getDecorativeObject());
    }

    @Subscribe
    public void onDecorativeObjectDespawned(DecorativeObjectDespawned event) {
        live.sceneryChanged(event.getDecorativeObject());
    }

    @Subscribe
    public void onHitsplatApplied(HitsplatApplied event) {
        live.onHitsplatApplied(event);
    }

    @Subscribe
    private void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() != GameState.LOGGED_IN && event.getGameState() != GameState.LOADING) {
            live.stop();
        }
        dataManager.onGameStateChanged(event);
    }

    @Provides
    GimHubConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(GimHubConfig.class);
    }
}
