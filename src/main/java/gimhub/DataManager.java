package gimhub;

import gimhub.achievement.AchievementRepository;
import gimhub.activity.ActivityRepository;
import gimhub.activity.LeagueMode;
import gimhub.items.ItemRepository;
import gimhub.items.ItemsUnordered;
import gimhub.states.LeagueModeState;
import gimhub.states.PlayerNameState;
import gimhub.states.TimezoneState;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.client.config.RuneScapeProfileType;

@Slf4j
@Singleton
public class DataManager {
    // Managed by the Client thread

    private volatile PlayerState state = null;

    @Getter
    private volatile String activePlayerName;

    private FlatState flatMostRecent = null;

    // Shared by both threads

    private final AtomicReference<FlatState> flatRef = new AtomicReference<>();

    @Inject
    private HttpRequestService httpRequestService;

    @Inject
    private GimHubConfig config;

    @Inject
    private ApiUrlBuilder apiUrlBuilder;

    @Inject
    private LiveStream live;

    private boolean isMemberInGroup = false;
    private int skipNextNAttempts = 0;

    /** Our tracked state of the player: their stats, items, location, etc. */
    public static class PlayerState {
        public final String ownedPlayer;
        public final RuneScapeProfileType ownedProfileType;
        public final long accountHash;
        public final String groupContext;
        public final ActivityRepository activityRepository;
        public final ItemRepository itemRepository;
        public final AchievementRepository achievementRepository;
        public final CollectionLogManager collectionLogManager;
        public final CollectionLogStats collectionLogStats;
        public final ActivityTimeline activityTimeline;

        private FlatState flatten() {
            Map<String, APISerializable> flat = new HashMap<>();

            flat.put("name", new PlayerNameState(ownedPlayer));
            flat.put("league_mode", new LeagueModeState(ownedProfileType));
            flat.put("timezone", new TimezoneState());
            activityRepository.flatten(flat);
            itemRepository.flatten(flat);
            achievementRepository.flatten(flat);
            collectionLogManager.flatten(flat);
            collectionLogStats.flatten(flat);
            activityTimeline.flatten(flat);

            flat.entrySet().removeIf(e -> e.getValue() == null);

            return new FlatState(ownedPlayer, ownedProfileType, groupContext, flat);
        }

        PlayerState(String ownedPlayer, RuneScapeProfileType ownedProfileType, long accountHash, String groupContext) {
            this.groupContext = groupContext;
            this.accountHash = accountHash;
            this.ownedPlayer = ownedPlayer;
            this.ownedProfileType = ownedProfileType;
            this.activityRepository = new ActivityRepository();
            this.itemRepository = new ItemRepository();
            this.achievementRepository = new AchievementRepository();
            this.collectionLogManager = new CollectionLogManager();
            this.collectionLogStats = new CollectionLogStats();
            this.activityTimeline = collectionLogManager.activityTimeline;
        }
    }

    /** PlayerState flattened but not yet serialized, in a form that allows easier diffing by key-value-pairs. */
    private static class FlatState {
        @Getter
        private final String ownedPlayer;

        private final RuneScapeProfileType ownedProfileType;
        private final String groupContext;
        private final Map<String, APISerializable> fields;

        private boolean hasDifferentOwner(FlatState other) {
            return !ownedPlayer.equals(other.ownedPlayer)
                    || ownedProfileType != other.ownedProfileType
                    || !groupContext.equals(other.groupContext);
        }

        public static FlatState combineWithPriority(FlatState priority, FlatState defaults) {
            if (priority.hasDifferentOwner(defaults)) {
                return new FlatState(
                        priority.ownedPlayer,
                        priority.ownedProfileType,
                        priority.groupContext,
                        new HashMap<>(priority.fields));
            }

            Map<String, APISerializable> mergedFields = new HashMap<>(defaults.fields);
            priority.fields.forEach((key, value) -> {
                if (key.equals("activity_updates")) {
                    mergedFields.merge(key, value, ActivityUpdates::combine);
                } else if (key.equals("collection_log_updates")) {
                    mergedFields.merge(key, value, CollectionLogUpdates::combine);
                } else if (key.endsWith("_partial")) {
                    mergedFields.merge(key, value, ItemsUnordered::combine);
                } else {
                    mergedFields.put(key, value);
                }
            });

            return new FlatState(priority.ownedPlayer, priority.ownedProfileType, priority.groupContext, mergedFields);
        }

