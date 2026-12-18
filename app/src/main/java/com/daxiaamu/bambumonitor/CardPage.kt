package com.daxiaamu.bambumonitor

import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.IOException
import java.util.Locale

private val stampFormat=java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
private val rounded=RoundedCornerShape(15.dp)
private fun CardItem.displaySize()=when{
    folder->"文件夹"
    size<=0 ->"大小未知"
    size<1048576->"${(size+1023)/1024} KB"
    else->String.format(Locale.US,"%.1f MB",size/1048576.0)
}
private val examples=listOf(CardItem("/cache",true,0),CardItem("/折叠支架.gcode.3mf",false,2183025),
    CardItem("/螺旋花瓶.gcode.3mf",false,12400000),CardItem("/测试方块.gcode",false,181245))
private fun Throwable.cardError()=when(this){
    is DeviceError->detail
    is java.util.zip.ZipException->"切片包已损坏或格式不支持"
    is IOException->"读取失败，请检查存储卡和局域网"
    else->"无法读取切片信息，请检查文件格式"
}
@Composable internal fun CardPage(app:PanelApp,link:Link,r:Report,demo:Boolean,visible:Boolean,onHome:()->Unit,
    header:@Composable (@Composable ()->Unit)->Unit,started:(PrintPlan,ModelPreview?)->Unit){
    val config by app.config.collectAsState()
    val printer=config.printer
    val online=demo || link.online
    var dir by remember(printer){mutableStateOf("/")}
    var selected by remember(printer){mutableStateOf<CardItem?>(null)}
    var refresh by remember(printer,dir){mutableIntStateOf(0)}
    var directory by remember(printer,dir,demo){
        mutableStateOf(if(demo)null else app.bambu.directories.get(printer,dir))
    }
    var completedRefresh by remember(printer,dir,demo){mutableIntStateOf(-1)}
    var recent by remember{mutableStateOf(true)}
    var query by remember(printer,dir){mutableStateOf("")}
    var searching by remember(printer,dir,visible){mutableStateOf(false)}
    val today=remember(refresh){java.time.LocalDate.now()}
    val scroll=key(printer,dir,query,recent){rememberLazyListState()}
    val activeScroll by rememberUpdatedState(scroll)
    val snapshot=directory
    val shown=if(query.isBlank())snapshot else key(printer,dir,query,recent){
        val filtered by produceState<DirectorySnapshot?>(null,snapshot){
            value=withContext(Dispatchers.Default){
                DirectorySnapshot.partial(snapshot?.rows(recent).orEmpty().filter{it.name.contains(query,true)})
            }
        }
        filtered
    }
    val rows=shown?.rows(recent).orEmpty()
    var slice by remember{mutableStateOf<File?>(null)}
    var preview by remember{mutableStateOf<ModelPreview?>(null)}
    var plates by remember{mutableStateOf(emptyList<Plate>())}
    var message by remember(printer,dir,selected){mutableStateOf("")}
    var loading by remember(printer,dir,selected){mutableStateOf(true)}
    var sending by remember{mutableStateOf(false)}
    var confirm by remember{mutableStateOf<PrintPlan?>(null)}
    val scope=rememberCoroutineScope()
    val until by app.bambu.manualUntil.collectAsState()
    val tick by produceState(now(),visible){while(visible){value=now();delay(600)}}
    val reason=when{
        !visible || !online->"打印机未连接"
        demo->r.manualBlock
        until>tick->"请等待上一条指令完成"
        else->link.controlBlock(tick)
    }
    fun up(){
        if(sending)return
        when{
            selected!=null->selected=null
            dir!="/"->dir=dir.substringBeforeLast('/').ifEmpty{"/"}
            else->onHome()
        }
    }
    BackHandler{up()}
    LaunchedEffect(printer,dir,refresh,selected,online,visible){
        confirm=null
        message="";loading=false;plates=emptyList();slice=null;preview=null
        if(!visible || !online){
            completedRefresh=-1
            if(!online){directory=null;message="请先连接 P1S"}
            return@LaunchedEffect
        }
        val item=selected
        if(item==null && completedRefresh==refresh)return@LaunchedEffect
        loading=true
        var tmp:File?=null
        try{
            if(item==null){
                val path=dir
                val previous=directory
                val all=when{
                    demo->if(path=="/")examples else examples.drop(1).map{it.copy(path="/cache/"+it.name)}
                    previous!=null && previous.size>0->app.bambu.card().list(path)
                    else->app.bambu.card().list(path){batch->
                        val partial=DirectorySnapshot.partial(batch)
                        withContext(Dispatchers.Main.immediate){
                            ensureActive()
                            if(dir==path && selected==null)directory=partial
                        }
                    }
                }
                val result=if(demo)DirectorySnapshot.complete(all,today)
                    else withContext(Dispatchers.Default){DirectorySnapshot.complete(all,today)}
                ensureActive()
                if(dir!=path || selected!=null)return@LaunchedEffect
                if(!demo)app.bambu.directories.put(printer,path,result)
                // Stable row keys retain the reader's position. If still at the
                // top, show the newest files rather than pinning the first arrival.
                if(activeScroll.isScrollInProgress)snapshotFlow{activeScroll.isScrollInProgress}.first{!it}
                if(activeScroll.firstVisibleItemIndex==0 && activeScroll.firstVisibleItemScrollOffset==0)
                    activeScroll.requestScrollToItem(0)
                directory=result
                completedRefresh=refresh
            }else{
                if(demo)plates=if(item.raw)listOf(Plate(0)) else listOf(1,2).map{idx->
                    Plate(idx,listOf(Material(1,"PLA","61E4B0")),1,"Bambu Lab P1S","0.4",3100*idx)
                }else{
                    var previous=-1L
                    val file=File.createTempFile("slice-",".tmp",app.cacheDir)
                    tmp=file
                    if(item.raw){plates=listOf(Plate(0));loading=false}
                    plates=app.bambu.card().download(item,file){bytes->
                        val percent=bytes*100/item.size
                        if(!item.raw && percent!=previous){previous=percent;message="读取切片  $percent%"}
                    }
                    slice=file
                }
                message=""
                loading=false
                if(tmp!=null)awaitCancellation()
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            ensureActive()
            if(item?.raw!=true)message=e.cardError()
        }
        finally{if(isActive)loading=false;tmp?.delete()}
    }
    val item=selected
    val browsing=item==null && (snapshot?.size?:0)>0
    header {
        PanelBack(if(item==null && dir=="/")"返回首页" else "返回目录",enabled=!sending){up()}
    }
    Column(Modifier.fillMaxSize().padding(horizontal=11.dp).padding(bottom=9.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Txt(item?.name ?: if(dir=="/")"存储卡" else "存储卡$dir",20,White,true,Modifier.weight(1f))
            if(browsing){
                if(loading)CircularProgressIndicator(Modifier.size(18.dp),color=Mint,strokeWidth=2.dp)
                Txt("${shown?.fileCount?:0} 个文件",16,Muted)
                if(snapshot?.complete==true)TextButton(onClick={recent=!recent}){
                    Glyph(Icons.Rounded.Sort,Blue,21)
                    Txt(if(recent)"最新" else "名称",17,Blue,true)
                }
                TextButton(onClick={searching=true}){
                    Glyph(Icons.Rounded.Search,Mint,21)
                    Txt("搜索",17,Mint,true)
                }
            }
            if(!sending && !loading)TextButton(onClick={refresh++}){Glyph(Icons.Rounded.Refresh,Blue,22);Txt("刷新",17,Blue,true)}
        }
        if(!browsing && (loading || message.isNotBlank() || item==null)){
            Column(Modifier.weight(1f).fillMaxWidth().clip(rounded).background(SurfaceColor).padding(16.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp,Alignment.CenterVertically)){
                if(loading)LinearProgressIndicator(Modifier.width(230.dp))
                else Glyph(Icons.Rounded.FolderOpen,Muted,36)
                Txt(message.ifBlank{if(loading)if(item==null)"正在读取目录…" else "正在读取切片…" else "此目录中没有可打印文件"},
                    19,if(loading)White else Muted,true,lines=3)
                if(!loading && item!=null)TextButton(onClick={up()}){Txt("返回文件列表",18,Mint)}
            }
        }else if(item==null){
            if(message.isNotBlank())Txt("$message · 列表可能不完整，请刷新",16,Amber,lines=2)
            if(query.isNotBlank()){
                Row(Modifier.fillMaxWidth().clip(rounded).background(SurfaceColor).clickable{query=""}.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically){
                    Txt(if(rows.isEmpty() && !loading && shown!=null)"没有匹配文件 · $query" else "正在筛选 · $query",17,Mint,true,Modifier.weight(1f))
                    Txt("清除",17,Blue,true)
                }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),state=scroll,verticalArrangement=Arrangement.spacedBy(6.dp)){
                items(rows,key={it.path}){f->
                    Row(Modifier.fillMaxWidth().clip(rounded).background(SurfaceColor)
                        .clickable{if(f.folder)dir=f.path else selected=f}.padding(horizontal=15.dp,vertical=12.dp),
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        Glyph(if(f.folder)Icons.Rounded.Folder else Icons.Rounded.ViewInAr,
                            if(f.folder)Amber else Mint,28)
                        Column(Modifier.weight(1f)){
                            Txt(if(f.path=="/cache")"缓存 / cache" else f.name,19,White,true,lines=2)
                            if(f.stamp.isNotBlank())Txt(remember(f,today){
                                f.fileDate(today)?.format(stampFormat)?.let{if(':' in f.stamp || f.stamp.length>=14)it else it.take(10)}?:f.stamp
                            },15,Muted)
                        }
                        Txt(f.displaySize(),17,Muted,true)
                        Glyph(Icons.Rounded.ChevronRight,Muted,25)
                    }
                }
            }
        }else if(plates.isNotEmpty()){
            key(item,plates){
                PlateView(item,plates,r,reason,sending,slice,demo,{preview=it}){confirm=it}
            }
        }
    }
    if(searching){
        var text by remember{mutableStateOf(query)}
        Sheet("搜索当前目录",{searching=false}){
            Field("文件名或关键词",text){text=it}
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Action("清除",Icons.Rounded.Clear,Modifier.weight(1f),White){query="";searching=false}
                Action("搜索",Icons.Rounded.Search,Modifier.weight(1f),filled=true){query=text.trim();searching=false}
            }
        }
    }
    LaunchedEffect(r.state,r.busyAms){confirm=null}
    confirm?.let{plan->
        val warning=reason?:plan.blocked(r)
        Sheet(if(demo)"演示打印" else "确认在 P1S 上打印？",{if(!sending)confirm=null}){
            Txt(plan.item.path,18,White,true,lines=4)
            Txt(if(plan.item.raw)"原始 G-code · 按文件中的指令运行" else
                "第 ${plan.plate.number} 盘 · "+(if(plan.ams)plan.plate.materials.joinToString("  "){"${it.index} → ${slotName(plan.mapping[it.index]?.number?:255)}"} else "外置料架")+
                (if(plan.level)" · 自动调平" else " · 不调平")+(if(plan.timelapse)" · 延时摄影" else ""),17,Mint,true,lines=12)
            if(plan.ams){
                val amounts=plan.plate.materials.mapNotNull{m->m.grams?.let{g->plan.mapping[m.index]?.number?.let{it to g}}}
                    .groupBy({it.first},{it.second}).mapValues{it.value.sum()}
                if(amounts.isNotEmpty()){
                    val short=amounts.any{(slot,g)->r.slots.find{it.number==slot}?.remainingGrams?.let{it<g}==true}
                    Txt((if(short)"余量可能不足 · " else "预计用料  ")+amounts.entries.joinToString("  "){
                        slotName(it.key)+" "+String.format(Locale.ROOT,"%.1f g",it.value)
                    },17,if(short)Red else White,true,lines=6)
                }
            }
            Txt(warning?:"请确认切片匹配 P1S、喷嘴、打印板和耗材。移除旧成品并清空运动范围，启动后会加热并移动。",17,Amber,lines=4)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Action("取消",Icons.Rounded.Close,Modifier.weight(1f),White,enabled=!sending){confirm=null}
                Action(if(sending)"正在核对…" else "确认开打",Icons.Rounded.Print,Modifier.weight(1f),enabled=!sending && warning==null,filled=true){
                    if(sending || confirm!==plan)return@Action
                    sending=true
                    scope.launch{
                        try{
                            if(!demo)app.bambu.startPrint(plan,printer,measureUsage(slice,plan.plate))
                            confirm=null
                            if(!demo)app.notice("打印请求已发送，请以打印机上报为准")
                            started(plan,preview?.takeIf{it.plate==plan.plate})
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){confirm=null;app.notice(if(e is DeviceError)e.detail else "发送异常，请核对打印机状态，勿重复开打")}
                        finally{sending=false}
                    }
                }
            }
        }
    }
}
@Composable private fun PlateView(item:CardItem,plates:List<Plate>,r:Report,reason:String?,sending:Boolean,
    file:File?,demo:Boolean,publish:(ModelPreview)->Unit,confirm:(PrintPlan)->Unit){
    var page by remember{mutableIntStateOf(0)}
    val plate=plates[page]
    var ams by remember(plate){mutableStateOf(plate.materials.isNotEmpty() && (plate.materials.size>1 || r.slots.isNotEmpty()))}
    var mapping by remember(plate){mutableStateOf<Map<Int,Spool>>(emptyMap())}
    var picking by remember(plate){mutableStateOf<Material?>(null)}
    var level by remember{mutableStateOf(true)}
    var lapse by remember{mutableStateOf(false)}
    val plan=PrintPlan(item,plate,ams,mapping,level,lapse)
    val warning=reason ?: plan.blocked(r)
    Row(Modifier.fillMaxSize(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Column(Modifier.weight(.85f).fillMaxHeight().clip(rounded).background(SurfaceColor).padding(10.dp),
            horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(4.dp)){
            if(plates.size>1)Row(Modifier.fillMaxWidth().height(42.dp),verticalAlignment=Alignment.CenterVertically){
                IconButton(onClick={page--},enabled=page>0){Glyph(Icons.Rounded.ChevronLeft,if(page>0)Mint else Muted,28,"上一盘")}
                Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Txt("第 ${plate.number} 盘",19,White,true)}
                IconButton(onClick={page++},enabled=page<plates.lastIndex){Glyph(Icons.Rounded.ChevronRight,if(page<plates.lastIndex)Mint else Muted,28,"下一盘")}
            }
            val example=when{
                !demo -> null
                item.raw -> 3
                item.name.contains("花瓶") -> 0
                else -> plate.number
            }
            FileModel(file,plate,example,Modifier.weight(1f).fillMaxWidth(),publish)
            Txt(if(item.raw)"G-code" else plate.model.ifBlank{"请核对切片机型"},17,White,true)
            Txt(listOfNotNull(item.displaySize(),if(plate.seconds>0)"约 ${(plate.seconds+59)/60} 分" else null,
                if(plate.nozzle.isNotBlank())plate.nozzle+" mm" else null).joinToString(" · "),16,Muted)
        }
        Column(Modifier.weight(1.15f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Column(Modifier.weight(1f).fillMaxWidth().clip(rounded).background(SurfaceColor)
                .verticalScroll(rememberScrollState()).padding(horizontal=14.dp,vertical=4.dp)){
                if(item.raw)Txt("原始 G-code 使用文件中的温度、运动和进料指令。请确认文件可信且为本机切片。",17,Amber,lines=6)
                else{
                    if(plate.materials.isNotEmpty())SwitchRow("使用 AMS",ams){ams=it}
                    if(ams)plate.materials.forEach{material->
                        val slot=mapping[material.index]
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{picking=material},
                            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            val color=runCatching{Color(android.graphics.Color.parseColor("#"+material.color))}.getOrDefault(Muted)
                            Glyph(Icons.Rounded.Album,color,23)
                            Txt("${material.index}  ${material.type}",17,White,true,Modifier.weight(1f))
                            Txt(if(slot==null)"选择料槽  ›" else slotName(slot.number)+"  ›",17,Mint,true)
                        }
                    }else Hint(if(plate.materials.isEmpty())"未读到耗材配置，只可用外置料架" else "将使用外置料架")
                    SwitchRow("自动调平",level){level=it}
                    SwitchRow("延时摄影",lapse){lapse=it}
                }
            }
            if(warning!=null)Txt(warning,16,Amber,true,lines=2)
            Action("开始打印",Icons.Rounded.Print,Modifier.fillMaxWidth(),filled=true,enabled=warning==null && !sending){confirm(plan)}
        }
    }
    picking?.let { m->
        Sheet("耗材 ${m.index} · ${m.type} 选择料槽",{picking=null}){
            val available=r.slots.filter{r.present(it.number)}
            if(available.isEmpty())Hint("没有识别到可用料槽")
            available.forEach { s->
                val same=m.type.isBlank() || s.type.equals(m.type,true)
                Row(Modifier.fillMaxWidth().clip(rounded).background(Line)
                    .clickable(enabled=same){mapping=mapping+(m.index to s);picking=null}.padding(12.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                    val color=runCatching{Color(android.graphics.Color.parseColor("#"+s.color))}.getOrDefault(Muted)
                    Glyph(Icons.Rounded.Album,color,28)
                    Txt("${slotName(s.number)}   ${s.type}",19,White,true,Modifier.weight(1f))
                    Txt(if(same)"选用  ›" else "材料不符",17,if(same)Mint else Muted,true)
                }
            }
        }
    }
}
