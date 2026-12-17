package com.daxiaamu.bambumonitor

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

@Composable fun DiscoveryDialog(close:()->Unit,manual:()->Unit,choose:(FoundPrinter)->Unit) {
    val ctx=LocalContext.current.applicationContext
    val printers=remember{mutableStateListOf<FoundPrinter>()}
    var scan by remember{mutableIntStateOf(0)}
    var note by remember{mutableStateOf("")}
    var checking by remember{mutableStateOf(false)}
    LaunchedEffect(scan) {
        checking=true
        printers.clear()
        try {
            note="正在查找同一 Wi-Fi 下的打印机，最多 60 秒…"
            val channels=PrinterDiscovery.listen(ctx){ p->
                val old=printers.indexOfFirst { it.ip==p.ip && it.model==p.model }
                if(old<0)printers.add(p) else if(p.sn.isNotBlank())printers[old]=p
                note=if(printers.any{it.compatible})"核对 IP 后，点选你的 P1S" else "已发现其他机型，正在继续查找 P1S…"
            }
            if(printers.isNotEmpty() && printers.none{it.compatible})note="只发现其他机型。请检查 P1S 的网络，或用 IP 连接。"
            if(printers.isEmpty())note=when {
                channels.any{it.bambu>0}->"收到了拓竹公告，但设备信息不完整或地址不符。请用 IP 连接。"
                channels.take(2).any{!it.listening}->"部分监听端口不可用。请关闭其他打印机应用，或用 IP 连接。"
                channels.none{it.joined}->"手机未能加入组播。请重新连接 Wi-Fi，或用 IP 连接。"
                channels.all{it.received==0}->"60 秒内没有收到公告。请确认打印机在线、与手机同一网段，且未开启设备隔离。"
                else->"收到局域网数据，但未发现拓竹公告。请确认打印机在线，或用 IP 连接。"
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){note=e.explain()}
        finally{checking=false}
    }
    Sheet("查找拓竹打印机",close){
        Txt(note,18,if(printers.isEmpty())Muted else Mint,true,lines=3)
        if(checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        printers.sortedByDescending { it.compatible }.forEach { p->
            Column(Modifier.fillMaxWidth().clickable(enabled=p.compatible){choose(p)}.padding(vertical=6.dp)){
                if(p.compatible){
                    Txt("P1S    ${p.ip}   ›",20,Mint,true)
                    if(p.label!="P1S")Txt(p.label,16,White)
                }else Txt("${p.modelName}    ${p.ip}   ·   非 P1S",17,Muted,true)
            }
            HorizontalDivider(color=Line)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            if(!checking) Action("重新查找",Icons.Rounded.Refresh,Modifier.weight(1f)){scan++}
            Action("手动输入 IP",Icons.Rounded.Keyboard,Modifier.weight(1f),Blue,click=manual)
        }
    }
}
@Composable fun WirelessPanel(activity:MainActivity){
    if(Build.VERSION.SDK_INT<30) return
    val active by activity.app.foreground.collectAsState()
    var wifi by remember{mutableStateOf<String?>(null)}
    var enabled by remember{mutableStateOf<Boolean?>(null)}
    val launcher=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){}
    LaunchedEffect(active){
        while(active && isActive){
            wifi=runCatching{activity.wifiAddress()}.getOrNull()
            enabled=runCatching{Settings.Global.getInt(activity.contentResolver,"adb_wifi_enabled")==1}.getOrNull()
            delay(2000)
        }
    }
    fun open(request:Boolean){
        val intent=Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(":settings:fragment_args_key","toggle_adb_wireless")
        if(request && wifi!=null && enabled!=null) {
            intent.putExtra("com.daxiaamu.bambumonitor.WIRELESS_REQUEST",SystemClock.elapsedRealtime())
                .putExtra("com.daxiaamu.bambumonitor.WIRELESS_TARGET",enabled!=true)
        }
        runCatching { launcher.launch(intent) }.onFailure{activity.app.notice("请打开系统开发者选项中的无线调试")}
    }
    Tile(Modifier.fillMaxWidth(),compact=true){
        Row(verticalAlignment=Alignment.CenterVertically){
            Txt("无线 ADB",19,White,true,Modifier.weight(1f))
            Txt(when{wifi==null->"未连 Wi-Fi";enabled==true->"已开启";enabled==false->"已关闭";else->"查看系统状态"},
                16,if(enabled==true)Mint else Muted,true)
        }
        Action(when(enabled){true->"关闭无线调试";false->"开启无线调试";null->"管理无线调试"},
            Icons.Rounded.DeveloperMode,Modifier.fillMaxWidth(),Blue){open(true)}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            TextButton(onClick={runCatching{launcher.launch(Intent(Settings.ACTION_WIFI_SETTINGS))}.onFailure{activity.app.notice("请手动连接 Wi-Fi")}}){Txt("连接 Wi-Fi",16,Mint)}
            TextButton(onClick={open(false)}){Txt("系统配对 / 管理",16,Mint)}
        }
        if(wifi!=null)Txt("Wi-Fi   $wifi",17,Muted)
        Hint("在可信 Wi-Fi 上启用。点系统「无线调试」文字进入配对页，使用系统配对码或二维码，完成后及时关闭。")
    }
}
