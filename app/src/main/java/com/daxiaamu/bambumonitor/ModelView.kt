package com.daxiaamu.bambumonitor

import android.graphics.BitmapFactory
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transformLatest

internal class HomeModel(val preview:ModelPreview,val retry:()->Unit)
internal val LocalModel=staticCompositionLocalOf<HomeModel?>{null}

@Composable internal fun rememberHomeModel(app:PanelApp,printer:Printer,r:Report,demo:Boolean,online:Boolean,
    visible:Boolean,sent:SentModel?):HomeModel?{
    val key=if(r.printing)r.modelKey() else null
    var model by remember(printer,demo,key){mutableStateOf(ModelPreview())}
    var refresh by remember(key){mutableIntStateOf(0)}
    LaunchedEffect(printer,demo,key,online,visible,refresh){
        if(key==null || !visible || !online || model.interactive)return@LaunchedEffect
        if(!demo && (!printer.ready || key.name.isBlank() && key.file.isBlank()))return@LaunchedEffect
        if(!demo && sent!=null && sent.matches(key,now()) && sent.model.interactive){
            model=sent.model
            return@LaunchedEffect
        }
        model=ModelPreview(note="读取模型…")
        if(demo){
            model=platePreview(null,Plate(1),when{
                r.name.contains("支架")-> r.plateIndex?:1
                r.name.contains("方块")->3
                else ->0
            })
            return@LaunchedEffect
        }
        delay(800)
        model=try{ app.activePreview(key){model=it} }
            catch(e:CancellationException){throw e}
            catch(_:Exception){ModelPreview(note="读取失败")}
    }
    if(key==null || !online)return null
    return HomeModel(model){refresh++}
}

private fun decodeThumbnail(data:ByteArray?):ImageBitmap? {
    data?:return null
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(data,0,data.size,bounds)
    if(bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048)return null
    return BitmapFactory.decodeByteArray(data,0,data.size)?.asImageBitmap()
}

