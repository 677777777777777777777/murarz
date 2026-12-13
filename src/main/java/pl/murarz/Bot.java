package pl.murarz;

import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.block.*;
import net.minecraft.block.enums.BedPart;
import net.minecraft.block.enums.DoubleBlockHalf;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.*;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.state.property.Properties;
import net.minecraft.state.property.Property;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.*;
import net.minecraft.world.RaycastContext;

import java.util.*;
import java.util.function.Predicate;

public class Bot {
    private enum State { IDLE, PICK, WALK, AIM, WAIT, FIND_CHEST, OPEN, LOOT }

    private static final List<Property<?>> CHECKED = List.of(Properties.FACING, Properties.HORIZONTAL_FACING,
            Properties.AXIS, Properties.BLOCK_HALF, Properties.SLAB_TYPE);
    private static final double[][] POINTS = {{0, 0}, {.3, 0}, {-.3, 0}, {0, .3}, {0, -.3}};

    private State state = State.IDLE, afterWalk;
    private MinecraftClient mc;
    private ClientPlayerEntity p;
    private Schematic schem;
    private BlockPos origin, target, chest;
    private BlockState want;
    private List<BlockPos> path = new ArrayList<>();
    private int wait, stuck, step, openTries, rounds, ticks;
    private final Map<BlockPos, Integer> fails = new HashMap<>();
    private final Set<BlockPos> deferred = new HashSet<>();
    private final Set<Item> missing = new HashSet<>();
    private final List<Map.Entry<BlockPos, BlockState>> ghosts = new ArrayList<>();
    private Item refillItem;
    public int placed, total, layer, layers;

    // płynna kamera: cel ustawiany w ticku, ruch liczony co klatkę
    private boolean aiming;
    private float tYaw, tPitch, vYaw, vPitch;
    private long lastFrame;

    public boolean running() { return state != State.IDLE; }

    /** Wczytuje schematic (dla hologramu i budowy). */
    public boolean load() {
        mc = MinecraftClient.getInstance();
        Murarz.Config c = Murarz.cfg;
        ghosts.clear();
        try { schem = Schematic.load(c.schematic); }
        catch (Exception e) { schem = null; msg("Nie mogę wczytać schematica: " + e.getMessage()); return false; }
        origin = c.hasOrigin ? new BlockPos(c.ox, c.oy, c.oz) : null;
        return true;
    }

    public void start() {
        if (!load() || mc.player == null) return;
        if (origin == null) { msg("Najpierw kliknij „Początek = tu”"); return; }
        chest = Murarz.parse(Murarz.cfg.chestPos);
        fails.clear();
        deferred.clear();
        missing.clear();
        rounds = 0;
        layers = schem.sy;
        vYaw = vPitch = 0;
        state = State.PICK;
        msg("Start budowy");
    }

    public void stop(String why) {
        if (!running()) return;
        state = State.IDLE;
        aiming = false;
        release();
        msg(why);
    }

    private void msg(String s) {
        if (mc != null && mc.player != null) mc.player.sendMessage(Text.literal("§b[Murarz]§r " + s), false);
    }

    private void release() {
        for (var k : List.of(mc.options.forwardKey, mc.options.backKey, mc.options.leftKey,
                mc.options.rightKey, mc.options.jumpKey, mc.options.sneakKey)) k.setPressed(false);
    }

    public void tick(MinecraftClient client) {
        mc = client;
        p = mc.player;
        if (p == null || mc.world == null) { state = State.IDLE; ghosts.clear(); return; }
        if (ticks++ % 10 == 0) updateGhosts();
        if (!running()) return;
        if (p.hurtTime > 0) { stop("Dostałeś obrażenia, zatrzymuję"); return; }
        if (mc.currentScreen != null && state != State.LOOT && state != State.OPEN) { release(); return; }
        if (wait > 0) { wait--; return; }

        switch (state) {
            case PICK -> pick();
            case WALK -> walk();
            case AIM -> aim();
            case WAIT -> {
                if (done(target, want)) {
                    fails.remove(target);
                    deferred.clear(); // nowy blok = nowe podparcie
                    rounds = 0;
                } else fails.merge(target, 1, Integer::sum);
                state = State.PICK;
            }
            case FIND_CHEST -> findChest();
            case OPEN -> open();
            case LOOT -> loot();
            default -> { }
        }
    }

    private boolean done(BlockPos pos, BlockState w) {
        BlockState have = mc.world.getBlockState(pos);
        return have.getBlock() == w.getBlock() && sameProps(have, w);
    }

