package com.daxiaamu.bambumonitor

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*

@Composable fun Field(label:String,value:String,secret:Boolean=false,numeric:Boolean=false,mod:Modifier=Modifier,edit:(String)->Unit){
    OutlinedTextField(value=value,onValueChange=edit,label={Text(label)},singleLine=true,modifier=mod.fillMaxWidth(),
        visualTransformation=if(secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions=KeyboardOptions(keyboardType=if(secret) KeyboardType.Password else if(numeric) KeyboardType.Number else KeyboardType.Text))
}
@Composable fun Hint(s:String)=Txt(s,16,Muted,lines=10)
@Composable fun SwitchRow(name:String,value:Boolean,onHelp:(()->Unit)?=null,changed:(Boolean)->Unit){
    Row(verticalAlignment=Alignment.CenterVertically){
        Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
            Txt(name,18,White,true,Modifier.weight(1f,fill=false))
            if(onHelp!=null)IconButton(onClick=onHelp,modifier=Modifier.size(48.dp)){
                Glyph(Icons.Rounded.HelpOutline,Muted,22,"${name}说明")
            }
        }
        Switch(checked=value,onCheckedChange=changed)
    }
}
@Composable private fun ScreenDelayPicker(current:ScreenDelay,select:(ScreenDelay)->Unit){
    Txt("离开后自动息屏",18,White,true)
    Row(Modifier.fillMaxWidth().selectableGroup(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
        ScreenDelay.entries.forEach { delay ->
            val selected=current==delay
            Box(Modifier.weight(1f).heightIn(min=48.dp).clip(RoundedCornerShape(12.dp))
                .background(if(selected) Mint else BG)
                .selectable(selected=selected,role=Role.RadioButton){ if(!selected) select(delay) },
                contentAlignment=Alignment.Center){
                Txt(delay.label,16,if(selected) BG else White,true)
            }
        }
    }
}

@Composable internal fun SettingsPage(activity:MainActivity,showUpdate:(ReleaseInfo)->Unit,connected:()->Unit) {
    val app=activity.app
    val cfg by app.config.collectAsState()
    val sensor by app.cameraNote.collectAsState()
    val monitoring by app.monitoring.collectAsState()
    var draft by remember(cfg.printer) { mutableStateOf(cfg.printer) }
    var showConnectionHelp by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var discover by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<Printer?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var fallback by remember { mutableStateOf(false) }
    fun enterManual(){
        discover=false
        manual=true
        draft=Printer()
    }
    fun savePrinter(p:Printer){
        if(p.ready && app.save(app.config.value.copy(printer=p))){
            app.bambu.disconnect();app.bambu.connect(p);connected()
        }
    }
    LaunchedEffect(pending){
        val request=pending ?: return@LaunchedEffect
        try {
            val resolved=request.resolveSerial { PrinterDiscovery.at(it) }
            if(pending==request && app.foreground.value)savePrinter(resolved)
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){failure=e.explain()}
        finally{if(pending==request)pending=null}
    }
    var reset by remember { mutableStateOf(false) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){
        if(it){app.save(cfg.copy(detect=true));app.sensor()} else app.notice("未授权前摄，检测已关闭")
    }
    val admin=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){
        app.save(cfg.copy(lock=app.authorized))
    }
    SplitPage(first={
    Tile(Modifier.fillMaxWidth(),compact=true){
        Row(verticalAlignment=Alignment.CenterVertically){
            Row(Modifier.weight(1f),verticalAlignment=Alignment.CenterVertically){
                val showAddress=!manual && draft.ip.isNotBlank()
                Txt(if(showAddress)draft.ip else "连接打印机",if(showAddress)18 else 20,White,true,
                    Modifier.weight(1f,fill=false).basicMarquee())
                IconButton(onClick={showConnectionHelp=true},modifier=Modifier.size(48.dp)){
                    Glyph(Icons.Rounded.HelpOutline,Muted,22,"连接说明")
                }
            }
            if(manual) TextButton(onClick={draft=cfg.printer;manual=false;fallback=false}){Txt("返回",17,Mint,true)}
            else if(draft.ip.isNotBlank()) TextButton(onClick={discover=true}){Txt("更换",17,Mint,true)}
        }
        if(!manual && draft.ip.isBlank()){
            Txt("连接同一 Wi-Fi，选择打印机后填写访问码。",18,Muted,lines=3)
            Action("查找打印机",Icons.Rounded.Search,Modifier.fillMaxWidth(),filled=true){discover=true}
            Action("手动输入 IP",Icons.Rounded.Keyboard,Modifier.fillMaxWidth(),Blue){enterManual()}
        }else{
            if(manual){
                Field("打印机 IP",draft.ip){v->
                    val next=v.trim()
                    if(next!=draft.ip){
                        draft=Printer(ip=next)
                        fallback=false
                    }
                }
                if(fallback) Field("打印机序列号",draft.serial){draft=draft.copy(serial=it.trim().uppercase())}
            }
            Field("8 位访问码",draft.code,true){draft=draft.copy(code=it.trim())}
            Action("保存并连接",Icons.Rounded.Wifi,Modifier.fillMaxWidth(),enabled=if(fallback)draft.ready else draft.canIdentify,filled=true){
                if(draft.ready)savePrinter(draft) else pending=draft
            }
        }
        if(cfg.printer.ready && !manual){
            Row {
                TextButton(onClick={reset=true}){Txt("重置信任",16,Amber)}
                TextButton(onClick={
                    if(app.save(cfg.copy(printer=Printer())))draft=Printer()
                }){Txt("移除打印机",16,Red)}
            }
        }
    }
    UpdateCard(activity,showUpdate)
    if(showConnectionHelp)Sheet("连接说明",{showConnectionHelp=false}){
        Hint("在打印机的 WLAN 设置里查看 8 位访问码。首次连接请使用可信网络。")
    }
    if(discover) DiscoveryDialog({discover=false},{enterManual()}){ picked->
        draft=draft.select(picked)
        manual=false;fallback=false;discover=false
    }
    if(pending!=null)Sheet("正在识别打印机…",{pending=null}){
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick={pending=null}){Txt("取消",18,Mint)}
    }
    failure?.let { reason->
        Sheet("未能自动识别打印机",{failure=null}){
            Hint(reason)
            Action("重试",Icons.Rounded.Refresh,Modifier.fillMaxWidth(),filled=true){failure=null;pending=draft}
            TextButton(onClick={failure=null;manual=true;fallback=true}){Txt("手动补填序列号",17,Blue)}
        }
    }
    if(reset) AlertDialog(onDismissRequest={reset=false},title={Txt("重新信任打印机？",19,White,true)},
        text={Hint("仅在确认 IP 对应你的打印机且证书确实更换时重置。重连后将信任首次收到的证书。")},
        confirmButton={TextButton(onClick={reset=false;app.bambu.resetPins();app.bambu.connect(cfg.printer)}){Txt("重置并连接",14,Amber)}},
        dismissButton={TextButton(onClick={reset=false}){Txt("取消")}})
    }) {
    Tile(Modifier.fillMaxWidth()){
        var showPresenceHelp by remember { mutableStateOf(false) }
        SwitchRow("前摄人体检测",cfg.detect,onHelp={showPresenceHelp=true}){on->
            if(on && activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.CAMERA)
            else app.save(cfg.copy(detect=on))
        }
        ScreenDelayPicker(cfg.screenDelay){ app.save(app.config.value.copy(screenDelay=it)) }
        if(showPresenceHelp)Sheet("前摄人体检测说明",{showPresenceHelp=false}){
            Txt("前摄根据人体轮廓判断是否有人，无需露出完整面部。检测到人或触屏后重新计时。",18,White,lines=4)
            Txt("默认息屏时，屏幕全黑并降至最低亮度。靠近镜头或轻触屏幕即可唤醒。",18,White,lines=4)
            Txt("在后台和息屏时，前摄仍会检测人体并执行联动。画面只在本机分析，不保存、不上传。关闭检测即可停用前摄。",17,Muted,lines=6)
        }
        if(cfg.detect || app.authorized){
            Txt(sensor,14,Mint)
            if(cfg.detect && !app.sensorActive) TextButton(onClick={permission.launch(Manifest.permission.CAMERA)}) {Txt("重新授权并启动")}
            HorizontalDivider(color=Line)
            SwitchRow("离开后锁屏熄屏",app.authorized && cfg.lock){on->
                if(on && !app.authorized) {
                    runCatching {
                        admin.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,app.admin)
                            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,"仅在无人且无触控达到设定时长后锁定屏幕。"))
                    }.onFailure {app.notice("系统不支持设备管理锁屏")}
                } else {
                    if(!on && app.authorized) runCatching { app.policy.removeActiveAdmin(app.admin) }
                    app.save(cfg.copy(lock=on))
                }
            }
            Hint("选用系统熄屏需要设备管理权限。有密码时仍需手动解锁，部分手机熄屏后会停用相机或禁止唤醒。遇到这种情况请使用默认黑屏。关闭此选项可撤销管理权限。")
        }
    }
    if(cfg.printer.ready && !monitoring){
        Txt("后台监听未启动，请检查系统后台运行权限。",16,Amber,lines=3)
    }
    DesktopPanel(activity)
    WirelessPanel(activity)
    Hint("拓竹工作台  ${BuildConfig.VERSION_NAME}   ·   非官方应用\n如系统清理工作台，请允许后台运行，并在最近任务中锁定工作台。请在左侧「智能」中绑定米家或现有 Home Assistant。")
    }
}
