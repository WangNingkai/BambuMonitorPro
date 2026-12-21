package com.daxiaamu.bambumonitor

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal fun List<Device>.moving(from:Int,to:Int)=toMutableList().apply{add(to,removeAt(from))}

private fun LazyGridState.tileAt(point:Offset)=layoutInfo.visibleItemsInfo.firstOrNull {
    IntRect(it.offset,it.size).contains(point.round())
}

private class TileDrag(val device:Device,val start:Offset,val origin:IntOffset,val width:Int){
    var finger by mutableStateOf(start)
    val moved get()=finger!=start
}

// Preview locally while dragging. Only a completed gesture writes the shared device order.
@Composable internal fun DeviceGrid(devices:List<Device>,commit:(List<Device>)->Unit,
                                    tile:@Composable (Device)->Unit){
    val grid=rememberLazyGridState()
    val haptic=LocalHapticFeedback.current
    val save by rememberUpdatedState(commit)
    var order by remember(devices){ mutableStateOf(devices) }
    var drag by remember(devices){ mutableStateOf<TileDrag?>(null) }

    fun move(device:Device,to:Int){
        val from=order.indexOfFirst{it.key==device.key}
        if(from<0 || to !in order.indices || from==to)return
        // Keep the viewport anchored to the row, even when its first key moves.
        val first=grid.firstVisibleItemIndex
        if(first in minOf(from,to)..maxOf(from,to))
            grid.requestScrollToItem(first,grid.firstVisibleItemScrollOffset)
        order=order.moving(from,to)
    }

    val edge=with(LocalDensity.current){36.dp.toPx()}
    LaunchedEffect(drag){
        val held=drag ?: return@LaunchedEffect
        snapshotFlow {
            val y=held.finger.y
            val height=grid.layoutInfo.viewportSize.height
            when{
                !held.moved || height<=0 -> 0
                y<edge && grid.canScrollBackward -> -1
                y>height-edge && grid.canScrollForward -> 1
                else -> 0
            }
        }.collectLatest{direction->
            if(direction==0)return@collectLatest
            while(true){
                val height=grid.layoutInfo.viewportSize.height
                val y=held.finger.y
                val distance=if(direction<0)y-edge else y-height+edge
                if(grid.scrollBy(distance.coerceIn(-edge,edge)*.22f)==0f)break
                val point=held.finger.copy(y=y.coerceIn(0f,height-1f))
                grid.tileAt(point)?.let{move(held.device,it.index)}
                delay(16)
            }
        }
    }

    Box(Modifier.fillMaxSize().padding(horizontal=12.dp).padding(top=4.dp).clipToBounds()){
        LazyVerticalGrid(columns=GridCells.Adaptive(295.dp),state=grid,
            modifier=Modifier.fillMaxSize().pointerInput(devices){
                if(devices.size<2)return@pointerInput
                awaitEachGesture {
                    val down=awaitFirstDown(requireUnconsumed=false)
                    val item=grid.tileAt(down.position) ?: return@awaitEachGesture
                    val pressed=awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    val device=devices.first{it.key==item.key}
                    val held=TileDrag(device,pressed.position,item.offset,item.size.width)
                    drag=held
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    try{
                        while(true){
                            // Consume before the nested switches, buttons and text scrollers.
                            val event=awaitPointerEvent(PointerEventPass.Initial)
                            val change=event.changes.singleOrNull{it.id==pressed.id} ?: break
                            if(change.isConsumed)break
                            change.consume()
                            if(!change.pressed){
                                if(order!=devices)save(order)
                                break
                            }
                            held.finger=change.position
                            grid.tileAt(change.position)?.let{move(device,it.index)}
                        }
                    }finally{
                        drag=null
                        order=devices
                    }
                }
            },
            contentPadding=PaddingValues(bottom=12.dp),
            horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            itemsIndexed(order,key={_,d->d.key}){i,d->
                val held=drag?.device?.key==d.key
                val mod=when {
                    held -> Modifier.graphicsLayer{alpha=0f}.clearAndSetSemantics{}
                    drag!=null -> Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null)
                    else -> Modifier.semantics{
                        customActions=listOfNotNull(
                            if(i>0)CustomAccessibilityAction("向前移动"){save(devices.moving(i,i-1));true} else null,
                            if(i<devices.lastIndex)CustomAccessibilityAction("向后移动"){save(devices.moving(i,i+1));true} else null)
                    }
                }
                Box(mod){tile(d)}
            }
        }
        // A separate copy stays under the finger when the original row scrolls off-screen.
        drag?.let{held->
            val shape=RoundedCornerShape(18.dp)
            val width=with(LocalDensity.current){held.width.toDp()}
            Box(Modifier.offset{held.origin+(held.finger-held.start).round()}.width(width)
                .graphicsLayer{shadowElevation=10.dp.toPx();this.shape=shape}
                .background(BG,shape).border(2.dp,Mint,shape).clearAndSetSemantics{}){tile(held.device)}
        }
    }
}
