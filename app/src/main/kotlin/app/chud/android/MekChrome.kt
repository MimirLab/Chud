package app.chud.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.semantics.selected
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.unit.*

internal val LocalMekGrain = staticCompositionLocalOf<Brush?> { null }

/** Scalable geometry only; decorative edges never take part in input or accessibility. */
internal data class MekCutShape(val cut: Dp = 10.dp, val uneven: Boolean = false) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Generic(platePath(size,with(density){cut.toPx()},uneven=uneven))
}

private fun platePath(size: Size, requested: Float, inset: Float = 0f, uneven: Boolean = false): Path {
    val w=size.width;val h=size.height;val c=requested.coerceAtMost((minOf(w,h)-inset*2).coerceAtLeast(0f)/3f)
    val tr=if(uneven)c*.55f else c;val br=if(uneven)c*.82f else c;val bl=if(uneven)c*.35f else c
    return Path().apply {
        moveTo(inset+c,inset);lineTo(w-inset-tr,inset);lineTo(w-inset,inset+tr)
        lineTo(w-inset,h-inset-br);lineTo(w-inset-br,h-inset);lineTo(inset+bl,h-inset)
        lineTo(inset,h-inset-bl);lineTo(inset,inset+c);close()
    }
}

internal enum class MekPlateRole { FRAME, CONTROL, INSET, MARKER }

@Composable
internal fun Modifier.mekPlate(active: Boolean = false, role: MekPlateRole = MekPlateRole.CONTROL, cut: Dp = 10.dp): Modifier {
    val colors=MaterialTheme.colorScheme
    val grain=LocalMekGrain.current
    return drawWithCache {
        val edge=1.dp.toPx();val c=cut.toPx()
        val armor=role==MekPlateRole.FRAME
        val recessed=role==MekPlateRole.INSET&&!active
        val marker=role==MekPlateRole.MARKER
        val outline=platePath(size,c,edge/2,uneven=armor)
        val inner=platePath(size,c,3.dp.toPx(),uneven=armor)
        val fill=when {active->colors.primaryContainer;recessed->colors.surfaceContainerLow;else->colors.surfaceContainer}
        val rim=if(active)colors.primaryContainer else colors.outline.copy(alpha=if(armor).80f else .46f)
        val light=Color.White.copy(alpha=if(active).28f else .14f)
        val shade=Color.Black.copy(alpha=.42f)
        val metal=colors.outline
        val rust=Color(0xFF896143).copy(alpha=if(colors.background.luminance()<.5f).48f else .25f)
        val p=10.dp.toPx();val r=3.2.dp.toPx()
        val hexCenter=Offset(p,p-1.dp.toPx())
        val rivet=Offset(size.width-p,size.height-p)
        val hex=Path().apply {
            moveTo(hexCenter.x-r,hexCenter.y);lineTo(hexCenter.x-r*.5f,hexCenter.y-r*.86f)
            lineTo(hexCenter.x+r*.5f,hexCenter.y-r*.86f);lineTo(hexCenter.x+r,hexCenter.y)
            lineTo(hexCenter.x+r*.5f,hexCenter.y+r*.86f);lineTo(hexCenter.x-r*.5f,hexCenter.y+r*.86f);close()
        }
        val edgeLight=Brush.verticalGradient(listOf(Color.White.copy(alpha=.09f),Color.Transparent,Color.Black.copy(alpha=.28f)))
        onDrawWithContent {
            clipPath(outline) {
                drawRect(fill)
                // Recessed rows are quiet. Armor/paint carry wear only outside the reading area.
                val wearBand=if(armor)7.dp.toPx()else 2.dp.toPx()
                if(armor||active)clipRect(wearBand,wearBand,size.width-wearBand,size.height-wearBand,ClipOp.Difference) {
                    if(grain!=null)drawRect(grain,alpha=if(armor).58f else .18f)
                    if(armor)drawRect(edgeLight)
                    if(armor||active) {
                        val wear=if(active)colors.surfaceContainer.copy(alpha=.55f)else metal.copy(alpha=.52f)
                        drawLine(wear,Offset(size.width*.68f,edge*2),Offset(size.width*.68f+11.dp.toPx(),edge*2.6f),edge)
                        drawLine(wear,Offset(size.width*.23f,size.height-edge*3),Offset(size.width*.23f+7.dp.toPx(),size.height-edge*2),edge)
                        drawLine(wear,Offset(size.width-edge*2,size.height*.44f),Offset(size.width-edge*3,size.height*.44f+7.dp.toPx()),edge)
                    }
                }
                if(armor) {
                    // A short welded repair on the side seam; it never crosses content.
                    val y=size.height*.62f
                    drawRect(colors.surfaceContainerHighest,Offset(edge,y),Size(4.dp.toPx(),14.dp.toPx()))
                    repeat(4) {i->val dy=y+i*3.dp.toPx();drawLine(rust,Offset(edge,dy),Offset(5.dp.toPx(),dy+edge),edge)}
                }
            }
            if(armor)drawPath(outline,shade,style=Stroke(3.dp.toPx()))
            drawPath(outline,rim,style=Stroke(edge))
            if(!marker) {
                drawLine(if(recessed)shade else light,Offset(c,edge*2),Offset(size.width-c,edge*2),edge)
                drawLine(if(recessed)light else shade,Offset(c,size.height-edge*2),Offset(size.width-c,size.height-edge*2),edge)
            }
            if(armor) {
                drawPath(inner,colors.outlineVariant.copy(alpha=.40f),style=Stroke(edge))
                drawCircle(rust,r+edge,hexCenter+Offset(edge*.3f,edge*.7f))
                drawPath(hex,metal);drawPath(hex,shade,style=Stroke(edge*.7f))
                drawLine(light,hexCenter-Offset(r*.45f,r*.35f),hexCenter+Offset(r*.50f,-r*.35f),edge)
                drawLine(colors.surface,hexCenter-Offset(r*.45f,-r*.3f),hexCenter+Offset(r*.45f,-r*.3f),edge)
                drawCircle(shade,r+edge,rivet+Offset(0f,edge))
                drawCircle(metal,r*.86f,rivet)
                drawLine(colors.surface,rivet-Offset(r*.42f,r*.48f),rivet+Offset(r*.42f,r*.48f),edge)
            }
            drawContent()
        }
    }
}