        public static FlatState diffKeepChangedFields(FlatState newer, FlatState older) {
            if (newer.hasDifferentOwner(older)) {
                return new FlatState(
                        newer.ownedPlayer, newer.ownedProfileType, newer.groupContext, new HashMap<>(newer.fields));
            }

            Map<String, APISerializable> fieldsThatChanged = new HashMap<>(newer.fields);

            for (Entry<String, APISerializable> entry : older.fields.entrySet()) {
                APISerializable newerValue = fieldsThatChanged.get(entry.getKey());
                APISerializable olderValue = entry.getValue();

                if (olderValue.isBaselineProperty()) {
                    continue;
                }

                if (newerValue != null && newerValue.equals(olderValue)) {
                    fieldsThatChanged.remove(entry.getKey());
                } else if (entry.getKey().endsWith("_partial")) {
                    // Send incremental updates to the server when we don't know the full state.
                    fieldsThatChanged.put(entry.getKey(), entry.getValue().diff(newer.fields.get(entry.getKey())));
                }
            }

            return new FlatState(newer.ownedPlayer, newer.ownedProfileType, newer.groupContext, fieldsThatChanged);
        }

        public boolean hasChangesBeyondBaseline() {
            return fields.values().stream().anyMatch(field -> !field.isBaselineProperty());
        }

        public Map<String, Object> serialize() {
            return fields.entrySet().stream()
                    .collect(Collectors.toMap(Entry::getKey, e -> e.getValue().serialize()));
        }

        FlatState(
                String player,
                RuneScapeProfileType ownedProfileType,
                String groupContext,
                Map<String, APISerializable> fields) {
            this.groupContext = groupContext;
            this.ownedPlayer = player;
            this.ownedProfileType = ownedProfileType;
            this.fields = fields;
        }
    }

    /**
     * Call from Client thread. Get the PlayerState to then write updates to. Checks the passed client to see if the
     * player changes and is valid. If the player name or profile changes, then the state is reset before being
     * returned.
     *
     * @return The current valid PlayerState, or null if the Player is invalid.
     */
    @Nullable public PlayerState getMaybeResetState(Client client) {
        final RuneScapeProfileType profileType = RuneScapeProfileType.getCurrent(client);
        final boolean isValidPlayerLoggedIn = client.getGameState() == GameState.LOGGED_IN
                && client.getLocalPlayer() != null
                && client.getLocalPlayer().getName() != null;

        if (!isValidPlayerLoggedIn
                || !isSupportedProfile(profileType)
                || config.groupName().trim().isEmpty()
                || config.authorizationToken().trim().isEmpty()) {
            return null;
        }

        final String player = client.getLocalPlayer().getName();
        final String groupContext = configuredGroupContext();
        if (state == null
                || !state.ownedPlayer.equals(player)
                || state.ownedProfileType != profileType
                || state.accountHash != client.getAccountHash()
                || !state.groupContext.equals(groupContext)) {
            reset();
            state = new PlayerState(player, profileType, client.getAccountHash(), groupContext);
        }

        activePlayerName = player;
        return state;
    }

    public void reset() {
        activePlayerName = null;
        state = null;
        flatMostRecent = null;
        flatRef.set(null);
        isMemberInGroup = false;
        skipNextNAttempts = 0;
    }

