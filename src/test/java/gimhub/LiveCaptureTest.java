package gimhub;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Collections;
import java.util.Map;
import net.runelite.api.Animation;
import net.runelite.api.Client;
import net.runelite.api.ColorTextureOverride;
import net.runelite.api.DynamicObject;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.GraphicsObject;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.NpcOverrides;
import net.runelite.api.Player;
import net.runelite.api.Point;
import net.runelite.api.Projectile;
import net.runelite.api.Renderable;
import net.runelite.api.Tile;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.clan.ClanID;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.coords.LocalPoint;
import org.junit.Before;
import org.junit.Test;

public class LiveCaptureTest {
    private final Client client = mock(Client.class, RETURNS_DEEP_STUBS);
    private final WorldView view = client.getTopLevelWorldView();
    private final Player player = client.getLocalPlayer();
    private final Tile tile = mock(Tile.class);
    private final LiveCapture capture = new LiveCapture(client, Map.of());

    @Before
    public void setUp() {
        when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
        when(client.getViewportWidth()).thenReturn(800);
        when(client.getViewportHeight()).thenReturn(600);
        when(client.getScale()).thenReturn(512);
        when(client.getProjectiles().iterator()).thenReturn(Collections.emptyIterator());
        when(view.npcs().iterator()).thenReturn(Collections.emptyIterator());
        when(view.players().iterator()).thenReturn(Collections.emptyIterator());
        when(view.getGraphicsObjects().iterator()).thenReturn(Collections.emptyIterator());
        when(player.getSpotAnims().iterator()).thenReturn(Collections.emptyIterator());
        when(player.getWorldView()).thenReturn(view);
        LocalPoint location = LocalPoint.fromScene(0, 0, view);
        when(player.getLocalLocation()).thenReturn(location);
        when(player.getPlayerComposition().getTransformedNpcId()).thenReturn(-1);
        when(player.getPlayerComposition().getEquipmentIds()).thenReturn(new int[] {2048});
        when(player.getPlayerComposition().getColors()).thenReturn(new int[] {1});
        when(client.getWorldView(view.getId())).thenReturn(view);
        when(view.getTileSettings()).thenReturn(new byte[2][8][8]);

        when(view.getScene().getTiles()).thenReturn(new Tile[][][] {{{tile}}});
        when(tile.getGameObjects()).thenReturn(new GameObject[0]);
        when(view.getTileHeights()).thenReturn(new int[1][9][9]);
    }

