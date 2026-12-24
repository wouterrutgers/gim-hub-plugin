package gimhub;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;
import net.runelite.api.Constants;
import net.runelite.api.DecorativeObject;
import net.runelite.api.DynamicObject;
import net.runelite.api.GameObject;
import net.runelite.api.GroundObject;
import net.runelite.api.ObjectComposition;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.Renderable;
import net.runelite.api.Scene;
import net.runelite.api.SceneTilePaint;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WallObject;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;

final class LiveTerrain {
    private static final int RADIUS = 34;
    private static final int RECENTER = 4;
    private static final int SIZE = Constants.CHUNK_SIZE;
    private static final int WIDTH = Constants.SCENE_SIZE / SIZE;

    @RequiredArgsConstructor
    static final class MovingScenery {
        final Object key;
        final DynamicObject animation;
        final boolean onBoat;
        final int id;
        final int x;
        final int y;
        final int z;
        final int orientation;
        final int part;
        final int type;
        final int rotation;
        final int region;
    }

    @RequiredArgsConstructor
    private static final class Chunk {
        final int id;
        final int level;
        final int x;
        final int y;
        final int template;
        final int rotation;

        private int[] objects = new int[0];
        private final List<TileObject> dynamic = new ArrayList<>();
        private final List<GameObject> shared = new ArrayList<>();
        private boolean dirty = true;
        private int staticLength;
        private int length;
        private boolean changed = true;
        private boolean fresh = true;

        void append(int value) {
            if (length == objects.length) objects = Arrays.copyOf(objects, Math.max(32, length * 2));
            if (objects[length] != value) changed = true;
            objects[length++] = value;
        }

        // House themes can replace an entire floor. Patterned floors use the template.
        private int floor(Scene scene) {
            short[][][] overlays = scene.getOverlayIds();
            short[][][] underlays = scene.getUnderlayIds();
            if (overlays == null || underlays == null || overlays[level] == null || underlays[level] == null) return 0;
            int border = (overlays[level].length - Constants.SCENE_SIZE) / 2;
            int floor = 0;
            for (int i = x; i < x + SIZE; i++) {
                for (int j = y; j < y + SIZE; j++) {
                    int material = overlays[level][border + i][border + j] & 0x7fff;
                    if (material == 0) material = -(underlays[level][border + i][border + j] & 0x7fff);
                    if (material == 0 || floor != 0 && material != floor) return 0;
                    floor = material;
                }
            }
            return floor;
        }

        // Colours include seasonal changes and house themes. -1 resumes cache paint.
        private JsonArray paint(Tile[][] layer) {
            JsonArray runs = new JsonArray();
            JsonElement unpainted = new JsonPrimitive(-1);
            JsonElement previous = unpainted;
            for (int i = 0; i < SIZE; i++) {
                for (int j = 0; j < SIZE; j++) {
                    Tile tile = x + i < layer.length && y + j < layer[x + i].length ? layer[x + i][y + j] : null;
                    SceneTilePaint paint = tile == null ? null : tile.getSceneTilePaint();
                    JsonElement color = unpainted;
                    if (paint != null && paint.getTexture() == -1 && paint.getNeColor() != 12345678) {
                        int sw = paint.getSwColor();
                        if (sw == paint.getSeColor() && sw == paint.getNeColor() && sw == paint.getNwColor()) {
                            color = new JsonPrimitive(sw);
                        } else {
                            JsonArray corners = new JsonArray(4);
                            corners.add(sw);
                            corners.add(paint.getSeColor());
                            corners.add(paint.getNeColor());
                            corners.add(paint.getNwColor());
                            color = corners;
                        }
                    }
                    if (!color.equals(previous)) {
                        runs.add(i * SIZE + j);
                        runs.add(color);
                        previous = color;
                    }
                }
            }
            return runs;
        }

