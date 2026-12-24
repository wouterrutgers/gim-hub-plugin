package gimhub;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.runelite.api.Client;
import net.runelite.api.DynamicObject;
import net.runelite.api.GameObject;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Point;
import net.runelite.api.Renderable;
import net.runelite.api.SceneTilePaint;
import net.runelite.api.Tile;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import org.junit.Test;

public class LiveTerrainTest {
    private final Client client = mock(Client.class, RETURNS_DEEP_STUBS);
    private final WorldView view = client.getTopLevelWorldView();
    private final LiveTerrain terrain = new LiveTerrain(client);

    @Test
    public void movementAddsAndRemovesOnlyWholeChunksInARotatedInstance() {
        when(view.getScene().getTiles()).thenReturn(new Tile[1][48][8]);
        int[][][] heights = new int[1][49][9];
        heights[0][4][4] = -240;
        when(view.getTileHeights()).thenReturn(heights);
        when(view.isInstance()).thenReturn(true);
        short[][][] overlays = new short[1][104][104];
        for (int x = 0; x < 8; x++) java.util.Arrays.fill(overlays[0][x], 0, 8, (short) 37);
        when(view.getScene().getOverlayIds()).thenReturn(overlays);
        when(view.getScene().getUnderlayIds()).thenReturn(new short[1][104][104]);
        int[][][] templates = new int[1][6][1];
        templates[0][0][0] = 2 << 24 | 9 << 14 | 18 << 3 | 1 << 1;
        when(view.getInstanceTemplateChunks()).thenReturn(templates);
        move(0);
        JsonArray first = update(true);
        assertEquals(5, first.size());
        JsonObject interior = first.get(0).getAsJsonObject();
        JsonObject source = interior.getAsJsonObject("source");
        assertEquals(258 * 256 + 2 * 64 + 1 * 8 + 2, source.get("id").getAsInt());
        assertEquals(512, source.get("yaw").getAsInt());
        assertEquals(1024, source.get("y").getAsInt());
        assertEquals(-240, source.get("height").getAsInt());
        assertEquals(37, source.get("floor").getAsInt());
        assertNull(update(false));

        move(4);
        assertNull(update(false));
        move(8);
        JsonArray delta = update(false);
        assertEquals(1, delta.size());
        JsonArray snapshot = update(true);
        assertEquals(6, snapshot.size());
        assertEquals(interior, snapshot.get(0));
        assertEquals(delta.get(0), snapshot.get(5));

        move(44);
        JsonArray removed = update(false);
        assertEquals(1, removed.size());
        assertEquals(-interior.get("id").getAsInt(), removed.get(0).getAsInt());
    }

