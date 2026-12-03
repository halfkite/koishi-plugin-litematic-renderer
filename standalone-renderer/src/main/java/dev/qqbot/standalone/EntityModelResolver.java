package dev.qqbot.standalone;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.qqbot.standalone.Geometry.BakedModel;
import dev.qqbot.standalone.Geometry.Direction;
import dev.qqbot.standalone.Geometry.Quad;
import dev.qqbot.standalone.Geometry.Vec3;
import dev.qqbot.standalone.Geometry.Vertex;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

final class EntityModelResolver {
    private final ResourcePacks resources;
    private final ModelResolver blockModels;
    private final Map<String, BakedModel> models = new ConcurrentHashMap<>();
    private final Map<String, BufferedImage> composedTextures = new ConcurrentHashMap<>();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    EntityModelResolver(ResourcePacks resources, ModelResolver blockModels) {
        this.resources = resources;
        this.blockModels = blockModels;
    }

    BakedModel resolve(Litematic.Entity entity) {
        String id = entity.id();
        if (id.equals("minecraft:item_frame") || id.equals("minecraft:glow_item_frame")) {
            int facing = facing(entity);
            int itemRotation = itemRotation(entity);
            boolean invisible = invisible(entity);
            String item = itemId(entity);
            boolean fullMap = "minecraft:filled_map".equals(item) && hasMapId(entity);
            int potionColor = potionColor(entity, item);
            String key = id + ":" + facing + ":" + itemRotation + ":" + invisible + ":" + item + ":" + fullMap + ":" + potionColor;
            return models.computeIfAbsent(key, ignored -> itemFrame(id, facing, itemRotation, invisible, item, fullMap, potionColor));
        }
        if (minecartBlock(id) != null || id.equals("minecraft:minecart")) {
            String key = id + ":" + Float.floatToIntBits(entity.yaw());
            return models.computeIfAbsent(key, ignored -> minecart(id, entity.yaw()));
        }
        if (id.equals("minecraft:painting")) {
            int facing = paintingFacing(entity);
            String variant = paintingVariant(entity);
            String key = id + ":" + facing + ":" + variant;
            return models.computeIfAbsent(key, ignored -> painting(facing, variant));
        }
        if (id.equals("minecraft:armor_stand")) {
            String key = id + ":" + Float.floatToIntBits(entity.yaw());
            return models.computeIfAbsent(key, ignored -> armorStand(entity.yaw()));
        }
        if (isBoat(id)) {
            String wood = boatWoodType(id, entity);
            boolean chest = id.contains("chest_");
            String key = "boat:" + wood + ":" + chest + ":" + Float.floatToIntBits(entity.yaw());
            return models.computeIfAbsent(key, ignored -> boat(wood, chest, entity.yaw()));
        }
        if (id.equals("minecraft:item")) {
            String item = itemId(entity);
            int potionColor = potionColor(entity, item);
            String key = "item:" + item + ":" + potionColor + ":" + Float.floatToIntBits(entity.yaw());
            return models.computeIfAbsent(key, ignored -> droppedItem(item, potionColor, entity.yaw()));
        }
        if (warned.add(id)) System.err.println("Unsupported entity renderer: " + id);
        return new BakedModel(List.of());
    }

    private BakedModel itemFrame(String entityId, int facing, int itemRotation, boolean invisible,
                                 String item, boolean isMap, int potionColor) {
        List<Quad> quads = new ArrayList<>();
        boolean glow = entityId.equals("minecraft:glow_item_frame");
        boolean shade = !glow;
        double yaw = facingYaw(facing);
        double pitch = facingPitch(facing);

        if (!invisible) {
            BufferedImage wood = resources.texture("minecraft:block/birch_planks");
            BufferedImage back = resources.texture(glow
                    ? "minecraft:block/glow_item_frame" : "minecraft:block/item_frame");
            double half = isMap ? 0.50 : 0.375;
            double border = 0.0625;
            double inner = half - border;
            // Frame thickness: [-0.03125, +0.03125] relative to mount point (already at surface +/- 1/32)
            addBox(quads, wood, new Vec3(-half, -half, -0.03125), new Vec3(half, -inner, 0.03125), yaw, pitch, shade);
            addBox(quads, wood, new Vec3(-half, inner, -0.03125), new Vec3(half, half, 0.03125), yaw, pitch, shade);
            addBox(quads, wood, new Vec3(-half, -inner, -0.03125), new Vec3(-inner, inner, 0.03125), yaw, pitch, shade);
            addBox(quads, wood, new Vec3(inner, -inner, -0.03125), new Vec3(half, inner, 0.03125), yaw, pitch, shade);
            addBox(quads, back, new Vec3(-inner, -inner, -0.03125), new Vec3(inner, inner, 0.005), yaw, pitch, shade);
        }

        if (item != null) {
            double rotAngle = -itemRotation * (Math.PI / 4.0);
            if (isMap) {
                double mapHalf = 0.4375;
                BufferedImage mapTex = resources.hasTexture("minecraft:map/map_background")
                        ? resources.texture("minecraft:map/map_background")
                        : resources.texture("minecraft:item/filled_map");
                addRotatedPlane(quads, mapTex, -mapHalf, -mapHalf, mapHalf, mapHalf, 0.036,
                        -itemRotation * (Math.PI / 2.0), yaw, pitch, shade);
            } else {
                appendItemInFrame(quads, item, potionColor, rotAngle, yaw, pitch, shade);
            }
        }
        return new BakedModel(List.copyOf(quads));
    }