        JsonObject entry(int[][][] heights, Scene scene, Tile[][] layer, boolean includePaint) {
            JsonObject source = new JsonObject();
            source.addProperty("kind", "terrain");
            source.addProperty("id", template);
            // Rotate the template's south west vertex around the centre of the chunk.
            source.addProperty("x", (x + (rotation >= 2 ? SIZE : 0)) * Perspective.LOCAL_TILE_SIZE);
            source.addProperty("y", (y + (rotation == 1 || rotation == 2 ? SIZE : 0)) * Perspective.LOCAL_TILE_SIZE);
            source.addProperty("z", 0);
            source.addProperty("yaw", rotation * 512);
            if (heights != null) {
                source.addProperty("height", heights[level][x + SIZE / 2][y + SIZE / 2]);
                int material = floor(scene);
                if (material != 0) source.addProperty("floor", material);
            }
            if (includePaint) {
                JsonArray runs = paint(layer);
                if (runs.size() > 0) source.add("paint", runs);
            }
            if (length > 0) {
                JsonArray placements = new JsonArray();
                for (int i = 0; i < length; i += 8) {
                    JsonArray placement = new JsonArray(8);
                    for (int j = i; j < i + 8; j++) placement.add(objects[j]);
                    placements.add(placement);
                }
                source.add("objects", placements);
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("id", id);
            entry.add("source", source);
            return entry;
        }
    }

    final List<MovingScenery> moving = new ArrayList<>();
    private final Client client;
    private Scene scene;
    private int plane;
    private int baseX;
    private int baseY;
    private int centerX;
    private int centerY;
    private int lastTick;
    private Map<Integer, Chunk> chunks = Map.of();
    private final Set<GameObject> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<GameObject> claimed = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<TileObject> deck = new ArrayList<>();
    private Scene boatScene;
    private int boatPlane;

    LiveTerrain(Client client) {
        this.client = client;
    }

    private static int chunkId(int level, int x, int y) {
        return 1 + (level * WIDTH + x / SIZE) * WIDTH + y / SIZE;
    }

    void sceneryChanged(TileObject object) {
        WorldView view = object.getWorldView();
        if (view != client.getTopLevelWorldView()) {
            if (view.getScene() == boatScene) boatScene = null;
            return;
        }
        // Bridges and visible upper tiles contribute to the current plane's chunk.
        if (object instanceof GameObject) {
            invalidate((GameObject) object);
        } else {
            LocalPoint point = object.getLocalLocation();
            invalidate(point.getSceneX(), point.getSceneY());
        }
    }

    private void invalidate(GameObject game) {
        Point min = game.getSceneMinLocation();
        Point max = game.getSceneMaxLocation();
        for (int x = min.getX() / SIZE * SIZE; x <= max.getX(); x += SIZE) {
            for (int y = min.getY() / SIZE * SIZE; y <= max.getY(); y += SIZE) {
                invalidate(x, y);
            }
        }
    }

    private void invalidate(int x, int y) {
        Chunk chunk = chunks.get(chunkId(plane, x, y));
        if (chunk != null) chunk.dirty = true;
    }

    JsonArray update(boolean snapshot, LocalPoint point, WorldView boat) {
        WorldView view = client.getTopLevelWorldView();
        int x = point.getSceneX();
        int y = point.getSceneY();
        boolean reset = scene != view.getScene()
                || plane != view.getPlane()
                || baseX != view.getBaseX()
                || baseY != view.getBaseY();
        boolean moved = reset || Math.abs(centerX - x) >= RECENTER || Math.abs(centerY - y) >= RECENTER;
        int tick = client.getTickCount();
        if (!snapshot && !moved && lastTick == tick) return null;

        lastTick = tick;
        scene = view.getScene();
        plane = view.getPlane();
        baseX = view.getBaseX();
        baseY = view.getBaseY();
        Tile[][][] tiles = scene.getTiles();
        JsonArray delta = new JsonArray();
        if (moved || snapshot) {
            centerX = x;
            centerY = y;
            Map<Integer, Chunk> previous = chunks;
            if (reset) {
                chunks = Map.of();
                claimed.clear();
            }
            chunks = select(tiles, view);
            for (Chunk old : previous.values()) {
                if (!snapshot && !chunks.containsKey(old.id)) delta.add(-old.id);
                if (reset || chunks.get(old.id) == old) continue;
                // Another visible chunk can take over an object when its owner leaves range.
                for (GameObject game : old.shared) {
                    claimed.remove(game);
                    invalidate(game);
                }
            }
        }

        moving.clear();
        byte[][][] settings = view.getTileSettings();
        int[][][] heights = view.isInstance() ? view.getTileHeights() : null;
        for (Chunk chunk : chunks.values()) {
            if (chunk.level == plane) {
                int previous = chunk.length;
                if (chunk.dirty) populate(chunk, tiles, settings);
                // Impostors and animations can change without a spawn or despawn.
                chunk.length = chunk.staticLength;
                for (TileObject object : chunk.dynamic) place(chunk, object);
                if (chunk.length != previous) chunk.changed = true;
            }
            if (snapshot || chunk.changed) {
                delta.add(chunk.entry(heights, scene, tiles[chunk.level], snapshot || chunk.fresh));
                chunk.fresh = false;
            }
            chunk.changed = false;
        }
        // Boat pieces move with the deck, independently of the surrounding terrain chunks.
        if (boat == null) {
            boatScene = null;
            deck.clear();
        } else if (boatScene != boat.getScene() || boatPlane != boat.getPlane()) {
            boatScene = boat.getScene();
            boatPlane = boat.getPlane();
            deck.clear();
            seen.clear();
            // The hull is below the walkable deck.
            Tile[][][] levels = boat.getScene().getTiles();
            for (int level = 0; level <= boat.getPlane(); level++) {
                for (Tile[] row : levels[level]) {
                    for (Tile tile : row) {
                        if (tile != null) collect(null, tile);
                    }
                }
            }
        }
        for (TileObject object : deck) place(null, object);
        return snapshot || delta.size() != 0 ? delta : null;
    }

