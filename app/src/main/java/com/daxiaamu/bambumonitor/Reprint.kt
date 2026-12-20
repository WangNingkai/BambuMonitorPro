package com.daxiaamu.bambumonitor

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

internal data class ReprintKey(val model:ModelKey,val connection:Int,val state:String,val slots:List<Int>)
internal fun Report.reprintKey()=ReprintKey(modelKey(),connectionId,state,mapping)

// A preview can tolerate a fuzzy filename. Printing requires a unique source,
// and an explicit card path must never fall back to another directory.
internal fun ModelKey.reprintFile(items:List<CardItem>):CardItem?{
    val valid=items.filter{it.printable && Listing.safe(it.path)}
    val embedded=path.substringAfterLast('/').matches(Regex("plate_[1-9][0-9]{0,2}\\.gcode",RegexOption.IGNORE_CASE))
    if(embedded && index!=null && copy(index=null).plate!=index)return null
    if(embedded && name.substringAfterLast('/').equals(path.substringAfterLast('/'),true))return null
    if(!embedded && path.contains('/') && !path.startsWith("tmp/")){
        if(!Listing.safe("/$path"))return null
        return valid.singleOrNull{it.path.equals("/$path",true)}
    }
    if(embedded)return valid.singleOrNull{!it.raw && matches(it)}
    if(path.endsWith(".3mf",true) || path.endsWith(".gcode",true)){
        return valid.singleOrNull{it.name.equals(path.substringAfterLast('/'),true)}
    }
    return locate(valid)
}

internal fun reprintPlan(item:CardItem,plate:Plate,r:Report,original:PrintPlan?):PrintPlan{
    if(item.raw)return PrintPlan(item,plate,false,emptyMap())
    val ids=r.mapping
    val external=ids.isNotEmpty() && ids.all{it==-1 || it==254 || it==255}
    val ams=plate.materials.isNotEmpty() && when {
        plate.materials.size>1 -> true
        ids.isNotEmpty() -> !external
        original!=null -> original.ams
        else -> r.slots.isNotEmpty() || r.rack!=null
    }
    val mapping=mutableMapOf<Int,Spool>()
    for(m in plate.materials){
        val rack=r.rack
        val reported=ids.getOrNull(m.index-1)?.let { n->when{
            rack!=null && n in 0 until rack.count && r.slots.none{it.number==n} -> rack.base+n
            n in 0..3 && r.slots.none{it.number==n} && r.slots.any{it.number==24+n} -> 24+n
            else -> n
        }}
        val saved=original?.mapping?.get(m.index)
        val compatible=r.slots.filter{r.present(it.number) && (m.type.isBlank() || it.type.equals(m.type,true))}
        val slot=when{
            reported!=null -> compatible.singleOrNull{it.number==reported}
            saved!=null -> compatible.singleOrNull{it.number==saved.number && it.color==saved.color}
            ids.isNotEmpty() || m.type.isBlank() || m.color.isBlank() -> null
            else -> compatible.singleOrNull{it.color.equals(m.color,true)}
        }
        if(slot!=null && ams)mapping[m.index]=slot
    }
    return PrintPlan(item,plate,ams,mapping,original?.level ?: true,original?.timelapse ?: false)
}

private data class RepeatJob(val plan:PrintPlan,val usage:List<Portion>)

private suspend fun PanelApp.prepareRepeat(r:Report,printer:Printer,progress:(String)->Unit):RepeatJob=bambu.sourceLock.withLock {
    val card=bambu.card()
    val key=r.modelKey()
    val last=bambu.stock?.confirmedPlan?.takeIf{key.reprintFile(listOf(it.item))==it.item &&
        (key.plate==null || key.plate==it.plate.number || it.item.raw)}
    fun transfer(item:CardItem):(Long)->Unit {
        var previous=-1L
        return {bytes->
            val pct=(bytes*100/item.size.coerceAtLeast(1)).coerceIn(0,100)
            if(pct!=previous){
                progress("正在读取切片  $pct%")
                previous=pct
            }
        }
    }
    val tmp=File.createTempFile("repeat-",".tmp",cacheDir)
    try{
        val external=when{
            last==null -> card.taskFiles(key)
            last.item.internalStorage -> emptyList()
            else -> card.list(last.item.parent)
        }
        val match=if(last==null)key.reprintFile(external) else external.singleOrNull{it==last.item}
        val (item,plates)=when{
            match!=null -> match to card.download(match,tmp,transfer(match))
            last!=null && !last.item.internalStorage -> throw DeviceError("原文件已更改或移除")
            external.any{it.printable && key.matches(it)} -> throw DeviceError("无法确定同名文件，请手动选择")
            r.rack!=null || printer.kind==null -> bambu.withHistory(printer){
                progress("正在核对机内历史…")
                val items=list()
                android.util.Log.d("PanelHistory","history=${items.size}, matching=${items.count(key::matches)}, indexed=${key.plate!=null}")
                val file=if(last==null)key.reprintFile(items) else items.singleOrNull{it==last.item}
                if(file==null)throw DeviceError("机内历史中没有唯一匹配的原文件")
                file to download(file,tmp,transfer(file))
            }
            else -> throw DeviceError("存储卡中没有匹配的原文件")
        }
        val plate=if(last!=null)plates.singleOrNull{it.number==last.plate.number} else key.select(plates)
        if(plate==null)throw DeviceError("无法确定原打印盘，请从文件中选择")
        if(last!=null && last.plate!=plate.copy(thumb=null))throw DeviceError("切片已变化，请重新选择文件")
        progress("正在核对切片用料…")
        RepeatJob(reprintPlan(item,plate,r,last),measureUsage(tmp,plate))
    }finally{tmp.delete()}
}