    @Test
    public void sailingMovesPassengersCrewAndHullTogetherUntilDisembarking() {
        LocalPoint shore = player.getLocalLocation();
        capture.frame(true);

        WorldEntity boat = view.worldEntities().byIndex(7);
        WorldView deck = boat.getWorldView();
        when(deck.getId()).thenReturn(7);
        when(deck.getPlane()).thenReturn(1);
        when(player.getWorldView()).thenReturn(deck);
        LocalPoint aboard = new LocalPoint(192, 64, deck);
        when(player.getLocalLocation()).thenReturn(aboard);
        when(player.getCurrentOrientation()).thenReturn(1792);
        when(deck.getTileHeight(192, 64, 1)).thenReturn(-40);
        LocalPoint origin = LocalPoint.fromScene(46, 1, view);
        when(boat.getLocalLocation()).thenReturn(origin);
        when(boat.getOrientation()).thenReturn(512);
        when(view.getTileHeight(origin.getX(), origin.getY(), 0)).thenReturn(-80);
        when(view.getScene().getTiles()).thenReturn(new Tile[1][48][8]);
        when(boat.transformToMainWorld(aboard)).thenReturn(origin.dy(-128));

        NPC crew = mock(NPC.class, RETURNS_DEEP_STUBS);
        LocalPoint station = new LocalPoint(320, 64, deck);
        when(deck.npcs().iterator())
                .thenAnswer(call -> Collections.singleton(crew).iterator());
        when(crew.getWorldView()).thenReturn(deck);
        when(crew.getLocalLocation()).thenReturn(station);
        when(crew.getSpotAnims().iterator()).thenReturn(Collections.emptyIterator());
        when(crew.getModelOverrides()).thenReturn(null);
        when(deck.getTileHeight(320, 64, 1)).thenReturn(-32);
        when(boat.transformToMainWorld(station)).thenReturn(origin.dy(-256));

        Player passenger = mock(Player.class, RETURNS_DEEP_STUBS);
        when(deck.players().iterator())
                .thenAnswer(call -> java.util.List.of(player, passenger).iterator());
        when(passenger.getWorldView()).thenReturn(deck);
        when(passenger.getLocalLocation()).thenReturn(station);
        when(passenger.getSpotAnims().iterator()).thenReturn(Collections.emptyIterator());
        when(passenger.getName()).thenReturn("Passenger");

        Tile tile = mock(Tile.class);
        when(deck.getScene().getTiles()).thenReturn(new Tile[][][] {{{tile}}, {{null}}});
        GameObject hull = mock(GameObject.class);
        when(tile.getGameObjects()).thenReturn(new GameObject[] {hull});
        when(hull.getHash()).thenReturn(2L << 16);
        when(hull.getRenderable()).thenReturn(mock(Renderable.class));
        when(hull.getConfig()).thenReturn(10);
        when(hull.getX()).thenReturn(64);
        when(hull.getY()).thenReturn(64);
        LocalPoint keel = new LocalPoint(64, 64, deck);
        when(boat.transformToMainWorld(keel)).thenReturn(origin);

        JsonObject first = capture.frame(false);
        assertTrue(first.has("reset"));
        assertEquals(
                1024,
                first.getAsJsonArray("terrain")
                        .get(0)
                        .getAsJsonObject()
                        .getAsJsonObject("source")
                        .get("x")
                        .getAsInt());
        JsonArray actors = first.getAsJsonArray("actors");
        JsonObject sailor = actors.get(0).getAsJsonObject();
        assertEquals(origin.getY() - 128, sailor.get("y").getAsInt());
        assertEquals(-120, sailor.get("z").getAsInt());
        assertEquals(256, sailor.get("yaw").getAsInt());
        JsonObject crewmate = actors.get(1).getAsJsonObject();
        assertEquals("npcs", crewmate.getAsJsonObject("source").get("kind").getAsString());
        assertEquals(origin.getY() - 256, crewmate.get("y").getAsInt());
        assertEquals(-112, crewmate.get("z").getAsInt());
        assertEquals(512, crewmate.get("yaw").getAsInt());
        JsonObject guest = actors.get(2).getAsJsonObject();
        assertEquals("player", guest.getAsJsonObject("source").get("kind").getAsString());
        assertEquals(crewmate.get("y"), guest.get("y"));
        assertFalse(guest.has("member"));
        assertFalse(first.toString().contains("Passenger"));
        JsonObject vessel = actors.get(3).getAsJsonObject();
        assertEquals(origin.getX(), vessel.get("x").getAsInt());
        assertEquals(-80, vessel.get("z").getAsInt());
        assertEquals(512, vessel.get("yaw").getAsInt());

        when(boat.transformToMainWorld(aboard)).thenReturn(origin.dy(-128).dx(64));
        when(boat.transformToMainWorld(station)).thenReturn(origin.dy(-256).dx(64));
        when(boat.transformToMainWorld(keel)).thenReturn(origin.dx(64));
        JsonArray moves = capture.frame(false).getAsJsonArray("actors");
        assertEquals(4, moves.size());
        for (int i = 0; i < moves.size(); i++) {
            assertEquals(
                    actors.get(i).getAsJsonObject().get("id"),
                    moves.get(i).getAsJsonArray().get(0));
            assertEquals(
                    origin.getX() + 64, moves.get(i).getAsJsonArray().get(1).getAsInt());
        }

        when(player.getWorldView()).thenReturn(view);
        when(player.getLocalLocation()).thenReturn(shore);
        JsonObject landed = capture.frame(false);
        assertTrue(landed.has("reset"));
        assertEquals(1, landed.getAsJsonArray("actors").size());
    }