    private static boolean sameProps(BlockState have, BlockState w) {
        for (Property<?> prop : CHECKED)
            if (w.contains(prop) && (!have.contains(prop) || !have.get(prop).equals(w.get(prop)))) return false;
        return true;
    }

    public static boolean wanted(BlockState s) {
        if (s.getBlock().asItem() == Items.AIR) return false;
        if (s.contains(Properties.DOUBLE_BLOCK_HALF)
                && s.get(Properties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER) return false;
        if (s.contains(Properties.BED_PART) && s.get(Properties.BED_PART) == BedPart.HEAD) return false;
        return !Murarz.cfg.disabled.contains(Registries.BLOCK.getId(s.getBlock()).toString());
    }

    private boolean supported(BlockPos pos, BlockState w) {
        BlockState here = mc.world.getBlockState(pos);
        if (here.getBlock() == w.getBlock() && w.contains(Properties.SLAB_TYPE)
                && w.get(Properties.SLAB_TYPE) == SlabType.DOUBLE) return true;
        if (!here.isReplaceable() || !w.canPlaceAt(mc.world, pos)) return false;
        for (Direction d : Direction.values())
            if (!mc.world.getBlockState(pos.offset(d)).isReplaceable()) return true;
        return false;
    }

    private void pick() {
        release();
        aiming = false;
        List<Map.Entry<BlockPos, BlockState>> todo = new ArrayList<>();
        int lowest = Integer.MAX_VALUE;
        placed = 0;
        total = 0;
        for (var e : schem.blocks.entrySet()) {
            BlockState w = e.getValue();
            if (!wanted(w)) continue;
            total++;
            BlockPos pos = origin.add(e.getKey());
            if (done(pos, w)) { placed++; continue; }
            if (pos.getY() > lowest || deferred.contains(pos) || fails.getOrDefault(pos, 0) >= 4
                    || missing.contains(w.getBlock().asItem()) || !supported(pos, w)) continue;
            lowest = pos.getY(); // mapa posortowana po Y
            todo.add(Map.entry(pos, w));
        }
        if (todo.isEmpty()) {
            if (!deferred.isEmpty() && rounds++ < 2) { deferred.clear(); return; }
            stop("Koniec. Postawione " + placed + "/" + total);
            return;
        }
        layer = lowest - origin.getY() + 1;
        todo.sort(Comparator.<Map.Entry<BlockPos, BlockState>>comparingInt(
                        e -> count(e.getValue().getBlock().asItem()) > 0 ? 0 : 1)
                .thenComparingDouble(e -> e.getKey().getSquaredDistance(p.getPos())));

        Item item = todo.get(0).getValue().getBlock().asItem();
        if (count(item) == 0) {
            if (chest == null) { missing.add(item); msg("Brakuje: " + item.getName().getString()); return; }
            refillItem = item;
            state = State.FIND_CHEST;
            return;
        }
        if (!hold(item)) return;

        List<Map.Entry<BlockPos, BlockState>> near = todo.stream()
                .filter(e -> e.getValue().getBlock().asItem() == item).limit(16).toList();
        if (choose(near, p.getEyePos()) != null) { state = State.AIM; stuck = 0; return; }
        if (goTo(f -> choose(near, Vec3d.ofBottomCenter(f).add(0, 1.62, 0)) != null, State.AIM)) return;
        near.forEach(e -> deferred.add(e.getKey()));
    }

    /** Ustawia target na pierwszy blok, który da się postawić z tego miejsca. */
    private BlockHitResult choose(List<Map.Entry<BlockPos, BlockState>> list, Vec3d eye) {
        for (var e : list) {
            target = e.getKey();
            want = e.getValue();
            BlockHitResult hit = findHit(eye);
            if (hit != null) return hit;
        }
        return null;
    }

    private int count(Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    private boolean hold(Item item) {
        var inv = p.getInventory();
        for (int i = 0; i < 9; i++)
            if (inv.getStack(i).isOf(item)) { inv.selectedSlot = i; return true; }
        for (int i = 9; i < 36; i++)
            if (inv.getStack(i).isOf(item)) {
                mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, i, inv.selectedSlot,
                        SlotActionType.SWAP, p);
                wait = 5;
                return false;
            }
        return false;
    }

    private boolean interactive(BlockPos pos) {
        Block b = mc.world.getBlockState(pos).getBlock();
        return mc.world.getBlockEntity(pos) != null || b instanceof CraftingTableBlock || b instanceof DoorBlock
                || b instanceof TrapdoorBlock || b instanceof FenceGateBlock || b instanceof ButtonBlock
                || b instanceof LeverBlock || b instanceof AnvilBlock;
    }

    private BlockHitResult findHit(Vec3d eye) {
        BlockPos pos = target;
        if (eye.squaredDistanceTo(Vec3d.ofCenter(pos)) > 30) return null;
        Box body = new Box(eye.x - 0.3, eye.y - 1.62, eye.z - 0.3, eye.x + 0.3, eye.y + 0.18, eye.z + 0.3);
        if (!want.getCollisionShape(mc.world, pos).isEmpty() && body.intersects(new Box(pos))) return null;

        BlockState here = mc.world.getBlockState(pos);
        if (here.getBlock() == want.getBlock() && here.contains(Properties.SLAB_TYPE)) {
            Direction face = here.get(Properties.SLAB_TYPE) == SlabType.BOTTOM ? Direction.UP : Direction.DOWN;
            Vec3d at = Vec3d.ofCenter(pos);
            return visible(eye, at, pos, face) ? new BlockHitResult(at, face, pos, false) : null;
        }
        for (Direction d : Direction.values()) {
            BlockPos nb = pos.offset(d);
            if (mc.world.getBlockState(nb).isReplaceable()) continue;
            Direction face = d.getOpposite();
            for (double[] o : POINTS) {
                Vec3d c = Vec3d.ofCenter(nb).add(face.getOffsetX() * .5, face.getOffsetY() * .5,
                        face.getOffsetZ() * .5);
                Vec3d at = switch (face.getAxis()) {
                    case X -> c.add(0, o[0], o[1]);
                    case Y -> c.add(o[0], 0, o[1]);
                    case Z -> c.add(o[0], o[1], 0);
                };
                if (!visible(eye, at, nb, face)) continue;
                BlockHitResult hit = new BlockHitResult(at, face, nb, false);
                if (orientationOk(eye, hit)) return hit;
            }
        }
        return null;
    }

    private boolean visible(Vec3d eye, Vec3d at, BlockPos block, Direction face) {
        if (eye.distanceTo(at) > 4.4) return false;
        Vec3d end = at.add(at.subtract(eye).normalize().multiply(0.05));
        BlockHitResult r = mc.world.raycast(new RaycastContext(eye, end,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        return r.getType() == HitResult.Type.BLOCK && r.getBlockPos().equals(block) && r.getSide() == face;
    }

    private boolean orientationOk(Vec3d eye, BlockHitResult hit) {
        float yaw = p.getYaw(), pitch = p.getPitch();
        float[] a = angles(eye, hit.getPos());
        p.setYaw(a[0]);
        p.setPitch(a[1]);
        var ctx = new ItemPlacementContext(p, Hand.MAIN_HAND, new ItemStack(want.getBlock().asItem()), hit);
        BlockState result = want.getBlock().getPlacementState(ctx);
        p.setYaw(yaw);
        p.setPitch(pitch);
        if (result == null || !ctx.getBlockPos().equals(target)) return false;
        if (want.contains(Properties.SLAB_TYPE) && want.get(Properties.SLAB_TYPE) == SlabType.DOUBLE) return true;
        return sameProps(result, want);
    }

    private static float[] angles(Vec3d from, Vec3d to) {
        Vec3d d = to.subtract(from);
        float yaw = (float) Math.toDegrees(Math.atan2(d.z, d.x)) - 90;
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        return new float[]{yaw, pitch};
    }

    private boolean look(float yaw, float pitch) {
        tYaw = yaw;
        tPitch = pitch;
        aiming = true;
        return Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) < 1.5f && Math.abs(pitch - p.getPitch()) < 1.5f;
    }

    /** Wywoływane co klatkę: tłumiona sprężyna, działa jak ruch myszką. */
    public void frame() {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, (now - lastFrame) / 1e9f);
        lastFrame = now;
        if (!running() || !aiming || p == null || mc.currentScreen != null) return;
        int m = MathHelper.clamp(Murarz.cfg.camMode, 0, 2);
        float time = new float[]{0.22f, 0.15f, 0.10f}[m], max = new float[]{140, 240, 380}[m];
        float omega = 2 / time, x = omega * dt, exp = 1 / (1 + x + 0.48f * x * x + 0.235f * x * x * x);

        float cy = MathHelper.clamp(-MathHelper.wrapDegrees(tYaw - p.getYaw()), -max * time, max * time);
        float temp = (vYaw + omega * cy) * dt;
        vYaw = (vYaw - omega * temp) * exp;
        float dYaw = -cy + (cy + temp) * exp;

        float cp = MathHelper.clamp(p.getPitch() - tPitch, -max * time, max * time);
        temp = (vPitch + omega * cp) * dt;
        vPitch = (vPitch - omega * temp) * exp;
        float dPitch = -cp + (cp + temp) * exp;

        p.changeLookDirection(dYaw / 0.15, dPitch / 0.15);
    }

    private void aim() {
        release();
        BlockHitResult hit = findHit(p.getEyePos());
        if (hit == null) {
            if (++stuck > 10) { fails.merge(target, 1, Integer::sum); deferred.add(target); state = State.PICK; }
            return;
        }
        boolean sneak = interactive(hit.getBlockPos());
        mc.options.sneakKey.setPressed(sneak);
        float[] a = angles(p.getEyePos(), hit.getPos());
        if (!look(a[0], a[1]) || (sneak && !p.isSneaking())) return;
        if (!p.getMainHandStack().isOf(want.getBlock().asItem())) { state = State.PICK; return; }
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
        p.swingHand(Hand.MAIN_HAND);
        wait = Math.max(3, Murarz.cfg.delay);
        state = State.WAIT;
    }

    // ---------- chodzenie ----------

    private boolean free(BlockPos b) {
        return mc.world.getBlockState(b).getCollisionShape(mc.world, b).isEmpty()
                && !mc.world.getFluidState(b).isIn(FluidTags.LAVA);
    }

    private boolean standable(BlockPos f) {
        return free(f) && free(f.up()) && !free(f.down())
                && !mc.world.getFluidState(f.down()).isIn(FluidTags.LAVA);
    }

    private boolean goTo(Predicate<BlockPos> goal, State then) {
        BlockPos start = BlockPos.ofFloored(p.getX(), p.getY() + 0.6, p.getZ());
        Map<BlockPos, BlockPos> prev = new HashMap<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        prev.put(start, start);
        queue.add(start);
        while (!queue.isEmpty() && prev.size() < 30000) {
            BlockPos cur = queue.poll();
            if (goal.test(cur)) {
                path = new ArrayList<>();
                for (BlockPos b = cur; !b.equals(start); b = prev.get(b)) path.add(b);
                if (path.isEmpty()) path.add(start);
                Collections.reverse(path);
                step = 0;
                stuck = 0;
                afterWalk = then;
                state = State.WALK;
                return true;
            }
            for (Direction d : Direction.Type.HORIZONTAL) {
                BlockPos side = cur.offset(d);
                for (int dy = 1; dy >= -3; dy--) {
                    BlockPos n = side.up(dy);
                    if (prev.containsKey(n) || !standable(n)) continue;
                    if (dy == 1 && !free(cur.up(2))) continue;
                    if (dy < 0 && !(free(side) && free(side.up()))) continue;
                    prev.put(n, cur);
                    queue.add(n);
                    break;
                }
            }
        }
        return false;
    }

    /** Klawisze liczone względem kamery, więc idzie dokładnie nawet gdy jeszcze się obraca. */
    private void walk() {
        if (step >= path.size()) { release(); state = afterWalk; stuck = 0; return; }
        BlockPos n = path.get(step);
        double dx = n.getX() + 0.5 - p.getX(), dz = n.getZ() + 0.5 - p.getZ();
        double dist = Math.hypot(dx, dz);
        boolean last = step == path.size() - 1;
        if (dist < (last ? 0.2 : 0.45) && Math.abs(n.getY() - p.getY()) < 1) { step++; stuck = 0; return; }
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
        if (dist > 0.6) look(yaw, 20);
        float rel = MathHelper.wrapDegrees(yaw - p.getYaw());
        mc.options.forwardKey.setPressed(Math.abs(rel) < 67);
        mc.options.backKey.setPressed(Math.abs(rel) > 113);
        mc.options.rightKey.setPressed(rel > 22 && rel < 158);
        mc.options.leftKey.setPressed(rel < -22 && rel > -158);
        mc.options.sneakKey.setPressed(last && dist < 0.7);
        mc.options.jumpKey.setPressed(n.getY() > p.getY() + 0.6 && dist < 1.3 && p.isOnGround());
        if (++stuck > 80) {
            release();
            if (target != null) { fails.merge(target, 1, Integer::sum); deferred.add(target); }
            state = State.PICK;
        }
    }

    // ---------- skrzynka ----------

    private BlockHitResult chestRay(Vec3d eye) {
        return mc.world.raycast(new RaycastContext(eye, Vec3d.ofCenter(chest),
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
    }

    private boolean seesChest(Vec3d eye) {
        if (eye.distanceTo(Vec3d.ofCenter(chest)) > 4.2) return false;
        BlockHitResult r = chestRay(eye);
        return r.getType() == HitResult.Type.BLOCK && r.getBlockPos().equals(chest);
    }

    private void findChest() {
        openTries = 0;
        if (mc.world.isChunkLoaded(chest.getX() >> 4, chest.getZ() >> 4) && mc.world.getBlockEntity(chest) == null) {
            stop("Pod " + chest.toShortString() + " nie ma skrzynki");
        } else if (seesChest(p.getEyePos())) {
            state = State.OPEN;
        } else if (!goTo(f -> seesChest(Vec3d.ofBottomCenter(f).add(0, 1.62, 0)), State.OPEN)) {
            stop("Nie umiem dojść do skrzynki " + chest.toShortString());
        }
    }

    private void open() {
        release(); // bez kucania, inaczej stawia blok zamiast otwierać
        if (p.currentScreenHandler != p.playerScreenHandler) { state = State.LOOT; wait = 10; return; }
        float[] a = angles(p.getEyePos(), Vec3d.ofCenter(chest));
        if (!look(a[0], a[1]) || p.isSneaking()) return;
        if (!seesChest(p.getEyePos())) { state = State.FIND_CHEST; return; }
        if (++openTries > 4) { stop("Skrzynka się nie otwiera (zablokowana albo brak dostępu?)"); return; }
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, chestRay(p.getEyePos()));
        p.swingHand(Hand.MAIN_HAND);
        wait = 20;
    }

    private void loot() {
        ScreenHandler h = p.currentScreenHandler;
        if (h == p.playerScreenHandler) { state = State.PICK; return; }
        Map<Item, Integer> need = new HashMap<>();
        for (var e : schem.blocks.entrySet())
            if (wanted(e.getValue()) && !done(origin.add(e.getKey()), e.getValue()))
                need.merge(e.getValue().getBlock().asItem(), 1, Integer::sum);

        for (int i = 0; i < h.slots.size() - 36; i++) {
            ItemStack s = h.getSlot(i).getStack();
            if (p.getInventory().getEmptySlot() >= 0 && !s.isEmpty()
                    && need.getOrDefault(s.getItem(), 0) > count(s.getItem())) {
                mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, p);
                wait = 4;
                return;
            }
        }
        p.closeHandledScreen();
        if (count(refillItem) == 0) {
            missing.add(refillItem);
            msg("W skrzynce nie ma (albo brak miejsca): " + refillItem.getName().getString());
        }
        wait = 8;
        state = State.PICK;
    }

    // ---------- hologram w świecie ----------

    private void updateGhosts() {
        ghosts.clear();
        if (!Murarz.cfg.holo || schem == null || origin == null) return;
        int lowest = Integer.MAX_VALUE;
        for (var e : schem.blocks.entrySet()) {
            BlockPos pos = origin.add(e.getKey());
            if (!wanted(e.getValue()) || done(pos, e.getValue()) || pos.getSquaredDistance(p.getPos()) > 1600) continue;
            lowest = Math.min(lowest, pos.getY());
            if (pos.getY() > lowest + 2 || ghosts.size() >= 700) break; // 3 najbliższe warstwy
            ghosts.add(Map.entry(pos, e.getValue()));
        }
    }

    public void renderGhosts(WorldRenderContext ctx) {
        MatrixStack m = ctx.matrixStack();
        if (m == null || ctx.consumers() == null || ghosts.isEmpty()) return;
        Vec3d cam = ctx.camera().getPos();
        for (var g : ghosts) {
            BlockPos pos = g.getKey();
            float s = running() && pos.equals(target) ? 0.85f : 0.4f; // następny blok jest większy
            m.push();
            m.translate(pos.getX() - cam.x + (1 - s) / 2, pos.getY() - cam.y + (1 - s) / 2,
                    pos.getZ() - cam.z + (1 - s) / 2);
            m.scale(s, s, s);
            MinecraftClient.getInstance().getBlockRenderManager()
                    .renderBlockAsEntity(g.getValue(), m, ctx.consumers(), 0xF000F0, OverlayTexture.DEFAULT_UV);
            m.pop();
        }
    }
}