    private void appendItemInFrame(List<Quad> quads, String item, int potionColor,
                                   double itemZRot, double frameYaw, double framePitch, boolean shade) {
        ItemVisual visual = resolveItemVisual(item, potionColor);
        if (visual.sprite != null) {
            double r = 0.25;
            addRotatedPlane(quads, visual.sprite, -r, -r, r, r, 0.040, itemZRot, frameYaw, framePitch, shade);
            return;
        }
        if (visual.blockModel != null && !visual.blockModel.quads().isEmpty()) {
            for (Quad bq : visual.blockModel.quads()) {
                BufferedImage tex = bq.tintIndex() >= 0 ? applyBlockItemTint(bq.texture(), item) : bq.texture();
                Vertex[] verts = new Vertex[bq.vertices().length];
                for (int i = 0; i < verts.length; i++) {
                    Vertex v = bq.vertices()[i];
                    Vec3 p = v.position().add(-0.5, -0.5, -0.5);
                    p = rotateZ(p, itemZRot);
                    // Snug inside the 10x10 inner frame without spilling onto the birch rim
                    p = new Vec3(p.x() * 0.36, p.y() * 0.36, p.z() * 0.14 + 0.085);
                    p = transform(p, frameYaw, framePitch);
                    verts[i] = new Vertex(p, v.u(), v.v());
                }
                quads.add(new Quad(verts, tex, null, -1, shade && bq.shade(), false));
            }
            return;
        }
        Identifier id = Identifier.parse(item);
        BufferedImage fallback = resources.firstTexture(id.namespace + ":item/" + id.path,
                id.namespace + ":block/" + id.path);
        double r = 0.25;
        addRotatedPlane(quads, fallback, -r, -r, r, r, 0.040, itemZRot, frameYaw, framePitch, shade);
    }

    private record ItemVisual(BufferedImage sprite, BakedModel blockModel) {}

    private ItemVisual resolveItemVisual(String itemId, int potionColor) {
        Identifier id = Identifier.parse(itemId);
        // Check legacy/generated item model JSON first
        ItemModelData model = loadItemModel("item/" + id.path, new HashSet<>());
        if (model != null && model.textures.containsKey("layer0")) {
            BufferedImage composed = composeItemSprite(itemId, model.textures, potionColor);
            if (composed != null) return new ItemVisual(composed, null);
        }
        // Check items/<path>.json (1.21.4+ / 26.2 item definition pointing to generated sprite or block model)
        String linkedBlockModel = null;
        if (model == null) {
            String targetModel = readItemsDefinitionModel(id);
            if (targetModel != null) {
                Identifier targetId = Identifier.parse(targetModel);
                if (targetId.path.startsWith("item/")) {
                    ItemModelData sub = loadItemModel(targetId.path, new HashSet<>());
                    if (sub != null && sub.textures.containsKey("layer0")) {
                        BufferedImage composed = composeItemSprite(itemId, sub.textures, potionColor);
                        if (composed != null) return new ItemVisual(composed, null);
                    }
                    String texName = targetId.namespace + ":" + targetId.path;
                    if (resources.hasTexture(texName)) {
                        return new ItemVisual(resources.texture(texName), null);
                    }
                } else if (targetId.path.startsWith("block/")) {
                    linkedBlockModel = targetId.namespace + ":" + targetId.path;
                }
            }
        }
        // Direct 2D item texture present in pack?
        String directItemTex = id.namespace + ":item/" + id.path;
        if (resources.hasTexture(directItemTex)) {
            return new ItemVisual(resources.texture(directItemTex), null);
        }
        // Direct block model from items/<path>.json (e.g. sculk_sensor -> block/sculk_sensor_inactive)
        if (linkedBlockModel != null) {
            BakedModel direct = blockModels.resolveModel(linkedBlockModel);
            if (!direct.quads().isEmpty()) {
                return new ItemVisual(null, direct);
            }
        }
        // 3D block model fallback (for diamond_block, heavy_core, chest, copper_bulb, stairs, etc.)
        BakedModel blockModel = blockModels.resolve(new Litematic.BlockState(itemId, Map.of()));
        if (!blockModel.quads().isEmpty()) {
            return new ItemVisual(null, blockModel);
        }
        return new ItemVisual(null, null);
    }

    private record ItemModelData(String parent, Map<String, String> textures) {}

