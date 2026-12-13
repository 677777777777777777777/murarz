package pl.murarz;

import net.minecraft.block.BlockState;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemPlacementContext;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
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
    private enum State { IDLE, PICK, WALK, AIM, WAIT, TO_CHEST, FIND_CHEST, OPEN, LOOT, BACK }

    private static final List<Property<?>> CHECKED = List.of(Properties.FACING, Properties.HORIZONTAL_FACING,
            Properties.AXIS, Properties.BLOCK_HALF, Properties.SLAB_TYPE);

    private State state = State.IDLE, afterWalk;
    private MinecraftClient mc;
    private ClientPlayerEntity p;
    private Schematic schem;
    private BlockPos origin, target, chest;
    private BlockState want;
    private List<BlockPos> path = new ArrayList<>();
    private int wait, stuck, step, openTries;
    private final Map<BlockPos, Integer> fails = new HashMap<>();
    private final Set<Item> missing = new HashSet<>();
    private Item refillItem;
    public int placed, total, layer, layers;

    public boolean running() { return state != State.IDLE; }

    public void start() {
        mc = MinecraftClient.getInstance();
        Murarz.Config c = Murarz.cfg;
        if (mc.player == null) return;
        try { schem = Schematic.load(c.schematic); }
        catch (Exception e) { msg("Nie mogę wczytać schematica: " + e.getMessage()); return; }
        if (!c.hasOrigin) { msg("Najpierw ustaw początek budowy w GUI"); return; }
        origin = new BlockPos(c.ox, c.oy, c.oz);
        chest = null;
        String[] xyz = c.chestPos.trim().split("[ ,;]+");
        if (xyz.length == 3) {
            try { chest = new BlockPos(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])); }
            catch (NumberFormatException e) { msg("Złe koordy skrzynki (format: x y z)"); return; }
        }
        fails.clear();
        missing.clear();
        layers = schem.sy;
        state = State.PICK;
        msg("Start budowy");
    }

    public void stop(String why) {
        if (!running()) return;
        state = State.IDLE;
        release();
        msg(why);
    }

    private void msg(String s) {
        if (mc != null && mc.player != null) mc.player.sendMessage(Text.literal("§b[Murarz]§r " + s), false);
    }

    private void release() {
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
    }

    public void tick(MinecraftClient client) {
        if (!running()) return;
        mc = client;
        p = mc.player;
        if (p == null || mc.world == null) { state = State.IDLE; return; }
        if (p.hurtTime > 0) { stop("Dostałeś obrażenia, zatrzymuję"); return; }
        if (mc.currentScreen != null && state != State.LOOT && state != State.OPEN) { release(); return; }
        if (wait > 0) { wait--; return; }

        switch (state) {
            case PICK -> pick();
            case WALK -> walk();
            case AIM -> aim();
            case WAIT -> {
                if (done(target, want)) fails.remove(target);
                else fails.merge(target, 1, Integer::sum);
                state = State.PICK;
            }
            case TO_CHEST -> {
                release();
                command(Murarz.cfg.chestCommand);
                state = State.FIND_CHEST;
            }
            case FIND_CHEST -> {
                if (!goTo(f -> seesChest(Vec3d.ofBottomCenter(f).add(0, 1.62, 0)), State.OPEN))
                    stop("Nie umiem dojść do skrzynki " + chest.toShortString());
                openTries = 0;
            }
            case OPEN -> open();
            case LOOT -> loot();
            case BACK -> {
                command(Murarz.cfg.returnCommand);
                state = State.PICK;
            }
            default -> { }
        }
    }

    private void command(String cmd) {
        cmd = cmd.trim();
        if (cmd.isEmpty()) return;
        p.networkHandler.sendChatCommand(cmd.startsWith("/") ? cmd.substring(1) : cmd);
        wait = Murarz.cfg.teleportWait;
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

    /** Czy blok ze schematica w ogóle stawiamy (wyłączone, ciecze i górne połówki drzwi pomijamy). */
    public static boolean wanted(BlockState s) {
        if (s.getBlock().asItem() == Items.AIR) return false;
        if (s.contains(Properties.DOUBLE_BLOCK_HALF)
                && s.get(Properties.DOUBLE_BLOCK_HALF) == net.minecraft.block.enums.DoubleBlockHalf.UPPER) return false;
        if (s.contains(Properties.BED_PART) && s.get(Properties.BED_PART) == net.minecraft.block.enums.BedPart.HEAD)
            return false;
        return !Murarz.cfg.disabled.contains(Registries.BLOCK.getId(s.getBlock()).toString());
    }

    private void pick() {
        release();
        List<BlockPos> todo = new ArrayList<>();
        Map<BlockPos, BlockState> states = new HashMap<>();
        int lowest = Integer.MAX_VALUE;
        placed = 0;
        total = 0;
        for (var e : schem.blocks.entrySet()) {
            BlockState w = e.getValue();
            if (!wanted(w)) continue;
            BlockPos pos = origin.add(e.getKey());
            total++;
            if (done(pos, w)) { placed++; continue; }
            BlockState have = mc.world.getBlockState(pos);
            boolean halfSlab = have.getBlock() == w.getBlock() && w.contains(Properties.SLAB_TYPE)
                    && w.get(Properties.SLAB_TYPE) == SlabType.DOUBLE;
            if (!(have.isReplaceable() || halfSlab)) continue; // coś innego tam stoi - nie niszczymy
            if (fails.getOrDefault(pos, 0) >= 3 || missing.contains(w.getBlock().asItem())) continue;
            if (e.getKey().getY() > lowest) continue;
            lowest = e.getKey().getY(); // mapa jest posortowana po Y
            todo.add(pos);
            states.put(pos, w);
        }
        if (todo.isEmpty()) {
            stop("Koniec. Postawione " + placed + "/" + total
                    + (missing.isEmpty() ? "" : ", brakowało: " + missing));
            return;
        }
        layer = lowest + 1;
        todo.sort(Comparator.comparingDouble(b -> b.getSquaredDistance(p.getPos())));

        // wolimy blok, który już mamy w ekwipunku
        todo.sort(Comparator.comparingInt(b -> count(states.get(b).getBlock().asItem()) > 0 ? 0 : 1));
        target = todo.get(0);
        want = states.get(target);
        Item item = want.getBlock().asItem();

        if (count(item) == 0) {
            if (chest == null) { missing.add(item); msg("Brakuje: " + item.getName().getString()); return; }
            refillItem = item;
            state = State.TO_CHEST;
            return;
        }
        if (!hold(item)) return;

        for (BlockPos t : todo.subList(0, Math.min(12, todo.size()))) {
            if (states.get(t).getBlock().asItem() != item) continue;
            target = t;
            want = states.get(t);
            if (findHit(p.getEyePos()) != null) { state = State.AIM; stuck = 0; return; }
            if (goTo(f -> findHit(Vec3d.ofBottomCenter(f).add(0, 1.62, 0)) != null, State.AIM)) return;
            fails.put(t, 3);
            msg("Nie dosięgnę bloku " + t.toShortString());
        }
    }

    private int count(Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    /** Bierze przedmiot do ręki; false = właśnie przekładamy, poczekaj. */
    private boolean hold(Item item) {
        var inv = p.getInventory();
        for (int i = 0; i < 9; i++)
            if (inv.getStack(i).isOf(item)) { inv.selectedSlot = i; return true; }
        for (int i = 9; i < 36; i++)
            if (inv.getStack(i).isOf(item)) {
                mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, i, 8, SlotActionType.SWAP, p);
                wait = 5;
                return false;
            }
        return false;
    }

    private BlockHitResult findHit(Vec3d eye) {
        BlockPos pos = target;
        if (eye.squaredDistanceTo(Vec3d.ofCenter(pos)) > 30) return null;
        Box body = new Box(eye.x - 0.31, eye.y - 1.62, eye.z - 0.31, eye.x + 0.31, eye.y + 0.18, eye.z + 0.31);
        if (!want.getCollisionShape(mc.world, pos).isEmpty() && body.intersects(new Box(pos))) return null;

        BlockState here = mc.world.getBlockState(pos);
        if (here.getBlock() == want.getBlock() && here.contains(Properties.SLAB_TYPE)) { // domknięcie podwójnej płyty
            Direction face = here.get(Properties.SLAB_TYPE) == SlabType.BOTTOM ? Direction.UP : Direction.DOWN;
            Vec3d at = Vec3d.ofCenter(pos);
            return visible(eye, at, pos, face) ? new BlockHitResult(at, face, pos, false) : null;
        }
        for (Direction d : Direction.values()) {
            BlockPos nb = pos.offset(d);
            if (mc.world.getBlockState(nb).isReplaceable()) continue;
            Direction face = d.getOpposite();
            for (double dy : d.getAxis().isHorizontal() ? new double[]{-0.25, 0.25} : new double[]{0}) {
                Vec3d at = Vec3d.ofCenter(nb).add(face.getOffsetX() * 0.5, face.getOffsetY() * 0.5 + dy,
                        face.getOffsetZ() * 0.5);
                if (!visible(eye, at, nb, face)) continue;
                BlockHitResult hit = new BlockHitResult(at, face, nb, false);
                if (orientationOk(eye, hit)) return hit;
            }
        }
        return null;
    }

    private boolean visible(Vec3d eye, Vec3d at, BlockPos block, Direction face) {
        if (eye.distanceTo(at) > 4.3) return false;
        Vec3d end = at.add(at.subtract(eye).normalize().multiply(0.05));
        BlockHitResult r = mc.world.raycast(new RaycastContext(eye, end,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        return r.getType() == HitResult.Type.BLOCK && r.getBlockPos().equals(block) && r.getSide() == face;
    }

    /** Sprawdza, czy schody/kłody itp. obrócą się dobrze przy patrzeniu z tego miejsca. */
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

    /** Płynny obrót kamery: im bliżej celu, tym wolniej. */
    private boolean look(float yaw, float pitch) {
        float dy = MathHelper.wrapDegrees(yaw - p.getYaw()), dp = pitch - p.getPitch();
        float max = Murarz.cfg.camSpeed;
        p.setYaw(p.getYaw() + ease(dy, max));
        p.setPitch(MathHelper.clamp(p.getPitch() + ease(dp, max * 0.7f), -90, 90));
        return Math.abs(dy) < 1.5f && Math.abs(dp) < 1.5f;
    }

    private static float ease(float diff, float max) {
        float s = MathHelper.clamp(diff * 0.35f, -max, max);
        if (Math.abs(s) < 1) s = MathHelper.clamp(diff, -1, 1);
        return s;
    }

    private void aim() {
        release();
        mc.options.sneakKey.setPressed(true);
        BlockHitResult hit = findHit(p.getEyePos());
        if (hit == null) {
            if (++stuck > 10) { fails.merge(target, 1, Integer::sum); state = State.PICK; }
            return;
        }
        float[] a = angles(p.getEyePos(), hit.getPos());
        if (!look(a[0], a[1]) || !p.isSneaking()) return;
        if (!p.getMainHandStack().isOf(want.getBlock().asItem())) { state = State.PICK; return; }
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
        p.swingHand(Hand.MAIN_HAND);
        wait = Math.max(2, Murarz.cfg.delay);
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

    /** BFS po kratkach do pierwszego miejsca spełniającego warunek. */
    private boolean goTo(Predicate<BlockPos> goal, State then) {
        BlockPos start = BlockPos.ofFloored(p.getX(), p.getY() + 0.2, p.getZ());
        Map<BlockPos, BlockPos> prev = new HashMap<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        prev.put(start, start);
        queue.add(start);
        while (!queue.isEmpty() && prev.size() < 5000) {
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

    private void walk() {
        if (step >= path.size()) { release(); state = afterWalk; stuck = 0; return; }
        BlockPos n = path.get(step);
        double dx = n.getX() + 0.5 - p.getX(), dz = n.getZ() + 0.5 - p.getZ();
        double dist = Math.hypot(dx, dz);
        boolean last = step == path.size() - 1;
        if (dist < (last ? 0.25 : 0.4) && Math.abs(n.getY() - p.getY()) < 1) { step++; stuck = 0; return; }
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
        if (dist > 0.3) look(yaw, 15);
        mc.options.forwardKey.setPressed(Math.abs(MathHelper.wrapDegrees(yaw - p.getYaw())) < 20);
        mc.options.sneakKey.setPressed(last && dist < 0.8); // ostrożne dojście
        mc.options.jumpKey.setPressed(n.getY() > p.getY() + 0.6 && dist < 1.3 && p.isOnGround());
        if (++stuck > 80) {
            release();
            if (target != null) fails.merge(target, 1, Integer::sum);
            state = State.PICK;
        }
    }

    // ---------- skrzynka ----------

    private boolean seesChest(Vec3d eye) {
        Vec3d c = Vec3d.ofCenter(chest);
        if (eye.distanceTo(c) > 4.2) return false;
        BlockHitResult r = mc.world.raycast(new RaycastContext(eye, c,
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        return r.getType() == HitResult.Type.BLOCK && r.getBlockPos().equals(chest);
    }

    private void open() {
        release();
        if (p.currentScreenHandler != p.playerScreenHandler) { state = State.LOOT; wait = 8; return; }
        float[] a = angles(p.getEyePos(), Vec3d.ofCenter(chest));
        if (!look(a[0], a[1])) return;
        if (++openTries > 3) { stop("Skrzynka się nie otwiera"); return; }
        BlockHitResult r = mc.world.raycast(new RaycastContext(p.getEyePos(), Vec3d.ofCenter(chest),
                RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, p));
        mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, r);
        wait = 20;
    }

    private void loot() {
        ScreenHandler h = p.currentScreenHandler;
        if (h == p.playerScreenHandler) { state = State.BACK; return; }
        Map<Item, Integer> need = new HashMap<>();
        for (var e : schem.blocks.entrySet())
            if (wanted(e.getValue()) && !done(origin.add(e.getKey()), e.getValue()))
                need.merge(e.getValue().getBlock().asItem(), 1, Integer::sum);

        int chestSize = h.slots.size() - 36;
        if (p.getInventory().getEmptySlot() >= 0) {
            for (int i = 0; i < chestSize; i++) {
                ItemStack s = h.getSlot(i).getStack();
                if (!s.isEmpty() && need.getOrDefault(s.getItem(), 0) > count(s.getItem())) {
                    mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, p);
                    wait = 4;
                    return;
                }
            }
        }
        p.closeHandledScreen();
        if (count(refillItem) == 0) {
            missing.add(refillItem);
            msg("W skrzynce nie ma (albo brak miejsca): " + refillItem.getName().getString());
        }
        wait = 10;
        state = State.BACK;
    }
}
