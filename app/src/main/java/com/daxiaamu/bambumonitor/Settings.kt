package com.daxiaamu.bambumonitor

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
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
@Composable fun SwitchRow(name:String,value:Boolean,changed:(Boolean)->Unit){
    Row(verticalAlignment=Alignment.CenterVertically){
        Txt(name,18,White,true,Modifier.weight(1f));Switch(checked=value,onCheckedChange=changed)
    }
}
@Composable fun SettingsPage(activity:MainActivity,connected:()->Unit) {
    val app=activity.app
    val cfg by app.config.collectAsState()
    val sensor by app.cameraNote.collectAsState()
    var draft by remember { mutableStateOf(cfg.printer) }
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
            Txt("连接 P1S",20,White,true,Modifier.weight(1f))
            if(manual) TextButton(onClick={draft=cfg.printer;manual=false;fallback=false}){Txt("返回",17,Mint,true)}
            else if(draft.ip.isNotBlank()) TextButton(onClick={discover=true}){Txt("更换打印机",17,Mint,true)}
        }
        if(!manual && draft.ip.isBlank()){
            Txt("手机和打印机连上同一 Wi-Fi，选中打印机后只需填写访问码。",18,Muted,lines=3)
            Spacer(Modifier.height(4.dp))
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
            }else{
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Glyph(Icons.Rounded.Print,Mint,24)
                    Txt(draft.ip,20,White,true)
                }
            }
            Field("8 位访问码",draft.code,true){draft=draft.copy(code=it.trim())}
            Action("保存并连接",Icons.Rounded.Wifi,Modifier.fillMaxWidth(),enabled=if(fallback)draft.ready else draft.canIdentify,filled=true){
                if(draft.ready)savePrinter(draft) else pending=draft
            }
        }
        Hint("在打印机的 WLAN 设置里查看访问码。首次连接请使用可信网络。")
        if(cfg.printer.ready && !manual){
            Row {
                TextButton(onClick={reset=true}){Txt("重置信任",16,Amber)}
                TextButton(onClick={
                    if(app.save(cfg.copy(printer=Printer())))draft=Printer()
                }){Txt("移除打印机",16,Red)}
            }
        }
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
        SwitchRow("前摄人在检测",cfg.detect){on->
            if(on && activity.checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED)
                permission.launch(Manifest.permission.CAMERA)
            else app.save(cfg.copy(detect=on))
        }
        Hint("识别人脸后亮屏，离开 30 秒后全黑并降至最低亮度。轻触可唤醒。只在本机分析，不保存或上传前摄画面。")
        if(cfg.detect || app.authorized){
            Txt(sensor,14,Mint)
            if(cfg.detect && !app.sensorActive) TextButton(onClick={permission.launch(Manifest.permission.CAMERA)}) {Txt("重新授权并启动")}
            HorizontalDivider(color=Line)
            SwitchRow("离开后锁屏熄屏",app.authorized && cfg.lock){on->
                if(on && !app.authorized) {
                    runCatching {
                        admin.launch(Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN,app.admin)
                            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,"只用于人离开 30 秒后锁定屏幕。"))
                    }.onFailure {app.notice("系统不支持设备管理锁屏")}
                } else {
                    if(!on && app.authorized) runCatching { app.policy.removeActiveAdmin(app.admin) }
                    app.save(cfg.copy(lock=on))
                }
            }
            Hint("选用系统熄屏需要设备管理权限。有密码时仍需手动解锁，部分手机熄屏后会停用相机或禁止唤醒。遇到这种情况请使用默认黑屏。关闭此选项可撤销管理权限。")
        }
    }
    WirelessPanel(activity)
    Hint("拓竹工作台  1.4.3   ·   非官方应用\n工作台需常驻前台。离开应用会暂停连接与联动。请在左侧「米家」中绑定米家或现有 Home Assistant。")
    }
}