    private ItemModelData loadItemModel(String modelPath, Set<String> stack) {
        Identifier id = Identifier.parse(modelPath);
        String key = id.namespace + ":" + id.path;
        if (!stack.add(key)) return null;
        String jsonPath = "assets/" + id.namespace + "/models/" + id.path + ".json";
        JsonObject root = resources.json(jsonPath).filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject).orElse(null);
        if (root == null) return null;
        String parent = root.has("parent") ? root.get("parent").getAsString() : null;
        Map<String, String> textures = new LinkedHashMap<>();
        if (parent != null) {
            ItemModelData p = loadItemModel(parent, stack);
            if (p != null) textures.putAll(p.textures);
        }
        if (root.has("textures") && root.get("textures").isJsonObject()) {
            for (var entry : root.getAsJsonObject("textures").entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    textures.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
        return new ItemModelData(parent, textures);
    }

    private String readItemsDefinitionModel(Identifier id) {
        String path = "assets/" + id.namespace + "/items/" + id.path + ".json";
        JsonObject root = resources.json(path).filter(JsonElement::isJsonObject).map(JsonElement::getAsJsonObject).orElse(null);
        if (root == null || !root.has("model") || !root.get("model").isJsonObject()) return null;
        return extractItemDefinitionModel(root.getAsJsonObject("model"));
    }

    private static String extractItemDefinitionModel(JsonObject node) {
        if (node == null) return null;
        if (node.has("model") && node.get("model").isJsonPrimitive()) {
            return node.get("model").getAsString();
        }
        if (node.has("model") && node.get("model").isJsonObject()) {
            String found = extractItemDefinitionModel(node.getAsJsonObject("model"));
            if (found != null) return found;
        }
        if (node.has("on_false") && node.get("on_false").isJsonObject()) {
            String found = extractItemDefinitionModel(node.getAsJsonObject("on_false"));
            if (found != null) return found;
        }
        if (node.has("fallback") && node.get("fallback").isJsonObject()) {
            String found = extractItemDefinitionModel(node.getAsJsonObject("fallback"));
            if (found != null) return found;
        }
        if (node.has("entries") && node.get("entries").isJsonArray()) {
            for (JsonElement el : node.getAsJsonArray("entries")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("model") && el.getAsJsonObject().get("model").isJsonObject()) {
                    String found = extractItemDefinitionModel(el.getAsJsonObject().getAsJsonObject("model"));
                    if (found != null) return found;
                }
            }
        }
        if (node.has("cases") && node.get("cases").isJsonArray()) {
            for (JsonElement el : node.getAsJsonArray("cases")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("model") && el.getAsJsonObject().get("model").isJsonObject()) {
                    String found = extractItemDefinitionModel(el.getAsJsonObject().getAsJsonObject("model"));
                    if (found != null) return found;
                }
            }
        }
        return null;
    }

    private BufferedImage composeItemSprite(String itemId, Map<String, String> textures, int potionColor) {
        String key = itemId + ":" + potionColor + ":" + textures.getOrDefault("layer0", "")
                + ":" + textures.getOrDefault("layer1", "");
        return composedTextures.computeIfAbsent(key, ignored -> {
            List<String> layerKeys = List.of("layer0", "layer1", "layer2");
            BufferedImage base = null;
            Graphics2D g = null;
            for (String lk : layerKeys) {
                String ref = textures.get(lk);
                if (ref == null || ref.startsWith("#")) continue;
                String texId = ref.contains(":") ? ref : "minecraft:" + ref;
                if (!resources.hasTexture(texId)) continue;
                BufferedImage layerImg = resources.texture(texId);
                if (texId.endsWith("potion_overlay")) {
                    layerImg = tintImage(layerImg, potionColor);
                } else if ("layer0".equals(lk) && needsItemTint(itemId)) {
                    layerImg = applyBlockItemTint(layerImg, itemId);
                }
                if (base == null) {
                    int h = layerImg.getHeight() >= layerImg.getWidth() && layerImg.getHeight() % layerImg.getWidth() == 0
                            ? layerImg.getWidth() : layerImg.getHeight();
                    base = new BufferedImage(layerImg.getWidth(), h, BufferedImage.TYPE_INT_ARGB);
                    g = base.createGraphics();
                    g.drawImage(layerImg, 0, 0, base.getWidth(), base.getHeight(), 0, 0, layerImg.getWidth(), h, null);
                } else {
                    int h = layerImg.getHeight() >= layerImg.getWidth() && layerImg.getHeight() % layerImg.getWidth() == 0
                            ? layerImg.getWidth() : layerImg.getHeight();
                    g.drawImage(layerImg, 0, 0, base.getWidth(), base.getHeight(), 0, 0, layerImg.getWidth(), h, null);
                }
            }
            if (g != null) g.dispose();
            return base;
        });
    }

    private BufferedImage applyBlockItemTint(BufferedImage src, String itemId) {
        int color = 0x77ab2f;
        String path = Identifier.parse(itemId).path;
        if (path.contains("spruce")) color = 0x619961;
        else if (path.contains("birch")) color = 0x80a755;
        else if (path.equals("lily_pad")) color = 0x208030;
        else if (path.contains("grass") || path.contains("fern") || path.contains("sugar_cane")) color = 0x91bd59;
        else if (path.equals("water_bucket") || path.equals("water")) color = 0x3f76e4;
        else if (!needsItemTint(itemId)) return src;
        return tintImage(src, color);
    }

    private static boolean needsItemTint(String itemId) {
        String p = Identifier.parse(itemId).path;
        return p.contains("leaves") || p.equals("grass_block") || p.equals("short_grass")
                || p.equals("tall_grass") || p.equals("fern") || p.equals("large_fern")
                || p.equals("vine") || p.equals("lily_pad") || p.equals("sugar_cane");
    }

    private static BufferedImage tintImage(BufferedImage src, int color) {
        int w = src.getWidth(), h = src.getHeight();
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int tr = (color >> 16) & 0xFF, tg = (color >> 8) & 0xFF, tb = color & 0xFF;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = src.getRGB(x, y);
                int a = p >>> 24;
                if (a == 0) continue;
                int r = ((p >> 16) & 0xFF) * tr / 255;
                int g = ((p >> 8) & 0xFF) * tg / 255;
                int b = (p & 0xFF) * tb / 255;
                dst.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return dst;
    }

    private static int facing(Litematic.Entity entity) {
        Object value = first(entity.data(), "Facing", "facing");
        return value instanceof Number number ? number.intValue() : 3;
    }

    private static int itemRotation(Litematic.Entity entity) {
        Object value = first(entity.data(), "ItemRotation", "item_rotation");
        return value instanceof Number number ? Math.floorMod(number.intValue(), 8) : 0;
    }

    private static boolean invisible(Litematic.Entity entity) {
        Object value = first(entity.data(), "Invisible", "invisible");
        if (value instanceof Boolean b) return b;
        return value instanceof Number n && n.intValue() != 0;
    }

    private static int paintingFacing(Litematic.Entity entity) {
        Object value = first(entity.data(), "facing", "Facing");
        if (value instanceof Number n) {
            int f = n.intValue();
            // Modern MC horizontal 0=south, 1=west, 2=north, 3=east -> 3D Facing (3=S,4=W,2=N,5=E)
            if (f == 0) return 3;
            if (f == 1) return 4;
            if (f == 2 && entity.data().containsKey("facing")) return 2;
            if (f == 3 && entity.data().containsKey("facing")) return 5;
            return f;
        }
        return 3;
    }

    private static String paintingVariant(Litematic.Entity entity) {
        Object v = first(entity.data(), "variant", "Motive", "motive");
        return v instanceof String s && !s.isBlank() ? s : "minecraft:kebab";
    }

    private static double facingYaw(int facing) {
        return switch (facing) {
            case 2 -> Math.PI;
            case 4 -> -Math.PI / 2;
            case 5 -> Math.PI / 2;
            default -> 0;
        };
    }

    private static double facingPitch(int facing) {
        return facing == 0 ? Math.PI / 2 : facing == 1 ? -Math.PI / 2 : 0;
    }

    private static boolean hasMapId(Litematic.Entity entity) {
        Map<String, Object> item = compound(first(entity.data(), "Item", "item"));
        if (item == null) return false;
        Map<String, Object> comp = compound(first(item, "components", "tag"));
        return comp != null && (comp.containsKey("minecraft:map_id") || comp.containsKey("map"));
    }

    private static String itemId(Litematic.Entity entity) {
        Map<String, Object> item = compound(first(entity.data(), "Item", "item"));
        Object id = item == null ? null : first(item, "id", "Id", "name", "Name");
        return id instanceof String value && !value.isBlank() ? value : null;
    }

    private static int potionColor(Litematic.Entity entity, String itemId) {
        if (itemId == null || !itemId.contains("potion")) return 0x385DC6;
        Map<String, Object> item = compound(first(entity.data(), "Item", "item"));
        Map<String, Object> comp = item == null ? null : compound(first(item, "components", "tag"));
        Map<String, Object> pc = comp == null ? null : compound(first(comp, "minecraft:potion_contents", "potion_contents"));
        if (pc != null) {
            Object custom = pc.get("custom_color");
            if (custom instanceof Number n) return n.intValue() & 0xFFFFFF;
            Object pot = pc.get("potion");
            if (pot instanceof String p) {
                if (p.contains("healing")) return 0xF82423;
                if (p.contains("regeneration")) return 0xCD5CAB;
                if (p.contains("swiftness")) return 0x7CAFC6;
                if (p.contains("strength")) return 0x932423;
                if (p.contains("fire_resistance")) return 0xE49A3A;
                if (p.contains("night_vision")) return 0x1F1FA1;
                if (p.contains("invisibility")) return 0x7F8392;
                if (p.contains("poison")) return 0x4E9331;
                if (p.contains("water")) return 0x385DC6;
            }
        }
        return 0xF800F8;
    }

    private static Object first(Map<String, Object> data, String... keys) {
        if (data == null) return null;
        for (String key : keys) if (data.containsKey(key)) return data.get(key);
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> compound(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static void addRotatedPlane(List<Quad> target, BufferedImage texture,
                                        double x1, double y1, double x2, double y2, double z,
                                        double rotZ, double yaw, double pitch, boolean shade) {
        Vec3[] points = {
            rotateZ(new Vec3(x1, y1, z), rotZ),
            rotateZ(new Vec3(x2, y1, z), rotZ),
            rotateZ(new Vec3(x2, y2, z), rotZ),
            rotateZ(new Vec3(x1, y2, z), rotZ)
        };
        Vertex[] vertices = new Vertex[4];
        double[] u = {0, 16, 16, 0}, v = {16, 16, 0, 0};
        for (int index = 0; index < 4; index++) {
            vertices[index] = new Vertex(transform(points[index], yaw, pitch), u[index], v[index]);
        }
        target.add(new Quad(vertices, texture, null, -1, shade, false));
    }

    private static void addBox(List<Quad> target, BufferedImage texture, Vec3 from, Vec3 to,
                               double yaw, double pitch, boolean shade) {
        Vec3[] p = {
            new Vec3(from.x(), from.y(), from.z()), new Vec3(to.x(), from.y(), from.z()),
            new Vec3(to.x(), to.y(), from.z()), new Vec3(from.x(), to.y(), from.z()),
            new Vec3(from.x(), from.y(), to.z()), new Vec3(to.x(), from.y(), to.z()),
            new Vec3(to.x(), to.y(), to.z()), new Vec3(from.x(), to.y(), to.z())
        };
        addFace(target, texture, new Vec3[]{p[4], p[5], p[6], p[7]}, yaw, pitch, shade);
        addFace(target, texture, new Vec3[]{p[1], p[0], p[3], p[2]}, yaw, pitch, shade);
        addFace(target, texture, new Vec3[]{p[0], p[4], p[7], p[3]}, yaw, pitch, shade);
        addFace(target, texture, new Vec3[]{p[5], p[1], p[2], p[6]}, yaw, pitch, shade);
        addFace(target, texture, new Vec3[]{p[7], p[6], p[2], p[3]}, yaw, pitch, shade);
        addFace(target, texture, new Vec3[]{p[0], p[1], p[5], p[4]}, yaw, pitch, shade);
    }

    private static void addFace(List<Quad> target, BufferedImage texture, Vec3[] points,
                                double yaw, double pitch, boolean shade) {
        Vertex[] vertices = new Vertex[4];
        double[] u = {0, 16, 16, 0}, v = {16, 16, 0, 0};
        for (int index = 0; index < 4; index++) {
            vertices[index] = new Vertex(transform(points[index], yaw, pitch), u[index], v[index]);
        }
        target.add(new Quad(vertices, texture, null, -1, shade, false));
    }

    private static Vec3 transform(Vec3 point, double yaw, double pitch) {
        return rotateX(rotateY(point, yaw), pitch);
    }

    private BakedModel painting(int facing, String variant) {
        Identifier varId = Identifier.parse(variant);
        String texId = varId.namespace + ":painting/" + varId.path;
        BufferedImage front = resources.hasTexture(texId) ? resources.texture(texId)
                : resources.texture("minecraft:painting/kebab");
        BufferedImage back = resources.hasTexture("minecraft:painting/back")
                ? resources.texture("minecraft:painting/back") : resources.texture("minecraft:block/oak_planks");
        int wBlocks = Math.max(1, Math.min(4, front.getWidth() / 16));
        int hBlocks = Math.max(1, Math.min(4, front.getHeight() / 16));
        double hx = wBlocks * 0.5;
        double hy = hBlocks * 0.5;
        double yaw = facingYaw(facing);
        double pitch = facingPitch(facing);
        List<Quad> quads = new ArrayList<>();
        addBox(quads, back, new Vec3(-hx, -hy, -0.03125), new Vec3(hx, hy, 0.025), yaw, pitch, true);
        addRotatedPlane(quads, front, -hx, -hy, hx, hy, 0.03125, 0, yaw, pitch, true);
        return new BakedModel(List.copyOf(quads));
    }

    private BakedModel armorStand(float yaw) {
        List<Quad> quads = new ArrayList<>();
        double rot = Math.toRadians(180.0 - yaw);
        BufferedImage stone = resources.texture("minecraft:block/smooth_stone");
        BufferedImage wood = resources.texture("minecraft:block/oak_planks");
        // Base plate
        addBox(quads, stone, new Vec3(-0.375, 0.0, -0.375), new Vec3(0.375, 0.0625, 0.375), rot, 0, true);
        // Legs
        addBox(quads, wood, new Vec3(-0.18, 0.0625, -0.06), new Vec3(-0.06, 0.75, 0.06), rot, 0, true);
        addBox(quads, wood, new Vec3(0.06, 0.0625, -0.06), new Vec3(0.18, 0.75, 0.06), rot, 0, true);
        // Hip + twin torso ribs + shoulder bar + head post (authentic MC armor stand silhouette)
        addBox(quads, wood, new Vec3(-0.22, 0.75, -0.06), new Vec3(0.22, 0.87, 0.06), rot, 0, true);
        addBox(quads, wood, new Vec3(-0.18, 0.87, -0.06), new Vec3(-0.06, 1.32, 0.06), rot, 0, true);
        addBox(quads, wood, new Vec3(0.06, 0.87, -0.06), new Vec3(0.18, 1.32, 0.06), rot, 0, true);
        addBox(quads, wood, new Vec3(-0.375, 1.32, -0.06), new Vec3(0.375, 1.44, 0.06), rot, 0, true);
        addBox(quads, wood, new Vec3(-0.06, 1.44, -0.06), new Vec3(0.06, 1.85, 0.06), rot, 0, true);
        return new BakedModel(List.copyOf(quads));
    }

    private static boolean isBoat(String id) {
        return id.equals("minecraft:boat") || id.equals("minecraft:chest_boat")
                || id.endsWith("_boat") || id.endsWith("_chest_boat")
                || id.endsWith("_raft") || id.endsWith("_chest_raft");
    }

    private static String boatWoodType(String id, Litematic.Entity entity) {
        Object t = first(entity.data(), "Type", "type");
        if (t instanceof String s && !s.isBlank()) return Identifier.parse(s).path;
        String path = Identifier.parse(id).path;
        if (path.endsWith("_chest_boat")) return path.substring(0, path.length() - "_chest_boat".length());
        if (path.endsWith("_boat")) return path.substring(0, path.length() - "_boat".length());
        if (path.endsWith("_chest_raft")) return path.substring(0, path.length() - "_chest_raft".length());
        if (path.endsWith("_raft")) return path.substring(0, path.length() - "_raft".length());
        return "oak";
    }

    private BakedModel boat(String wood, boolean chest, float yaw) {
        List<Quad> quads = new ArrayList<>();
        double rot = Math.toRadians(90.0 - yaw);
        BufferedImage planks = resources.hasTexture("minecraft:block/" + wood + "_planks")
                ? resources.texture("minecraft:block/" + wood + "_planks")
                : resources.texture("minecraft:block/oak_planks");
        // Floor + 4 hull sides + paddles
        addBox(quads, planks, new Vec3(-0.55, 0.0, -0.80), new Vec3(0.55, 0.12, 0.80), rot, 0, true);
        addBox(quads, planks, new Vec3(-0.62, 0.10, -0.82), new Vec3(-0.50, 0.42, 0.82), rot, 0, true);
        addBox(quads, planks, new Vec3(0.50, 0.10, -0.82), new Vec3(0.62, 0.42, 0.82), rot, 0, true);
        addBox(quads, planks, new Vec3(-0.55, 0.10, -0.88), new Vec3(0.55, 0.42, -0.76), rot, 0, true);
        addBox(quads, planks, new Vec3(-0.55, 0.10, 0.76), new Vec3(0.55, 0.42, 0.88), rot, 0, true);
        addBox(quads, planks, new Vec3(-0.92, 0.28, -0.10), new Vec3(-0.52, 0.34, 0.12), rot, 0, true);
        addBox(quads, planks, new Vec3(0.52, 0.28, -0.10), new Vec3(0.92, 0.34, 0.12), rot, 0, true);
        if (chest) {
            Litematic.BlockState chestState = new Litematic.BlockState("minecraft:chest",
                    Map.of("facing", "north", "type", "single"));
            for (Quad q : blockModels.resolve(chestState).quads()) {
                Vertex[] verts = new Vertex[q.vertices().length];
                for (int i = 0; i < verts.length; i++) {
                    Vertex v = q.vertices()[i];
                    Vec3 p = v.position().add(-0.5, 0.0, -0.5);
                    p = new Vec3(p.x() * 0.68, p.y() * 0.68 + 0.12, p.z() * 0.68 - 0.25);
                    p = rotateY(p, rot);
                    verts[i] = new Vertex(p, v.u(), v.v());
                }
                quads.add(new Quad(verts, q.texture(), null, -1, q.shade(), false));
            }
        }
        return new BakedModel(List.copyOf(quads));
    }

    private BakedModel droppedItem(String item, int potionColor, float yaw) {
        if (item == null) return new BakedModel(List.of());
        List<Quad> quads = new ArrayList<>();
        double rot = Math.toRadians(180.0 - yaw);
        ItemVisual visual = resolveItemVisual(item, potionColor);
        if (visual.sprite != null) {
            double r = 0.20;
            addRotatedPlane(quads, visual.sprite, -r, -r + 0.36, r, r + 0.36, 0.0, 0, rot, 0, true);
        } else if (visual.blockModel != null) {
            for (Quad bq : visual.blockModel.quads()) {
                BufferedImage tex = bq.tintIndex() >= 0 ? applyBlockItemTint(bq.texture(), item) : bq.texture();
                Vertex[] verts = new Vertex[bq.vertices().length];
                for (int i = 0; i < verts.length; i++) {
                    Vertex v = bq.vertices()[i];
                    Vec3 p = v.position().add(-0.5, -0.5, -0.5);
                    p = new Vec3(p.x() * 0.28, p.y() * 0.28 + 0.32, p.z() * 0.28);
                    p = rotateY(p, rot);
                    verts[i] = new Vertex(p, v.u(), v.v());
                }
                quads.add(new Quad(verts, tex, null, -1, bq.shade(), false));
            }
        }
        return new BakedModel(List.copyOf(quads));
    }

    private static Litematic.BlockState minecartBlock(String id) {
        return switch (id) {
            case "minecraft:hopper_minecart" -> new Litematic.BlockState("minecraft:hopper", Map.of("enabled", "true", "facing", "down"));
            case "minecraft:chest_minecart" -> new Litematic.BlockState("minecraft:chest", Map.of("facing", "north", "type", "single"));
            case "minecraft:tnt_minecart" -> new Litematic.BlockState("minecraft:tnt", Map.of());
            case "minecraft:furnace_minecart" -> new Litematic.BlockState("minecraft:furnace", Map.of("facing", "north", "lit", "false"));
            case "minecraft:command_block_minecart" -> new Litematic.BlockState("minecraft:command_block", Map.of("facing", "north"));
            default -> null;
        };
    }

    private BakedModel minecart(String id, float yaw) {
        List<Quad> quads = new ArrayList<>();
        BufferedImage texture = resources.firstTexture("minecraft:entity/minecart/minecart", "minecraft:entity/minecart");
        double entityRotation = Math.toRadians(180.0 - yaw);

        addMinecartPart(quads, texture, 0, 10, -10, -8, -1, 20, 16, 2,
            0, 4, 0, Math.PI / 2, 0, entityRotation);
        addMinecartPart(quads, texture, 0, 0, -8, -9, -1, 16, 8, 2,
            -9, 4, 0, 0, Math.PI * 3 / 2, entityRotation);
        addMinecartPart(quads, texture, 0, 0, -8, -9, -1, 16, 8, 2,
            9, 4, 0, 0, Math.PI / 2, entityRotation);
        addMinecartPart(quads, texture, 0, 0, -8, -9, -1, 16, 8, 2,
            0, 4, -7, 0, Math.PI, entityRotation);
        addMinecartPart(quads, texture, 0, 0, -8, -9, -1, 16, 8, 2,
            0, 4, 7, 0, 0, entityRotation);

        Litematic.BlockState embedded = minecartBlock(id);
        if (embedded != null) {
            boolean isHopper = "minecraft:hopper_minecart".equals(id);
            for (Quad quad : blockModels.resolve(embedded).quads()) {
                Vertex[] vertices = new Vertex[quad.vertices().length];
                for (int index = 0; index < vertices.length; index++) {
                    Vertex vertex = quad.vertices()[index];
                    Vec3 point = isHopper
                            ? rotateY(vertex.position(), Math.PI / 2).add(-0.5, -7.0 / 16.0, 0.5)
                            : vertex.position().add(-0.5, -0.5, -0.5);
                    point = multiply(point, isHopper ? 0.72 : 0.68);
                    point = rotateY(point, entityRotation).add(0, isHopper ? 0.34 : 0.42, 0);
                    vertices[index] = new Vertex(point, vertex.u(), vertex.v());
                }
                quads.add(new Quad(vertices, quad.texture(), null, quad.tintIndex(), quad.shade(), false));
            }
        }
        return new BakedModel(List.copyOf(quads));
    }

    private static void addMinecartPart(List<Quad> target, BufferedImage texture, int textureU, int textureV,
                                        double x, double y, double z, double sizeX, double sizeY, double sizeZ,
                                        double pivotX, double pivotY, double pivotZ,
                                        double pitch, double partYaw, double entityYaw) {
        UnaryOperator<Vec3> transform = point -> {
            Vec3 transformed = rotateX(point, pitch);
            transformed = rotateY(transformed, partYaw).add(pivotX, pivotY, pivotZ);
            transformed = new Vec3(-transformed.x() / 16.0, -transformed.y() / 16.0, transformed.z() / 16.0);
            return rotateY(transformed, entityYaw).add(0, 0.375, 0);
        };
        addModelCuboid(target, texture, textureU, textureV, x, y, z, sizeX, sizeY, sizeZ, transform);
    }

    private static void addModelCuboid(List<Quad> target, BufferedImage texture, int textureU, int textureV,
                                       double x, double y, double z, double sizeX, double sizeY, double sizeZ,
                                       UnaryOperator<Vec3> transform) {
        double x2 = x + sizeX, y2 = y + sizeY, z2 = z + sizeZ;
        Vec3 p0 = new Vec3(x, y, z), p1 = new Vec3(x2, y, z);
        Vec3 p2 = new Vec3(x2, y2, z), p3 = new Vec3(x, y2, z);
        Vec3 p4 = new Vec3(x, y, z2), p5 = new Vec3(x2, y, z2);
        Vec3 p6 = new Vec3(x2, y2, z2), p7 = new Vec3(x, y2, z2);

        double u0 = textureU;
        double u1 = u0 + sizeZ;
        double u2 = u1 + sizeX;
        double u3 = u2 + sizeX;
        double u4 = u2 + sizeZ;
        double u5 = u4 + sizeX;
        double v0 = textureV;
        double v1 = v0 + sizeZ;
        double v2 = v1 + sizeY;

        addFace(target, texture, new Vec3[]{p5, p4, p0, p1}, u1, v0, u2, v1, transform);
        addFace(target, texture, new Vec3[]{p2, p3, p7, p6}, u2, v1, u3, v0, transform);
        addFace(target, texture, new Vec3[]{p0, p4, p7, p3}, u0, v1, u1, v2, transform);
        addFace(target, texture, new Vec3[]{p1, p0, p3, p2}, u1, v1, u2, v2, transform);
        addFace(target, texture, new Vec3[]{p5, p1, p2, p6}, u2, v1, u4, v2, transform);
        addFace(target, texture, new Vec3[]{p4, p5, p6, p7}, u4, v1, u5, v2, transform);
    }

    private static void addFace(List<Quad> target, BufferedImage atlas, Vec3[] points,
                                double u1, double v1, double u2, double v2, UnaryOperator<Vec3> transform) {
        double minU = Math.min(u1, u2), maxU = Math.max(u1, u2);
        double minV = Math.min(v1, v2), maxV = Math.max(v1, v2);
        if (maxU - minU < 1e-9 || maxV - minV < 1e-9) return;
        BufferedImage texture = crop(atlas, minU, minV, maxU, maxV, 64, 32);
        double firstU = (u2 - minU) * 16 / (maxU - minU);
        double secondU = (u1 - minU) * 16 / (maxU - minU);
        double firstV = (v1 - minV) * 16 / (maxV - minV);
        double secondV = (v2 - minV) * 16 / (maxV - minV);
        double[] us = {firstU, secondU, secondU, firstU};
        double[] vs = {firstV, firstV, secondV, secondV};
        Vertex[] vertices = new Vertex[4];
        for (int index = 0; index < vertices.length; index++) {
            vertices[index] = new Vertex(transform.apply(points[index]), us[index], vs[index]);
        }
        target.add(new Quad(vertices, texture, null, -1));
    }

    private static BufferedImage crop(BufferedImage source, double x1, double y1, double x2, double y2,
                                      double logicalWidth, double logicalHeight) {
        int sourceX1 = clamp((int) Math.round(x1 / logicalWidth * source.getWidth()), 0, source.getWidth() - 1);
        int sourceY1 = clamp((int) Math.round(y1 / logicalHeight * source.getHeight()), 0, source.getHeight() - 1);
        int sourceX2 = clamp((int) Math.round(x2 / logicalWidth * source.getWidth()), sourceX1 + 1, source.getWidth());
        int sourceY2 = clamp((int) Math.round(y2 / logicalHeight * source.getHeight()), sourceY1 + 1, source.getHeight());
        BufferedImage result = new BufferedImage(sourceX2 - sourceX1, sourceY2 - sourceY1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(source, 0, 0, result.getWidth(), result.getHeight(), sourceX1, sourceY1, sourceX2, sourceY2, null);
        graphics.dispose();
        return result;
    }

    private static Vec3 rotateX(Vec3 point, double angle) {
        double sin = Math.sin(angle), cos = Math.cos(angle);
        return new Vec3(point.x(), point.y() * cos - point.z() * sin, point.y() * sin + point.z() * cos);
    }

    private static Vec3 rotateY(Vec3 point, double angle) {
        double sin = Math.sin(angle), cos = Math.cos(angle);
        return new Vec3(point.x() * cos + point.z() * sin, point.y(), -point.x() * sin + point.z() * cos);
    }

    private static Vec3 rotateZ(Vec3 point, double angle) {
        double sin = Math.sin(angle), cos = Math.cos(angle);
        return new Vec3(point.x() * cos - point.y() * sin, point.x() * sin + point.y() * cos, point.z());
    }

    private static Vec3 multiply(Vec3 point, double value) {
        return new Vec3(point.x() * value, point.y() * value, point.z() * value);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private record Identifier(String namespace, String path) {
        static Identifier parse(String value) {
            String normalized = value == null ? "minecraft:air" : value;
            if (normalized.startsWith("/")) normalized = normalized.substring(1);
            int sep = normalized.indexOf(':');
            return sep < 0 ? new Identifier("minecraft", normalized)
                    : new Identifier(normalized.substring(0, sep), normalized.substring(sep + 1));
        }
    }
}