    @Test
    public void nearbyEquipmentIsVisibleButLabelsRequireBothRosters() {
        Player other = mock(Player.class, RETURNS_DEEP_STUBS);
        when(view.players().iterator())
                .thenAnswer(call -> java.util.List.of(player, other).iterator());
        LocalPoint nearby = new LocalPoint(192, 64, view);
        when(other.getLocalLocation()).thenReturn(nearby);
        when(other.getSpotAnims().iterator()).thenReturn(Collections.emptyIterator());
        when(other.getName()).thenReturn("Other Player");
        when(other.getPlayerComposition().getTransformedNpcId()).thenReturn(-1);
        when(other.getPlayerComposition().getEquipmentIds()).thenReturn(new int[] {0, 0, 0, 6199});
        when(other.getPlayerComposition().getColors()).thenReturn(new int[] {3, 2, 1, 0, 0});
        ClanSettings roster = mock(ClanSettings.class);
        when(client.getClanSettings(ClanID.GROUP_IRONMAN)).thenReturn(roster);
        capture.setMembers(Map.of("Other_Player", 42));

        JsonArray initial = capture.frame(true).getAsJsonArray("actors");
        assertEquals(2, initial.size());
        JsonObject stranger = initial.get(1).getAsJsonObject();
        assertFalse(stranger.has("member"));
        assertFalse(initial.toString().contains("Other Player"));
        assertEquals(
                6199,
                stranger.getAsJsonObject("source")
                        .getAsJsonArray("equipment")
                        .get(3)
                        .getAsInt());
        assertNull(capture.frame(false));

        when(roster.findMember("Other Player")).thenReturn(mock(ClanMember.class));
        JsonObject teammate =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(stranger.get("id"), teammate.get("id"));
        assertEquals(42, teammate.get("member").getAsInt());
        assertFalse(teammate.has("source"));
        assertFalse(teammate.toString().contains("Other Player"));

        capture.setMembers(Map.of());
        JsonObject unlabelled =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertFalse(unlabelled.has("member"));
        when(other.getLocalLocation()).thenReturn(nearby.dx(2048));
        assertEquals(
                stranger.get("id"),
                capture.frame(false).getAsJsonArray("removed").get(0));
    }

    @Test
    public void animatedSceneryAdvancesLocallyAndIsIncludedInSnapshotsUntilDespawn() {
        GameObject fire = mock(GameObject.class);
        when(tile.getGameObjects()).thenReturn(new GameObject[] {fire});
        when(fire.getHash()).thenReturn(2L << 16);
        when(fire.getConfig()).thenReturn(10 | 2 << 6);
        DynamicObject flames = mock(DynamicObject.class);
        when(fire.getRenderable()).thenReturn(flames);
        Animation animation = mock(Animation.class);
        when(flames.getAnimation()).thenReturn(animation);
        JsonObject first = capture.frame(true);
        assertEquals(1, first.getAsJsonArray("terrain").size());
        JsonObject initial = first.getAsJsonArray("actors").get(1).getAsJsonObject();
        JsonObject source = initial.getAsJsonObject("source");
        assertEquals("objects", source.get("kind").getAsString());
        assertEquals(10, source.get("type").getAsInt());
        assertEquals(2, source.get("rotation").getAsInt());
        when(flames.getAnimFrame()).thenReturn(1);
        assertNull(capture.frame(false));
        when(flames.getAnimFrame()).thenReturn(0);
        assertNull(capture.frame(false));

        when(animation.getId()).thenReturn(7);
        JsonObject changed = capture.frame(false);
        assertEquals(first.get("seq").getAsInt() + 1, changed.get("seq").getAsInt());
        assertFalse(changed.has("camera"));
        assertFalse(changed.has("hud"));
        assertFalse(changed.has("terrain"));
        assertFalse(changed.has("removed"));
        JsonObject updated = changed.getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(initial.get("id"), updated.get("id"));
        assertEquals(7, updated.getAsJsonObject("source").get("animation").getAsInt());

        when(flames.getAnimFrame()).thenReturn(3);
        JsonObject snapshot = capture.frame(true);
        assertEquals(first.get("camera"), snapshot.get("camera"));
        assertEquals(first.get("hud"), snapshot.get("hud"));
        JsonObject restored = snapshot.getAsJsonArray("actors").get(1).getAsJsonObject();
        assertEquals(initial.get("id"), restored.get("id"));
        JsonObject restoredSource = restored.getAsJsonObject("source");
        assertEquals(source.get("id"), restoredSource.get("id"));
        assertEquals(7, restoredSource.get("animation").getAsInt());
        assertEquals(3, restoredSource.get("frame").getAsInt());

        when(client.getTickCount()).thenReturn(1);
        when(tile.getGameObjects()).thenReturn(new GameObject[0]);
        when(fire.getWorldView()).thenReturn(view);
        when(fire.getSceneMinLocation()).thenReturn(new Point(0, 0));
        when(fire.getSceneMaxLocation()).thenReturn(new Point(0, 0));
        capture.terrain.sceneryChanged(fire);
        JsonObject despawn = capture.frame(false);
        assertFalse(despawn.has("actors"));
        assertEquals(initial.get("id"), despawn.getAsJsonArray("removed").get(0));
    }