    @Test
    public void changingSceneryUpdatesOnlyItsChunkAndNeverIncludesActorsOrDuplicateTiles() {
        move(0);
        Tile tile = mock(Tile.class);
        Tile[][][] tiles = new Tile[1][16][8];
        tiles[0][0][0] = tiles[0][1][0] = tile;
        when(view.getScene().getTiles()).thenReturn(tiles);
        GameObject object = mock(GameObject.class);
        when(tile.getGameObjects()).thenReturn(new GameObject[] {object, mock(GameObject.class)});
        SceneTilePaint paint = mock(SceneTilePaint.class);
        when(tile.getSceneTilePaint()).thenReturn(paint);
        when(paint.getTexture()).thenReturn(-1);
        when(paint.getSwColor()).thenReturn(1234);
        when(paint.getSeColor()).thenReturn(1235);
        when(paint.getNeColor()).thenReturn(1236);
        when(paint.getNwColor()).thenReturn(1237);
        when(object.getId()).thenReturn(10);
        when(object.getHash()).thenReturn(2L << 16);
        when(object.getConfig()).thenReturn(11 | 3 << 6);
        when(object.getX()).thenReturn(128);
        when(object.getY()).thenReturn(64);
        when(object.getZ()).thenReturn(-32);
        when(object.getModelOrientation()).thenReturn(256);
        when(object.getRenderable()).thenReturn(mock(DynamicObject.class));
        ObjectComposition definition = client.getObjectDefinition(10);
        when(definition.getImpostorIds()).thenReturn(new int[] {20, 21, -1});
        ObjectComposition state = definition.getImpostor();
        when(state.getId()).thenReturn(20);

        JsonArray first = update(true);
        assertEquals(2, first.size());
        JsonObject chunk = first.get(0).getAsJsonObject();
        JsonArray colors = chunk.getAsJsonObject("source").getAsJsonArray("paint");
        JsonArray corners = colors.get(1).getAsJsonArray();
        for (int i = 0; i < 4; i++) assertEquals(1234 + i, corners.get(i).getAsInt());
        assertEquals(-1, colors.get(3).getAsInt());
        JsonArray objects = chunk.getAsJsonObject("source").getAsJsonArray("objects");
        JsonArray expected = new JsonArray();
        for (int value : new int[] {20, 128, 64, -32, 256, 0, 11, 3}) expected.add(value);
        assertEquals(1, objects.size());
        assertEquals(expected, objects.get(0));
        when(client.getTickCount()).thenReturn(1, 2, 3);
        assertNull(update(false));

        when(state.getId()).thenReturn(21);
        JsonArray changed = update(false);
        assertEquals(1, changed.size());
        JsonObject updated = changed.get(0).getAsJsonObject();
        assertEquals(chunk.get("id"), updated.get("id"));
        assertFalse(updated.getAsJsonObject("source").has("paint"));
        assertEquals(
                21,
                updated.getAsJsonObject("source")
                        .getAsJsonArray("objects")
                        .get(0)
                        .getAsJsonArray()
                        .get(0)
                        .getAsInt());

        when(definition.getImpostor()).thenReturn(null);
        JsonArray removed = update(false);
        assertEquals(1, removed.size());
        assertFalse(removed.get(0).getAsJsonObject().getAsJsonObject("source").has("objects"));
    }

    @Test
    public void scenerySpanningChunksMovesToTheRemainingChunkAndDespawns() {
        move(0);
        Tile[][][] tiles = new Tile[1][48][8];
        Tile left = tiles[0][7][0] = mock(Tile.class);
        Tile right = tiles[0][8][0] = mock(Tile.class);
        when(view.getScene().getTiles()).thenReturn(tiles);
        when(left.getGameObjects()).thenReturn(new GameObject[0]);
        when(right.getGameObjects()).thenReturn(new GameObject[0]);
        JsonArray initial = update(true);

        GameObject tree = mock(GameObject.class);
        when(tree.getWorldView()).thenReturn(view);
        when(tree.getSceneMinLocation()).thenReturn(new Point(7, 0));
        when(tree.getSceneMaxLocation()).thenReturn(new Point(8, 0));
        when(tree.sizeX()).thenReturn(2);
        when(tree.getHash()).thenReturn(2L << 16);
        when(tree.getRenderable()).thenReturn(mock(Renderable.class));
        when(left.getGameObjects()).thenReturn(new GameObject[] {tree});
        when(right.getGameObjects()).thenReturn(new GameObject[] {tree});
        terrain.sceneryChanged(tree);
        when(client.getTickCount()).thenReturn(1, 2, 3);
        JsonArray spawned = update(false);
        assertEquals(1, spawned.size());
        assertEquals(
                initial.get(0).getAsJsonObject().get("id"),
                spawned.get(0).getAsJsonObject().get("id"));

        move(44);
        JsonArray moved = update(false);
        JsonObject retained = moved.get(1).getAsJsonObject();
        assertEquals(initial.get(1).getAsJsonObject().get("id"), retained.get("id"));
        assertEquals(
                1, retained.getAsJsonObject("source").getAsJsonArray("objects").size());

        when(right.getGameObjects()).thenReturn(new GameObject[0]);
        terrain.sceneryChanged(tree);
        JsonArray removed = update(false);
        assertEquals(1, removed.size());
        assertFalse(removed.get(0).getAsJsonObject().getAsJsonObject("source").has("objects"));
    }

    private JsonArray update(boolean snapshot) {
        return terrain.update(snapshot, client.getLocalPlayer().getLocalLocation(), null);
    }

    private void move(int x) {
        LocalPoint point = LocalPoint.fromScene(x, 0, view);
        when(client.getLocalPlayer().getLocalLocation()).thenReturn(point);
    }
}