    private boolean isSupportedProfile(RuneScapeProfileType profileType) {
        return profileType == RuneScapeProfileType.STANDARD || LeagueMode.isEnabled(profileType);
    }

    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() == GameState.LOGIN_SCREEN) {
            activePlayerName = null;
            if (state != null) {
                state.activityTimeline.resetBaselines();
                state.achievementRepository.quests = null;
                state.achievementRepository.diaries = null;
            }
        }
        if (state != null) {
            state.collectionLogManager.onGameStateChanged(event);
        }
    }

    /** Call from the Client thread. Releases state updates to the request thread. */
    public void stageForSubmitToAPI() {
        if (config.allowLiveViewing())
            live.enable(state, config.authorizationToken().trim());
        FlatState full = state.flatten();
        FlatState trimmed = full;

        if (flatMostRecent != null && trimmed.ownedPlayer.equals(flatMostRecent.ownedPlayer)) {
            trimmed = FlatState.diffKeepChangedFields(trimmed, flatMostRecent);
        }
        flatMostRecent = full;

        // Carry forward the updates that the submission thread has not yet consumed.

        FlatState notYetSubmitted = flatRef.get();
        FlatState combined = trimmed;
        if (notYetSubmitted != null) {
            combined = FlatState.combineWithPriority(trimmed, notYetSubmitted);
        }

        final boolean raceOccurred = !flatRef.compareAndSet(notYetSubmitted, combined);
        if (!raceOccurred) {
            return;
        }

        if (!flatRef.compareAndSet(null, trimmed)) {
            log.error("Another thread wrote to flatRef.");
        }
    }

    /**
     * Call from the request thread. Performs all our network requests and authentication for posting player data to the
     * configured server. If playerName does not match the state we are given, this method aborts.
     *
     * @param playerName The player name to expect updates for.
     */
    public void submitToApi(String playerName) {
        if (skipNextNAttempts-- > 0) return;

        String groupToken = config.authorizationToken().trim();

        if (groupToken.isEmpty()) return;

        if (!isMemberInGroup) {
            isMemberInGroup = fetchIsMember(groupToken, playerName);
        }

        if (!isMemberInGroup) {
            log.debug("Skip POST: not a member. Backing off.");
            skipNextNAttempts = 10;
            return;
        }

        String url = apiUrlBuilder.getUpdateGroupMemberUrl();
        if (url == null) {
            log.debug("Skip POST: Update Group Member URL is null (check base URL and group name).");
            return;
        }

        FlatState flat = flatRef.get();
        if (flat == null || !flat.ownedPlayer.equals(playerName)) {
            // The Client thread changed players.
            // We exit and wait for next time since we don't know how out-of-date flat is.
            log.debug("Skip POST: Player changed. Backing off.");
            return;
        }
        while (!flatRef.compareAndSet(flat, null)) {
            flat = flatRef.get();
            if (flat == null || !flat.ownedPlayer.equals(playerName)) return;
        }

        if (!flat.groupContext.equals(configuredGroupContext())) return;

        Map<String, Object> updates = flat.serialize();

        if (!flat.hasChangesBeyondBaseline()) {
            if (config.allowLiveViewing()) live.check(state, groupToken);
            log.debug("Skip POST: no changes to send (fields={})", updates.size());
            return;
        }

        PlayerState submittingState = state;
        HttpRequestService.HttpResponse response = config.allowLiveViewing()
                ? live.upload(submittingState, url, groupToken, updates)
                : httpRequestService.post(url, groupToken, updates);
        if (response.isSuccessful() && submittingState != null && flat.fields.containsKey("activity_updates")) {
            submittingState.activityTimeline.acknowledge((ActivityUpdates) flat.fields.get("activity_updates"));
        }

        if (response.getCode() == 422) {
            isMemberInGroup = false;
        }
    }

    private String configuredGroupContext() {
        return String.join("\n", config.groupName(), config.authorizationToken(), config.baseUrlOverride());
    }

    private boolean fetchIsMember(String groupToken, String playerName) {
        String url = apiUrlBuilder.getMembershipCheckUrl(playerName);
        if (url == null) {
            log.debug("Skip POST: Membership Check URL is null (check base URL and group name).");
            return false;
        }

        return httpRequestService.get(url, groupToken).isSuccessful();
    }
}
