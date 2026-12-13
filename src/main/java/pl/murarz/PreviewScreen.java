package pl.murarz;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;

import java.util.*;

public class PreviewScreen extends Screen {
    private final Screen parent;
    private final Schematic schem;
    private final Map<Block, Integer> materials = new LinkedHashMap<>();
    private final List<Map.Entry<BlockPos, BlockState>> visible = new ArrayList<>();
    private float yaw = 45, pitch = 30, zoom = 1;
    private int maxLayer, scroll;

    public PreviewScreen(Screen parent, Schematic schem) {
        super(Text.literal("Podgląd"));
        this.parent = parent;
        this.schem = schem;
        maxLayer = schem.sy;
        for (BlockState s : schem.blocks.values()) materials.merge(s.getBlock(), 1, Integer::sum);
        rebuild();
    }

    private static String id(Block b) { return Registries.BLOCK.getId(b).toString(); }

    private boolean shown(BlockPos p) {
        BlockState s = schem.blocks.get(p);
        return s != null && p.getY() < maxLayer && !Murarz.cfg.disabled.contains(id(s.getBlock()));
    }

    /** Rysujemy tylko bloki widoczne z zewnątrz. */
    private void rebuild() {
        visible.clear();
        for (var e : schem.blocks.entrySet()) {
            if (!shown(e.getKey())) continue;
            for (Direction d : Direction.values()) {
                BlockPos n = e.getKey().offset(d);
                if (!shown(n) || !schem.blocks.get(n).isOpaqueFullCube()) {
                    visible.add(e);
                    break;
                }
            }
        }
    }

    @Override
    protected void init() {
        addDrawableChild(new Glass.Button(12, height - 28, 60, 18, () -> "Wróć", this::close));
        addDrawableChild(new Glass.Button(78, height - 28, 24, 18, () -> "-", () -> layer(-1)));
        addDrawableChild(new Glass.Button(106, height - 28, 24, 18, () -> "+", () -> layer(1)));
    }

    private void layer(int d) {
        maxLayer = Math.max(1, Math.min(schem.sy, maxLayer + d));
        rebuild();
    }

    private int rows() { return (height - 50) / 20; }

    @Override
    public void renderBackground(DrawContext ctx, int mx, int my, float delta) {
        super.renderBackground(ctx, mx, my, delta);
        Glass.panel(ctx, 8, 8, width - 188, height - 44);
        Glass.panel(ctx, width - 172, 8, 164, height - 16);
    }

    @Override
    public void render(DrawContext ctx, int mx, int my, float delta) {
        super.render(ctx, mx, my, delta);
        int areaW = width - 188, areaH = height - 44;
        float diag = (float) Math.sqrt(schem.sx * schem.sx + schem.sy * schem.sy + schem.sz * schem.sz);
        float scale = Math.min(areaW, areaH) * 0.85f / diag * zoom;

        ctx.enableScissor(8, 8, 8 + areaW, 8 + areaH);
        MatrixStack m = ctx.getMatrices();
        m.push();
        m.translate(8 + areaW / 2f, 8 + areaH / 2f, 500);
        m.scale(scale, -scale, scale);
        m.multiply(RotationAxis.POSITIVE_X.rotationDegrees(pitch));
        m.multiply(RotationAxis.POSITIVE_Y.rotationDegrees(yaw));
        m.translate(-schem.sx / 2f, -schem.sy / 2f, -schem.sz / 2f);
        int stride = Math.max(1, visible.size() / 6000 + (visible.size() > 6000 ? 1 : 0));
        ctx.draw(consumers -> {
            for (int i = 0; i < visible.size(); i += stride) {
                BlockPos p = visible.get(i).getKey();
                m.push();
                m.translate(p.getX(), p.getY(), p.getZ());
                client.getBlockRenderManager().renderBlockAsEntity(visible.get(i).getValue(), m, consumers,
                        0xF000F0, OverlayTexture.DEFAULT_UV);
                m.pop();
            }
        });
        m.pop();
        ctx.disableScissor();

        ctx.drawTextWithShadow(textRenderer, "Warstwy: " + maxLayer + "/" + schem.sy, 140, height - 23, 0xFFFFFFFF);
        ctx.drawTextWithShadow(textRenderer, "Materiały (klik = wł/wył)", width - 164, 18, 0xFFFFFFFF);
        int i = 0, y = 34;
        for (var e : materials.entrySet()) {
            if (i++ < scroll) continue;
            if (i > scroll + rows()) break;
            boolean off = Murarz.cfg.disabled.contains(id(e.getKey()));
            Glass.round(ctx, width - 166, y, 152, 18, 6, off ? 0x50802020 : 0x30FFFFFF);
            ctx.drawItem(new ItemStack(e.getKey().asItem()), width - 163, y + 1);
            String name = textRenderer.trimToWidth(e.getKey().getName().getString(), 92);
            ctx.drawTextWithShadow(textRenderer, name, width - 143, y + 5, off ? 0xFF999999 : 0xFFFFFFFF);
            String n = "" + e.getValue();
            ctx.drawTextWithShadow(textRenderer, n, width - 18 - textRenderer.getWidth(n), y + 5, 0xFF9FD4FF);
            y += 20;
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (mx >= width - 166 && mx <= width - 14 && my >= 34) {
            int index = scroll + (int) ((my - 34) / 20);
            if (index < materials.size() && (my - 34) / 20 < rows()) {
                String id = id(new ArrayList<>(materials.keySet()).get(index));
                if (!Murarz.cfg.disabled.remove(id)) Murarz.cfg.disabled.add(id);
                Murarz.save();
                rebuild();
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (mx < width - 180) {
            yaw += (float) dx;
            pitch = Math.max(-90, Math.min(90, pitch + (float) dy));
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (mx > width - 172)
            scroll = Math.max(0, Math.min(Math.max(0, materials.size() - rows()), scroll - (int) Math.signum(v)));
        else zoom = Math.max(0.3f, Math.min(5, zoom * (v > 0 ? 1.15f : 0.87f)));
        return true;
    }

    @Override public void close() { client.setScreen(parent); }
    @Override public boolean shouldPause() { return false; }
}