    @Test
    public void movementReusesAppearanceAndOnlyRestartsAnActionWhenItsFrameRewinds() {
        int[] equipment = player.getPlayerComposition().getEquipmentIds();
        when(player.getAnimation()).thenReturn(42);
        JsonObject initial = capture.frame(true).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(
                equipment[0],
                initial.getAsJsonObject("source")
                        .getAsJsonArray("equipment")
                        .get(0)
                        .getAsInt());
        when(player.getCurrentOrientation()).thenReturn(512);
        LocalPoint moved = new LocalPoint(100, 64, view);
        when(player.getLocalLocation()).thenReturn(moved);
        when(client.getCameraX()).thenReturn(123);
        when(client.getBoostedSkillLevel(net.runelite.api.Skill.PRAYER)).thenReturn(30);
        JsonObject step = capture.frame(false);
        JsonArray moving = step.getAsJsonArray("actors").get(0).getAsJsonArray();
        assertEquals(5, moving.size());
        assertEquals(initial.get("id"), moving.get(0));
        assertEquals(512, moving.get(4).getAsInt());
        assertEquals(100, moving.get(1).getAsInt());
        assertEquals(1, step.getAsJsonArray("camera").size());
        assertEquals(123, step.getAsJsonArray("camera").get(0).getAsInt());
        assertEquals(1, step.getAsJsonObject("hud").size());
        assertEquals(
                30, step.getAsJsonObject("hud").getAsJsonArray("prayer").get(0).getAsInt());

        when(player.getPoseAnimationFrame()).thenReturn(1);
        when(player.getAnimationFrame()).thenReturn(2);
        assertNull(capture.frame(false));
        when(player.getPoseAnimationFrame()).thenReturn(0);
        assertNull(capture.frame(false));
        when(player.getAnimationFrame()).thenReturn(0);
        JsonObject restarted = capture.frame(false)
                .getAsJsonArray("actors")
                .get(0)
                .getAsJsonObject()
                .getAsJsonObject("source");
        assertEquals(42, restarted.get("animation").getAsInt());
        assertEquals(0, restarted.get("frame").getAsInt());
        assertFalse(restarted.has("equipment"));

        equipment[0]++;
        JsonObject changed =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(
                equipment[0],
                changed.getAsJsonObject("source")
                        .getAsJsonArray("equipment")
                        .get(0)
                        .getAsInt());
        assertFalse(changed.getAsJsonObject("source").has("colors"));
    }

    @Test
    public void clearingAnOverrideRemovesThePreviousDyeInTheViewer() {
        ColorTextureOverride dye = mock(ColorTextureOverride.class);
        when(dye.getColorToReplaceWith()).thenReturn(new short[] {-2});
        ColorTextureOverride[] overrides = {dye};
        when(player.getPlayerComposition().getColorTextureOverrides()).thenReturn(overrides);
        JsonObject first = capture.frame(true).getAsJsonArray("actors").get(0).getAsJsonObject();
        JsonObject slot =
                first.getAsJsonObject("source").getAsJsonObject("overrides").getAsJsonObject("0");
        assertEquals(65534, slot.getAsJsonArray("colors").get(0).getAsInt());

        overrides[0] = null;
        JsonObject changed =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(
                0,
                changed.getAsJsonObject("source").getAsJsonObject("overrides").size());
    }