    private Map<Integer, Chunk> select(Tile[][][] tiles, WorldView view) {
        Map<Integer, Chunk> next = new LinkedHashMap<>();
        int firstX = Math.max(0, centerX - RADIUS) / SIZE * SIZE;
        int firstY = Math.max(0, centerY - RADIUS) / SIZE * SIZE;
        int[][][] templates = view.isInstance() ? view.getInstanceTemplateChunks() : null;
        for (int level = plane; level >= 0; level--) {
            Tile[][] layer = tiles[level];
            for (int x = firstX; x <= centerX + RADIUS && x < layer.length; x += SIZE) {
                int dx = Math.max(0, Math.max(x - centerX, centerX - (x + SIZE - 1)));
                for (int y = firstY; y <= centerY + RADIUS && y < layer[x].length; y += SIZE) {
                    int dy = Math.max(0, Math.max(y - centerY, centerY - (y + SIZE - 1)));
                    if (dx * dx + dy * dy > RADIUS * RADIUS) continue;

                    int chunkX = (baseX + x) / SIZE;
                    int chunkY = (baseY + y) / SIZE;
                    int planeId = level;
                    int rotation = 0;
                    if (templates != null) {
                        int template = templates[level][x / SIZE][y / SIZE];
                        if (template == -1) continue;
                        chunkX = template >> 14 & 0x3ff;
                        chunkY = template >> 3 & 0x7ff;
                        planeId = template >> 24 & 3;
                        rotation = template >> 1 & 3;
                    }

                    int region = (chunkX >> 3) * 256 + (chunkY >> 3);
                    int packed = region * 256 + planeId * 64 + (chunkX & 7) * 8 + (chunkY & 7);
                    // The same template can appear more than once in an instance.
                    int id = chunkId(level, x, y);
                    Chunk chunk = chunks.get(id);
                    if (chunk == null || chunk.template != packed || chunk.rotation != rotation) {
                        chunk = new Chunk(id, level, x, y, packed, rotation);
                    }
                    next.put(id, chunk);
                }
            }
        }
        return next;
    }

    private void populate(Chunk chunk, Tile[][][] tiles, byte[][][] settings) {
        for (GameObject game : chunk.shared) claimed.remove(game);
        chunk.shared.clear();
        chunk.dynamic.clear();
        chunk.length = 0;
        seen.clear();
        for (int i = chunk.x; i < chunk.x + SIZE && i < tiles[plane].length; i++) {
            for (int j = chunk.y; j < chunk.y + SIZE && j < tiles[plane][i].length; j++) {
                visit(chunk, tiles, settings, i, j);
            }
        }
        chunk.staticLength = chunk.length;
        chunk.dirty = false;
    }

    private void visit(Chunk chunk, Tile[][][] tiles, byte[][][] settings, int x, int y) {
        Tile tile = tiles[plane][x][y];
        if (tile != null) {
            collect(chunk, tile);
            if (tile.getBridge() != null) collect(chunk, tile.getBridge());
        }
        // Some scenery, such as a balloon above its basket, is visible from a lower plane.
        for (int level = plane + 1; level < tiles.length; level++) {
            Tile upper = tiles[level][x][y];
            if (upper != null && (settings[upper.getRenderLevel()][x][y] & Constants.TILE_FLAG_VIS_BELOW) != 0) {
                collect(chunk, upper);
            }
        }
    }

