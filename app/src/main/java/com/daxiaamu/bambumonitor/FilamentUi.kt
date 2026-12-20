package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.roundToInt

@Composable internal fun SpoolGauge(spool:Spool?,color:Color,tall:Boolean,mod:Modifier,compact:Boolean=false){
    val percent=spool?.remainingPercent
    Box(mod,contentAlignment=Alignment.Center){
        Canvas(Modifier.fillMaxSize()){
            val r=size.minDimension*.47f
            val ring=r*.33f
            val radius=r-ring/2
            val start=center-Offset(radius,radius)
            val d=Size(radius*2,radius*2)
            val hue=if(color.luminance()<.04f)White.copy(alpha=.36f).compositeOver(color) else color
            // Keep the unfilled arc in the same hue, including at zero remaining.
            val clear=spool?.transparent==true
            val used=if(spool==null)Line else hue.copy(alpha=if(clear).23f else .36f).compositeOver(BG)
            drawCircle(BG,r)
            drawCircle(used,radius,style=Stroke(ring))
            if(clear && percent!=null && percent>0){
                val sweep=percent*3.6f
                val cell=r/10
                val tiles=Path()
                for(x in -10..9)for(y in -10..9)if((x+y)%2==0){
                    tiles.addRect(Rect(center+Offset(x*cell,y*cell),Size(cell,cell)))
                }
                clipPath(tiles){
                    drawArc(White.copy(.38f),-90f,sweep,false,start,d,style=Stroke(ring))
                }
                drawArc(hue.copy(.33f),-90f,sweep,false,start,d,style=Stroke(ring))
                for(edge in listOf(r,r-ring)){
                    drawArc(White.copy(.65f),-90f,sweep,false,center-Offset(edge,edge),
                        Size(edge*2,edge*2),style=Stroke(r*.014f))
                }
                if(percent<100){
                    for(angle in listOf(-90f,sweep-90f)){
                        val rad=Math.toRadians(angle.toDouble())
                        val v=Offset(kotlin.math.cos(rad).toFloat(),kotlin.math.sin(rad).toFloat())
                        drawLine(White.copy(.83f),center+v*(r-ring),center+v*r,r*.017f)
                    }
                }
            }else if(percent!=null && percent>0){
                drawArc(hue,-90f,percent*3.6f,false,start,d,style=Stroke(ring))
                repeat(4){i->
                    val a=radius+ring*(i-1.5f)*.22f
                    drawArc(Color.Black.copy(.12f),-90f,percent*3.6f,false,center-Offset(a,a),
                        Size(a*2,a*2),style=Stroke(r*.012f))
                }
                drawArc(White.copy(.35f),-90f,percent*3.6f,false,center-Offset(r,r),Size(r*2,r*2),style=Stroke(1.dp.toPx()))
            }else if(percent==null && spool!=null){
                repeat(24){drawArc(hue,it*15f-90,8f,false,start,d,style=Stroke(ring))}
            }
        }
        Txt(percent?.let{"$it%"}?:"—",if(compact)15 else if(tall)26 else 18,if(percent!=null && percent<=10)Amber else White,true)
    }
}

@Composable internal fun StockButton(s:Spool?,tall:Boolean,online:Boolean,compact:Boolean=false,short:Boolean=false,open:()->Unit){
    val g=s?.remainingGrams
    val estimate=s?.local?.estimated ?: (s?.grams==null)
    val label=when {
        s==null -> "—"
        g==null -> "设置克数"
        else -> (if(estimate)"≈" else "")+"${g.roundToInt()} g"
    }
    Box(Modifier.fillMaxWidth().height(if(tall)54.dp else if(short)38.dp else 44.dp).clip(RoundedCornerShape(12.dp))
        .background(BG.copy(.67f)).clickable(enabled=s!=null && online,role=Role.Button,onClick=open)
        .semantics{if(s!=null)contentDescription="编辑${slotName(s.number)}余量"},
        contentAlignment=Alignment.Center){
        Txt(label,if(compact)15 else if(tall)23 else 18,if(s==null)Muted else if(s.local!=null)Mint else Blue,true)
    }
}