@Composable internal fun ReprintPanel(app:PanelApp,r:Report,printer:Printer,demo:Boolean,
                                     files:()->Unit,started:(PrintPlan)->Unit){
    val key=r.reprintKey()
    val black by app.black.collectAsState()
    val foreground by app.foreground.collectAsState()
    var progress by remember{mutableStateOf("正在核对原文件和打印盘…")}
    val link by app.bambu.status.collectAsState()
    val until by app.bambu.manualUntil.collectAsState()
    val scope=rememberCoroutineScope()
    var job by remember{mutableStateOf<RepeatJob?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var sending by remember{mutableStateOf(false)}
    var options by remember{mutableStateOf(false)}
    val tick by produceState(now()){while(true){delay(750);value=now()}}
    LaunchedEffect(Unit){
        try{
            job=if(demo){
                val name=if(r.name==sample.name)"螺旋花瓶.gcode.3mf" else r.name
                val item=CardItem("/$name",false,12400000)
                val p=if(item.raw)Plate(0) else Plate(r.plateIndex ?: 1,listOf(Material(1,"PLA","61E4B0")),1)
                RepeatJob(reprintPlan(item,p,r,null),emptyList())
            }else app.prepareRepeat(r,printer){progress=it}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){error=e.cardError()}
    }
    // Keep a read already requested by the user alive through panel sleep.
    // Never offer the submit action until this activity is visible again.
    if(black || !foreground)return
    val prepared=job
    if(prepared==null){
        Txt(r.name.ifBlank{r.gcodeFile.substringAfterLast('/')},20,White,true,lines=2)
        Txt(error ?: progress,17,if(error!=null)Amber else Muted,lines=3)
        if(error!=null)Action("选择文件",Icons.Rounded.Folder,Modifier.fillMaxWidth(),click=files)
        return
    }
    val plan=prepared.plan
    val warning=when{
        !demo && tick<until -> "请等待上一条指令完成"
        !demo -> link.staleBlock(tick) ?: plan.blocked(r,key)
        else -> plan.blocked(r,key)
    }
    PrintSummary(plan,r)
    val reminder=when{
        demo -> "演示模式，不会启动打印机"
        r.stopped -> "确认机器停稳、散丝和残件已清理，检查喷头和热床。重打将加热并移动。"
        else -> "请确认喷嘴、耗材和打印板匹配，已取下成品。重打将加热并移动。"
    }
    Txt(warning ?: reminder,17,Amber,lines=3)
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        if(!plan.item.raw)Action("调整",Icons.Rounded.Tune,Modifier.weight(.78f),White,enabled=!sending){options=true}
        Action(if(sending)"正在核对…" else "一键重打",Icons.Rounded.Replay,Modifier.weight(1f),
            filled=true,enabled=!sending && warning==null){
            if(sending || warning!=null || job!==prepared)return@Action
            sending=true
            scope.launch{
                try{
                    if(!demo){
                        app.bambu.startPrint(plan,printer,prepared.usage,key)
                        app.notice("重打请求已发送，请以打印机上报为准")
                    }
                    started(plan)
                }catch(e:CancellationException){throw e}
                catch(e:Exception){
                    error=if(e is DeviceError)e.detail else "请核对打印状态，勿重复开打"
                    job=null
                }finally{sending=false}
            }
        }
    }
    if(options)Sheet("重打设置",{options=false}){
        PrintOptions(plan,r){job=prepared.copy(plan=it)}
        Action("完成",Icons.Rounded.Check,Modifier.fillMaxWidth(),filled=true){options=false}
    }
}