internal data class ViewAngle(val yaw:Float=.55f,val pitch:Float=.40f){
    // Positive yaw projects the near face to the left. Keep it under the finger.
    fun drag(dx:Float,dy:Float,width:Int,height:Int)=ViewAngle(
        yaw-dx*5/width,(pitch+dy*3/height).coerceIn(-1.52f,1.52f))
}
private data class ViewRequest(val angle:ViewAngle,val level:Int,val zoom:Float,val aspect:Float)
@OptIn(ExperimentalCoroutinesApi::class)
@Composable internal fun ModelView(model:ModelPreview,full:Boolean,mod:Modifier=Modifier,report:Report?=null) {
    val print=model.print?.takeIf{model.interactive}
    var frame by remember(print,full){mutableStateOf<Pair<ImageBitmap,Float>?>(null)}
    var aspect by remember{mutableFloatStateOf(1.35f)}
    var angle by remember(print){mutableStateOf(ViewAngle())}
    var zoom by remember(print){mutableFloatStateOf(1f)}
    val plate=model.plate
    val still=remember(plate){decodeThumbnail(plate?.thumb)}
    val level by rememberUpdatedState(print?.level(report?.layer,report?.layers,report?.progress))
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(model,print,full){
        if(print==null)return@LaunchedEffect
        val palette=model.palette
        java.util.concurrent.Executors.newSingleThreadExecutor{task->Thread(task,"PlatePreview")}
            .asCoroutineDispatcher().use{worker->
                withContext(worker){
                    PlateRenderer(context,print,palette).use{renderer->
                        snapshotFlow{ViewRequest(angle,level?:print.lastLevel,zoom,aspect)}
                            .transformLatest{request->
                                if(full && (request.angle!=ViewAngle() || request.zoom!=1f)){
                                    emit(request to 400)
                                    delay(180)
                                }
                                emit(request to if(full)1080 else 720)
                                // Keep only the final bitmap while the display is idle.
                                delay(6000)
                                emit(request to 0)
                            }.conflate().collect{(request,h)->
                                if(h==0){
                                    renderer.close()
                                }else{
                                    val w=(h*request.aspect).roundToInt()
                                    val image=renderer.frame(w,h,request.angle,request.level,request.zoom,
                                        (h*1.35f).roundToInt(),coroutineContext[Job])
                                    ensureActive()
                                    if(image==null){
                                        model.issue="当前无法显示 3D 预览"
                                        return@collect
                                    }
                                    frame=image.asImageBitmap() to request.zoom
                                }
                            }
                    }
                }
            }
    }
    val gesture=if(!full)Modifier else Modifier.pointerInput(print){
        detectTransformGestures { _,pan,factor,_->
            zoom=(zoom*factor).coerceIn(.65f,3.5f)
            if(print!=null)angle=angle.drag(pan.x,pan.y,size.width,size.height)
        }
    }.pointerInput(print){detectTapGestures(onDoubleTap={angle=ViewAngle();zoom=1f})}
    Box(mod.clipToBounds().background(Brush.radialGradient(listOf(Color(0xff28404a),Color(0xff101922))))
        .then(gesture),contentAlignment=Alignment.Center){
        val image=frame?.first?:still
        if(image!=null){
            if(frame!=null)Canvas(Modifier.fillMaxSize()){
                val center=Offset(size.width*.5f,size.height*.91f)
                with(drawContext.canvas){
                    save();translate(center.x,center.y);scale(1f,.16f)
                    drawCircle(Brush.radialGradient(listOf(Color.Black.copy(.52f),Color.Transparent),
                        Offset.Zero,size.height*.43f),size.height*.43f,Offset.Zero)
                    restore()
                }
            }
            Image(image,if(frame!=null)"三维打印模型" else "打印盘预览",Modifier.fillMaxSize()
                .padding(top=if(full)28.dp else 0.dp)
                .onSizeChanged{if(full && it.height>0)aspect=(it.width.toFloat()/it.height).coerceIn(1.35f,2.3f)}
                .graphicsLayer{
                    val factor=zoom/(frame?.second?:1f)
                    scaleX=factor;scaleY=factor
                },contentScale=ContentScale.Fit)
        }else if(model.note.endsWith("…") || print!=null)CircularProgressIndicator(Modifier.size(32.dp),color=Mint)
        else Txt(model.status.ifBlank{"暂无模型预览"},17,Muted)
        if(full && image!=null){
            Row(Modifier.align(Alignment.BottomStart).padding(12.dp).background(BG.copy(.86f),CircleShape)
                .clickable{angle=ViewAngle();zoom=1f}.padding(horizontal=14.dp,vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Glyph(Icons.Rounded.RestartAlt,Mint,22);Txt("复位",17,White,true)
            }
            Txt(if(print==null)"双指缩放" else "拖动旋转 · 双指缩放",16,Muted,true,
                Modifier.align(Alignment.TopCenter).padding(top=12.dp).background(BG.copy(.75f),CircleShape)
                    .padding(horizontal=12.dp,vertical=5.dp))
        }
    }
}

@Composable internal fun FileModel(file:java.io.File?,plate:Plate,example:Int?,mod:Modifier,
    publish:(ModelPreview)->Unit){
    var model by remember(file,plate,example){mutableStateOf(ModelPreview(plate,note="生成 3D…"))}
    var full by remember(plate){mutableStateOf(false)}
    LaunchedEffect(file,plate,example){
        publish(model)
        model=platePreview(file,plate,example)
        publish(model)
    }
    Box(mod.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).clickable(enabled=model.available){full=true}){
        ModelView(model,false,Modifier.fillMaxSize())
        if(model.available || model.note.endsWith("…"))Row(Modifier.align(Alignment.TopEnd).padding(5.dp)
            .background(BG.copy(.84f),CircleShape).padding(horizontal=8.dp,vertical=5.dp),
            verticalAlignment=Alignment.CenterVertically){
            Txt(if(model.interactive)"3D" else model.status,15,Mint,true)
            if(model.available)Glyph(Icons.Rounded.Fullscreen,White,22,"放大模型")
        }
    }
    if(full) Dialog(onDismissRequest={full=false},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        Box(Modifier.fillMaxSize().background(BG).safeDrawingPadding()){
            ModelView(model,true,Modifier.fillMaxSize())
            FullscreenBack("返回文件预览"){full=false}
        }
    }
}