    private void collect(Chunk chunk, Tile tile) {
        WallObject wall = tile.getWallObject();
        if (wall != null) collect(chunk, wall, wall.getRenderable1(), wall.getRenderable2());
        GroundObject ground = tile.getGroundObject();
        if (ground != null) collect(chunk, ground, ground.getRenderable(), null);
        DecorativeObject decor = tile.getDecorativeObject();
        if (decor != null) collect(chunk, decor, decor.getRenderable(), decor.getRenderable2());
        for (GameObject game : tile.getGameObjects()) {
            // GameObject slots can contain actors. TileObject hash type 2 is scenery only.
            if (game == null || ((game.getHash() >>> 16) & 7) != 2 || !seen.add(game)) continue;
            if (chunk != null && spansChunks(game)) {
                if (!claimed.add(game)) continue;
                chunk.shared.add(game);
            }
            collect(chunk, game, game.getRenderable(), null);
        }
    }

    private static boolean spansChunks(GameObject game) {
        if (game.sizeX() <= 1 && game.sizeY() <= 1) return false;
        Point min = game.getSceneMinLocation();
        Point max = game.getSceneMaxLocation();
        return min.getX() / SIZE != max.getX() / SIZE || min.getY() / SIZE != max.getY() / SIZE;
    }

    private void collect(Chunk chunk, TileObject object, Renderable first, Renderable second) {
        if (chunk == null) deck.add(object);
        else if (first instanceof DynamicObject || second instanceof DynamicObject) chunk.dynamic.add(object);
        else place(chunk, object);
    }

    private void place(Chunk chunk, TileObject object) {
        if (object instanceof WallObject) {
            WallObject wall = (WallObject) object;
            add(chunk, wall, wall.getRenderable1(), wall.getConfig(), 0, 0, 0, 0);
            add(chunk, wall, wall.getRenderable2(), wall.getConfig(), 1, 0, 0, 0);
        } else if (object instanceof GroundObject) {
            GroundObject ground = (GroundObject) object;
            add(chunk, ground, ground.getRenderable(), ground.getConfig(), 0, 0, 0, 0);
        } else if (object instanceof DecorativeObject) {
            DecorativeObject decor = (DecorativeObject) object;
            add(chunk, decor, decor.getRenderable(), decor.getConfig(), 0, 0, decor.getXOffset(), decor.getYOffset());
            add(
                    chunk,
                    decor,
                    decor.getRenderable2(),
                    decor.getConfig(),
                    1,
                    0,
                    decor.getXOffset2(),
                    decor.getYOffset2());
        } else {
            GameObject game = (GameObject) object;
            add(chunk, game, game.getRenderable(), game.getConfig(), 0, game.getModelOrientation(), 0, 0);
        }
    }

    private void add(
            Chunk chunk, TileObject object, Renderable renderable, int config, int part, int yaw, int dx, int dy) {
        if (renderable == null) return;
        int id = object.getId();
        int x = object.getX() + dx;
        int y = object.getY() + dy;
        int z = object.getZ();
        int type = config & 31;
        int rotation = config >>> 6 & 3;
        DynamicObject dynamic = renderable instanceof DynamicObject ? (DynamicObject) renderable : null;
        if (dynamic != null) {
            ObjectComposition definition = client.getObjectDefinition(id);
            if (definition.getImpostorIds() != null) {
                ObjectComposition transformed = definition.getImpostor();
                if (transformed == null) return;
                id = transformed.getId();
            }
        }
        boolean onBoat = chunk == null;
        if (onBoat || dynamic != null && dynamic.getAnimation() != null) {
            moving.add(new MovingScenery(
                    part == 0 ? object : renderable,
                    dynamic,
                    onBoat,
                    id,
                    x,
                    y,
                    z,
                    yaw,
                    part,
                    type,
                    rotation,
                    onBoat ? -1 : chunk.template >> 8));
            return;
        }

        chunk.append(id);
        chunk.append(x);
        chunk.append(y);
        chunk.append(z);
        chunk.append(yaw);
        chunk.append(part);
        chunk.append(type);
        chunk.append(rotation);
    }
}