    @Test
    public void nearbyArrowsAndGroundEffectsNeedNoOwnerAndRespectStartAndEndCycles() {
        Projectile arrow = mock(Projectile.class);
        GraphicsObject effect = mock(GraphicsObject.class);
        when(client.getProjectiles().iterator())
                .thenAnswer(call -> Collections.singleton(arrow).iterator());
        when(view.getGraphicsObjects().iterator())
                .thenAnswer(call -> Collections.singleton(effect).iterator());
        LocalPoint point = player.getLocalLocation();
        when(effect.getLocation()).thenReturn(point);
        when(effect.getId()).thenReturn(123);
        when(effect.getStartCycle()).thenReturn(2);
        when(arrow.getStartCycle()).thenReturn(1);
        when(arrow.getEndCycle()).thenReturn(2);
        assertEquals(1, capture.frame(true).getAsJsonArray("actors").size());
        when(client.getGameCycle()).thenReturn(1);
        JsonObject shot = capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertTrue(shot.getAsJsonObject("source").get("projectile").getAsBoolean());
        when(client.getGameCycle()).thenReturn(2);
        JsonObject graphic =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(123, graphic.getAsJsonObject("source").get("id").getAsInt());
        when(client.getGameCycle()).thenReturn(3);
        assertEquals(
                shot.get("id"), capture.frame(false).getAsJsonArray("removed").get(0));
        when(effect.finished()).thenReturn(true);
        assertEquals(
                graphic.get("id"),
                capture.frame(false).getAsJsonArray("removed").get(0));
    }

    @Test
    public void npcCompositionModelsAreSentOnChangeAndExplicitOverridesTakePrecedence() {
        NPC npc = mock(NPC.class, RETURNS_DEEP_STUBS);
        when(view.npcs().iterator())
                .thenAnswer(call -> Collections.singleton(npc).iterator());
        LocalPoint location = player.getLocalLocation();
        when(npc.getLocalLocation()).thenReturn(location);
        when(npc.getSpotAnims().iterator()).thenReturn(Collections.emptyIterator());
        when(npc.getModelOverrides()).thenReturn(null);
        NPCComposition definition = npc.getTransformedComposition();
        when(definition.getModels()).thenReturn(new int[] {10, 20});
        JsonObject first = capture.frame(true).getAsJsonArray("actors").get(1).getAsJsonObject();
        assertEquals(
                20,
                first.getAsJsonObject("source")
                        .getAsJsonObject("overrides")
                        .getAsJsonArray("models")
                        .get(1)
                        .getAsInt());
        assertNull(capture.frame(false));
        NpcOverrides override = mock(NpcOverrides.class);
        when(override.getModelIds()).thenReturn(new int[] {30});
        when(npc.getModelOverrides()).thenReturn(override);
        JsonObject changed =
                capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(
                30,
                changed.getAsJsonObject("source")
                        .getAsJsonObject("overrides")
                        .getAsJsonArray("models")
                        .get(0)
                        .getAsInt());
    }

    @Test
    public void projectilesUpdateForPitchChangesAndDisappearOutsideRange() {
        Projectile projectile = mock(Projectile.class);
        when(projectile.getSourceActor()).thenReturn(player);
        when(projectile.getTargetActor()).thenReturn(mock(Player.class));
        when(client.getProjectiles().iterator())
                .thenAnswer(call -> Collections.singleton(projectile).iterator());
        JsonObject first = capture.frame(true).getAsJsonArray("actors").get(1).getAsJsonObject();
        assertTrue(first.getAsJsonObject("source").get("projectile").getAsBoolean());
        when(projectile.getX()).thenReturn(30d);
        JsonArray moving = capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonArray();
        assertEquals(first.get("id"), moving.get(0));
        assertEquals(30, moving.get(1).getAsInt());

        when(projectile.getX()).thenReturn(60d);
        when(projectile.getZ()).thenReturn(-30d);
        JsonObject tilted = capture.frame(false).getAsJsonArray("actors").get(0).getAsJsonObject();
        assertEquals(-256, tilted.getAsJsonObject("source").get("pitch").getAsInt());
        when(projectile.getX()).thenReturn(3000d);
        JsonObject hidden = capture.frame(false);
        assertFalse(hidden.has("actors"));
        assertEquals(first.get("id"), hidden.getAsJsonArray("removed").get(0));
    }
}