@Composable internal fun StockEditor(app:PanelApp,r:Report,spool:Spool,demo:Boolean,block:String?,
    simulate:(Spool)->Unit,close:()->Unit){
    val book=remember{app.bambu.stock}
    val live=r.slots.find{it.number==spool.number}
    var total by remember{mutableStateOf((spool.local?.total ?: spool.capacity ?: maxOf(1000,spool.grams?:0)).toString())}
    var left by remember{mutableStateOf(spool.remainingGrams?.roundToInt()?.toString().orEmpty())}
    var notice by remember{mutableStateOf("")}
    var sending by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val capacity=total.toIntOrNull()?:0
    val grams=left.toIntOrNull()?:-1
    val valid=capacity in 1..10000 && grams in 0..capacity
    val same=live!=null && live.stockKey==spool.stockKey && r.hasReel(spool.number)
    val sync=same && r.canWriteWeight(spool)
    val canSend=sync && block==null && valid && grams>0 && (!spool.rfid || (capacity==spool.capacity && grams<=1000))
    fun save(value:Stock?){
        try{
            if(demo)simulate(spool.copy(local=value)) else app.bambu.calibrate(book,spool,value)
            close()
        }catch(e:DeviceError){notice=e.detail}
    }
    Sheet("${slotName(spool.number)}  ${spool.type.ifBlank{"未设置材质"}} · 耗材余量",{if(!sending)close()}){
        val source=when{
            spool.local!=null -> "本机管理 · 按切片和进度估算，换卷后请重新设置"
            spool.grams!=null -> "设备同步 · 已上报 ${spool.grams} g"
            spool.remain in 0..100 -> "设备上报 ${spool.remain}% · 保存后改由本机估算"
            else -> "填写耗材净重，不含空盘。保存后按打印用量扣减。"
        }
        Hint(source)
        Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Field("满卷净重 (g)",total,numeric=true,mod=Modifier.weight(1f)){if(!sending)total=it.filter{c->c in '0'..'9'}.take(5)}
            Field("当前剩余 (g)",left,numeric=true,mod=Modifier.weight(1f)){if(!sending)left=it.filter{c->c in '0'..'9'}.take(5)}
        }
        when{
            !same -> Txt("料卷已变化，请重新选择",16,Amber)
            notice.isNotEmpty() -> Txt(notice,16,Amber,lines=2)
            !valid -> Txt("满卷为 1–10000 克，剩余可填 0 到满卷克数",16,Amber,lines=2)
            sync && block!=null -> Txt("设备空闲后可写入，当前可保存到本机",16,Muted)
            sync && !canSend -> Txt(if(grams==0)"余量为 0 时仅可保存到本机" else "RFID 写入需保持原满卷净重，余量最多 1000 克",16,Muted,lines=2)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(spool.local!=null)Action(if(spool.deviceGrams!=null || spool.remain>=0)"跟随设备" else "清除记录",
                Icons.Rounded.Refresh,Modifier.weight(1f),Blue,same && !sending){save(null)}
            if(sync)Action(if(sending)"核对中" else "写入设备",Icons.Rounded.Sync,Modifier.weight(1f),Blue,canSend && !sending){
                sending=true
                notice=""
                scope.launch{
                    try{
                        if(demo)simulate(spool.copy(capacity=capacity,grams=grams,local=null))
                        else app.bambu.writeWeight(book,spool,capacity,grams)
                        close()
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){notice=if(e is DeviceError)e.detail else "写入未确认，请检查设备状态"}
                    finally{sending=false}
                }
            }
            Action("本机保存",Icons.Rounded.Check,Modifier.weight(1f),enabled=same && valid && !sending,filled=true){
                save(Stock(capacity,grams.toDouble()))
            }
        }
    }
}
