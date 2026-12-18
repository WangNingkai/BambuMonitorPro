package com.daxiaamu.bambumonitor

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.*

@Composable internal fun UpdateDot(label:String,mod:Modifier=Modifier){
    Box(mod.size(11.dp).background(Color(0xFFFF414D),CircleShape).semantics{contentDescription=label})
}

@Composable internal fun UpdateCard(activity:MainActivity,show:(ReleaseInfo)->Unit){
    val manager=activity.app.updates
    val state by manager.state.collectAsState()
    val scope=rememberCoroutineScope()
    var manual by remember{mutableStateOf(false)}
    var showFailure by remember{mutableStateOf(false)}
    LaunchedEffect(showFailure){if(showFailure){delay(3000);showFailure=false}}
    val offer=state.latest
    fun open(info:ReleaseInfo){
        showFailure=false
        manager.read(info)
        show(info)
    }
    fun checkNow(){
        if(manual)return
        manual=true
        scope.launch {
            try{
                val result=manager.check(true)
                if(result.isFailure && offer!=null)showFailure=true
                val info=result.getOrNull()
                if(info!=null && activity.app.visible && !activity.app.black.value)open(info)
            }finally{ manual=false }
        }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(19.dp)).background(SurfaceColor),
        verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.weight(1f).heightIn(min=50.dp)
            .clickable(enabled=!manual,role=Role.Button){if(offer!=null)open(offer) else checkNow()}
            .padding(start=14.dp,end=if(offer==null)14.dp else 2.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
            if(manual)CircularProgressIndicator(Modifier.size(23.dp),strokeWidth=2.dp)
            else Glyph(Icons.Rounded.SystemUpdateAlt,if(offer==null)Blue else Mint,23)
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Txt(when{
                    manual -> "正在检查"
                    showFailure -> "检查失败，请重试"
                    offer!=null -> "发现更新 v${offer.name}"
                    state.status.isNotEmpty() -> state.status
                    else -> "检查更新"
                },18,if(offer==null)White else Mint,true,Modifier.weight(1f,fill=false).basicMarquee())
                if(state.unread)UpdateDot("更新详情未读")
            }
            if(offer==null)Txt("v${BuildConfig.VERSION_NAME}",16,Muted)
        }
        if(offer!=null)IconButton(onClick=::checkNow,enabled=!manual,modifier=Modifier.size(48.dp)){
            Glyph(Icons.Rounded.Refresh,Muted,23,"手动检查更新")
        }
    }
}

private val inlineTokens=Regex("""(\*\*[^*\n]+\*\*|\*[^*\n]+\*|\x60[^\x60\n]+\x60|\[[^\]\n]+]\(https?://[^\s)]+\))""")
internal fun renderNotes(notes:String)=buildAnnotatedString {
    var code=false
    notes.lineSequence().forEach { line ->
        if(line.trimStart().startsWith("\u0060\u0060\u0060")){code=!code;return@forEach}
        if(code){
            withStyle(SpanStyle(fontFamily=FontFamily.Monospace,background=BG)){append(line+"\n")}
            return@forEach
        }
        val head=line.startsWith("#")
        val quote=line.startsWith(">")
        val body=when{
            head -> line.trimStart('#',' ')
            quote -> "▏ "+line.drop(1).trimStart()
            line.trim() in setOf("---","***","___") -> "────────────────"
            line.startsWith("- ") || line.startsWith("* ") -> "• "+line.drop(2)
            else -> line
        }
        withStyle(SpanStyle(color=if(quote)Muted else White,fontWeight=if(head)FontWeight.Bold else null,
            fontSize=if(head)20.sp else 17.sp)){
            var index=0
            for(m in inlineTokens.findAll(body)){
                append(body.substring(index,m.range.first))
                val part=m.value
                when{
                    part.startsWith("**") -> withStyle(SpanStyle(fontWeight=FontWeight.Bold)){append(part.drop(2).dropLast(2))}
                    part.startsWith("*") -> withStyle(SpanStyle(fontStyle=FontStyle.Italic)){append(part.drop(1).dropLast(1))}
                    part.startsWith("[") && body.getOrNull(m.range.first-1)!='!' -> {
                        val url=part.substringAfter("](").dropLast(1)
                        withLink(LinkAnnotation.Url(url,TextLinkStyles(SpanStyle(color=Blue)))){append(part.substringAfter("[").substringBefore("]("))}
                    }
                    part.startsWith("[") -> append(part)
                    else -> withStyle(SpanStyle(fontFamily=FontFamily.Monospace,background=BG)){append(part.drop(1).dropLast(1))}
                }
                index=m.range.last+1
            }
            append(body.substring(index)+"\n")
        }
    }
}

