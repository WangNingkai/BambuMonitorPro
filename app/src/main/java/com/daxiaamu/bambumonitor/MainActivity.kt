package com.daxiaamu.bambumonitor

import android.os.Bundle
import kotlinx.coroutines.launch
import android.view.MotionEvent
import android.view.WindowManager

import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity:ComponentActivity(){
    val app get()=application as PanelApp
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent { MaterialTheme(colorScheme=PanelColors) {
            val black by app.black.collectAsState()
            LaunchedEffect(black){
                window.attributes=window.attributes.apply{screenBrightness=if(black) 0f else -1f}
                val bars=WindowCompat.getInsetsController(window,window.decorView)
                bars.systemBarsBehavior=WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
            }
            Box(Modifier.fillMaxSize().background(BG)){
                Workbench(this@MainActivity,black)
                if(black) Box(Modifier.fillMaxSize().background(Color.Black))
            }
        } }
    }
    private var consume=false
    override fun dispatchTouchEvent(ev:MotionEvent):Boolean {
        if(ev.actionMasked==MotionEvent.ACTION_DOWN){consume=app.black.value;app.touch()}
        return consume || super.dispatchTouchEvent(ev)
    }
    override fun onStart(){super.onStart();app.resumePanel()}
    override fun onStop(){app.leavePanel();super.onStop()}
}

val sample=Report("RUNNING","螺旋花瓶 · Spiral Vase",68,48,314,460,219.8,220,55.2,55,true,2,
    listOf(Spool(0,"PLA","61E4B0",68),Spool(1,"PETG","EEB164",45),Spool(2,"ABS","E5ECF5",81),Spool(3,"PLA","718ADD",36)),0,wifi="-48 dBm",homeBits=7,amsState=0,fans=listOf(80,60,30))

@Composable fun Workbench(activity:MainActivity,black:Boolean){
    val app=activity.app
    val cfg by app.config.collectAsState()
    val link by app.bambu.status.collectAsState()
    val sensor by app.cameraNote.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var demo by rememberSaveable { mutableStateOf(false) }
    var mock by remember { mutableStateOf(sample) }
    val report=if(demo) mock else link.report
    val online=demo || link.online
    val send:(String,String)->Unit={cmd,arg->
        if(!demo) app.command(cmd,arg) else mock=when(cmd){
            "pause"->mock.copy(state="PAUSE")
            "resume"->mock.copy(state="RUNNING")
            "stop"->mock.copy(state="IDLE")
            "ledctrl"->mock.copy(light=arg=="on")
            "print_speed"->mock.copy(speed=arg.toInt())
            else->mock
        }
    }

    val operate:(Manual)->Unit={action->
        if(demo){
            mock=when(action){
                is Manual.Fan->mock.copy(fans=mock.fans.toMutableList().apply{set(action.channel-1,action.percent)})
                is Manual.Change->mock.copy(tray=action.to)
                is Manual.Heat->if(action.bed)mock.copy(bedTarget=action.target,bed=action.target.toDouble())
                    else mock.copy(nozzleTarget=action.target,nozzle=action.target.toDouble())
                Manual.Home->mock.copy(homeBits=7)
                else->mock
            }
            app.notice("演示 · ${action.label}")
        }else app.scope.launch{
            try{app.bambu.operate(action);app.notice("已发送 · ${action.label}")}
            catch(e:Exception){app.notice(if(e is DeviceError)e.detail else "发送异常，请核对设备状态，勿重复操作")}
        }
    }
    val foreground by app.foreground.collectAsState()
    val stream=foreground && !black && !demo && cfg.printer.ready && (tab==0 || tab==1)
    DisposableEffect(stream,cfg.printer){
        app.bambu.camera(stream)
        onDispose { app.bambu.camera(false) }
    }
    BackHandler(tab!=0 || demo){ if(tab!=0)tab=0 else demo=false }
    val go:(Int)->Unit={ next->if(next==3) demo=false;tab=next }
    var fans by remember(tab,demo){mutableStateOf(false)}
    LaunchedEffect(foreground,black){if(!foreground || black)fans=false}
    if(fans)FanSheet(report,demo,link,app,{fans=false},operate)
    val mockSwitches=remember(demo){mutableStateMapOf("工作灯" to true,"排风扇" to false)}
    Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()){
        if(tab==1) CameraPanel(app,report,online,demo,true,Modifier.fillMaxSize(),send,go)
        else Row(Modifier.fillMaxSize()){
            SideRail(tab,go)
            Column(Modifier.weight(1f)){
                StatusLine(tab,report,online,demo,if(cfg.detect) sensor else "",go,send,{fans=true}){demo=false;tab=0}
                key(tab,demo) {
                    when(tab){
                        0-> Dashboard(app,report,online,link.message,demo,mockSwitches,send,go){mock=sample;demo=true}
                        2-> if(demo) Column(Modifier.padding(12.dp)){
                            DeviceStrip(app,true,mockSwitches,110.dp){}
                        } else DevicesPage(app)
                        3-> SettingsPage(activity){tab=0}
                        6-> CardPage(app,link,report,demo,foreground && !black){plan->
                            if(demo)mock=sample.copy(name=plan.item.name,progress=0,layer=1)
                            tab=0
                        }
                        4,5-> Controls(app,tab,report,link,demo,foreground && !black,operate)
                    }
                }
            }
        }
    }
}

@Composable fun PrintControls(r:Report,send:(String,String)->Unit){
    var stop by remember{mutableStateOf(false)}
    var speed by remember{mutableStateOf(false)}
    val levels=listOf("静音","标准","运动","狂暴")
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        val paused=r.state=="PAUSE"
        val mod=Modifier.weight(1f).heightIn(min=54.dp)
        Action(if(paused)"继续" else "暂停",if(paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,mod,
            enabled=paused||r.state=="RUNNING",filled=true){send(if(paused)"resume" else "pause","")}
        Action("停止",Icons.Rounded.Stop,mod,Red,r.printing){stop=true}
        Action(levels.getOrNull((r.speed?:0)-1)?:"速度",Icons.Rounded.Speed,mod,White,r.state=="RUNNING"){speed=true}
    }
    if(stop) AlertDialog(onDismissRequest={stop=false},title={Txt("停止打印？",23,White,true)},
        text={Txt("当前任务将终止，无法从暂停位置继续。",18,Muted,lines=3)},
        confirmButton={TextButton(onClick={stop=false;send("stop","")}){Txt("确认停止",19,Red)}},
        dismissButton={TextButton(onClick={stop=false}){Txt("取消",18)}})
    if(speed) AlertDialog(onDismissRequest={speed=false},title={Txt("打印速度",20,White,true)},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){levels.forEachIndexed { i,s->
            Action(s+"   "+listOf("50%","100%","124%","166%")[i],Icons.Rounded.Speed,Modifier.fillMaxWidth(),if(r.speed==i+1) Mint else White){
                speed=false;send("print_speed",(i+1).toString())
            }
        }}},confirmButton={TextButton(onClick={speed=false}){Txt("取消",18)}})
}