@Composable
internal fun MekHazardRail(modifier: Modifier = Modifier, teeth: Boolean = false) {
    val edge=MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier.fillMaxWidth().height(if(teeth)10.dp else 5.dp)) {
        val rail=4.dp.toPx()
        drawRect(edge, size=Size(size.width,rail))
        val pitch=16.dp.toPx();val stripe=7.dp.toPx()
        for((start,width) in listOf(0f to 52.dp.toPx(),(size.width-86.dp.toPx()).coerceAtLeast(0f) to 86.dp.toPx())) {
            clipRect(start,0f,(start+width).coerceAtMost(size.width),rail) {
                repeat(7) {i->val x=start+i*pitch;drawPath(Path().apply{moveTo(x,0f);lineTo(x+stripe,0f);lineTo(x,rail);lineTo(x-stripe,rail);close()},Color(0xFFD2B34C))}
                drawLine(edge,Offset(start+17.dp.toPx(),rail*.3f),Offset(start+23.dp.toPx(),rail*.6f),1.dp.toPx())
            }
        }
        if(teeth) {
            val x=size.width*.52f
            drawPath(Path().apply{moveTo(x-30.dp.toPx(),rail);lineTo(x-17.dp.toPx(),size.height);lineTo(x-11.dp.toPx(),rail);lineTo(x+3.dp.toPx(),size.height-2.dp.toPx());lineTo(x+11.dp.toPx(),rail);lineTo(x+29.dp.toPx(),rail);close()},edge)
        }
    }
}

@Composable
internal fun MekSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text,modifier.mekPlate(active=true,role=MekPlateRole.MARKER,cut=4.dp).padding(horizontal=10.dp,vertical=4.dp),
        color=MaterialTheme.colorScheme.onPrimaryContainer,style=MaterialTheme.typography.labelMedium)
}

/** One chassis for workspace and utility views; destinations and state stay with callers. */
@Composable
internal fun MekToolbar(
    modifier: Modifier = Modifier,
    brand: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    title: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().mekPlate(role=MekPlateRole.FRAME,cut=10.dp)
            .heightIn(min=if(brand)60.dp else 56.dp).padding(horizontal=8.dp,vertical=4.dp),
            verticalAlignment=Alignment.CenterVertically) {
            leading?.invoke()
            Box(Modifier.weight(1f).padding(start=if(leading==null)8.dp else 4.dp,end=6.dp)) {title()}
            actions()
        }
        MekHazardRail(teeth=brand)
    }
}

@Composable
internal fun MekSectionHeading(title: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(title,Modifier.semantics{heading()},style=MaterialTheme.typography.labelLarge,color=MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.weight(1f),color=MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
internal fun MekPanelTitle(title: String) {
    Row(Modifier.fillMaxWidth().padding(bottom=4.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(16.dp)) {
        Text(title,Modifier.weight(1f).semantics{heading()},style=MaterialTheme.typography.titleLarge)
        Box(Modifier.width(52.dp)) {MekHazardRail()}
    }
}

@Composable
internal fun MekNavigationAction(
    label: String, glyph: WorkspaceGlyph, onClick: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, selected: Boolean = false,
) {
    TextButton(onClick=onClick,enabled=enabled,shape=MekCutShape(6.dp),
        modifier=modifier.heightIn(min=48.dp).mekPlate(active=selected,role=MekPlateRole.INSET,cut=6.dp)
            .semantics{this.selected=selected},
        contentPadding=PaddingValues(horizontal=8.dp,vertical=8.dp),
        colors=ButtonDefaults.textButtonColors(contentColor=if(selected)MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface),
    ) {
        WorkspaceIcon(glyph)
        Spacer(Modifier.width(6.dp))
        Text(label,style=MaterialTheme.typography.labelMedium)
    }
}

/** Shared native action treatment; real layout bounds match the minimum touch target. */
@Composable
internal fun MekIconButton(
    glyph: WorkspaceGlyph,
    description: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors=MaterialTheme.colorScheme
    val selected=active&&enabled
    FilledIconButton(onClick=onClick,enabled=enabled,shape=MekCutShape(8.dp),
        modifier=modifier.sizeIn(minWidth=48.dp,minHeight=48.dp).mekPlate(active=selected,cut=8.dp)
            .semantics { contentDescription=description },
        colors=IconButtonDefaults.filledIconButtonColors(containerColor=Color.Transparent,disabledContainerColor=Color.Transparent,
            contentColor=if(selected)colors.onPrimaryContainer else colors.onSurface,
            disabledContentColor=colors.onSurface.copy(alpha=.38f)),
    ) { WorkspaceIcon(glyph) }
}