@Composable internal fun UpdateDetails(activity:MainActivity,info:ReleaseInfo,onClose:()->Unit){
    val forced=info.forced(BuildConfig.VERSION_CODE)
    val scope=rememberCoroutineScope()
    var progress by remember{mutableStateOf<Int?>(null)}
    var error by remember{mutableStateOf("")}
    var ready by remember{mutableStateOf(false)}
    val busy=progress!=null
    val manager=activity.app.updates
    val state by manager.state.collectAsState()
    val outdated=state.latest?.key!=info.key
    val scroll=rememberScrollState()
    var resumeAfterGrant by remember{mutableStateOf(false)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        if(activity.packageManager.canRequestPackageInstalls())resumeAfterGrant=true
        else error="未允许安装，授权后可继续"
    }
    fun install(){
        if(progress!=null || outdated)return
        progress=0
        error=""
        scope.launch {
            try{
                val intent=prepareInstall(activity,info){progress=it}
                ready=true
                if(manager.state.value.latest?.key!=info.key)return@launch
                if(!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    !activity.app.visible || activity.app.black.value)return@launch
                if(!activity.packageManager.canRequestPackageInstalls()){
                    permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+activity.packageName)))
                }else activity.startActivity(intent)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){
                error=if(ready)"暂时无法启动安装，请检查安装权限" else "下载或校验失败，请检查网络和可用空间后重试"
            }finally{ progress=null }
        }
    }
    LaunchedEffect(resumeAfterGrant){
        if(resumeAfterGrant){
            resumeAfterGrant=false
            install()
        }
    }
    androidx.activity.compose.BackHandler { onClose() }
    Column(Modifier.padding(horizontal=12.dp).padding(bottom=10.dp).fillMaxSize()
        .background(SurfaceColor,RoundedCornerShape(20.dp)).padding(16.dp)){
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)){
                Txt((if(forced)"需要更新" else "发现新版本")+"  v"+info.name,22,Mint,true,lines=2)
                localPublication(info.date)?.let{Txt("发布时间  $it",16,Muted)}
                Spacer(Modifier.height(10.dp))
                SelectionContainer { Text(remember(info.notes){renderNotes(info.notes)},color=White,lineHeight=25.sp) }
                if(outdated)Txt("更新信息已变化，请返回后重新查看",16,Amber,lines=3)
                else if(error.isNotEmpty())Txt(error,16,Red,lines=3)
            }
            LaunchedEffect(error,outdated){if(error.isNotEmpty() || outdated)scroll.scrollTo(scroll.maxValue)}
            HorizontalDivider(Modifier.padding(vertical=6.dp),color=Line)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(5.dp)){
                TextButton(onClick=onClose){Txt(if(busy)"取消下载并返回" else "返回设置",17,White,true)}
                Spacer(Modifier.weight(1f))
                if(!outdated){
                    Button(onClick=::install,enabled=!busy,modifier=Modifier.width(142.dp).height(48.dp),
                        contentPadding=PaddingValues(horizontal=6.dp)){
                        val percent=progress
                        if(percent!=null){
                            CircularProgressIndicator(progress={percent/100f},modifier=Modifier.size(20.dp),strokeWidth=2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Txt(when{
                            percent!=null -> "$percent%"
                            ready -> "继续安装"
                            error.isNotEmpty() -> "重试下载"
                            else -> "下载安装"
                        },17,if(busy)White else BG,true)
                    }
                }
            }
    }
}
