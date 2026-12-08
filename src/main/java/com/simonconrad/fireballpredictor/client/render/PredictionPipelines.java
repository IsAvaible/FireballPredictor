package com.simonconrad.fireballpredictor.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;

/**
 * Custom {@link RenderPipeline} used by the prediction overlay (dome + trail).
 *
 * <p>Built with the following properties:
 * <ul>
 *   <li><b>Format & Program</b>: {@code POSITION_COLOR} quad format, using standard vanilla {@code core/position_color}.</li>
 *   <li><b>Blending</b>: {@code BlendFunction.TRANSLUCENT} for standard alpha blending (or OIT stage snippets when OIT is active).</li>
 *   <li><b>Depth Testing & Writing</b>: Reversed-Z {@code GREATER_THAN_OR_EQUAL} depth testing with {@code depthWrite = false}.
 *       Leaving {@code depthWrite = false} ensures depth buffer writes do not hide block breaking crack overlays ({@code CRUMBLING}).</li>
 *   <li><b>Culling</b>: Disables culling ({@code withCull(false)}) so both sides of the hemisphere dome and billboarded ribbon render.</li>
 * </ul>
 *
 * <p>Registered with Iris via {@code IrisCompat}.
 */
public final class PredictionPipelines {

    public static final Identifier PREDICTION_PIPELINE_ID =
        Identifier.fromNamespaceAndPath("fireballpredictor", "pipeline/prediction");

    public static final RenderPipeline PREDICTION = buildPipeline(null);

    private static final Map<OitStage, RenderPipeline> OIT_PIPELINES = new EnumMap<>(OitStage.class);

    static {
        for (OitStage stage : OitStage.values()) {
            OIT_PIPELINES.put(stage, buildPipeline(stage));
        }
    }

    public static RenderPipeline forStage(@Nullable OitStage oitStage) {
        return oitStage == null ? PREDICTION : OIT_PIPELINES.get(oitStage);
    }

    private static RenderPipeline buildPipeline(@Nullable OitStage oitStage) {
        RenderPipeline.Builder builder = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
            .withBindGroupLayout(BindGroupLayouts.PROJECTION)
            .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
            .withVertexShader("core/position_color")
            .withFragmentShader("core/position_color")
            .withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR)
            .withPrimitiveTopology(PrimitiveTopology.QUADS)
            // Draw both faces: the hemisphere is open at the bottom and the ribbon is a flat billboard.
            .withCull(false);

        if (oitStage == null) {
            builder.withLocation(PREDICTION_PIPELINE_ID)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, false));
        } else {
            builder.withLocation(Identifier.fromNamespaceAndPath(
                "fireballpredictor",
                "pipeline/prediction_" + oitStage.name().toLowerCase()
            ));
            switch (oitStage) {
                case DEPTH_BOUNDS -> builder.withSnippet(RenderPipelines.OIT_DEPTH_BOUNDS_SNIPPET);
                case TRANSMITTANCE -> builder.withSnippet(RenderPipelines.OIT_TRANSMITTANCE_SNIPPET);
                case ACCUMULATE -> builder.withSnippet(RenderPipelines.OIT_ACCUMULATE_SNIPPET);
            }
        }
        return builder.build();
    }

    private PredictionPipelines() {
    }
}
