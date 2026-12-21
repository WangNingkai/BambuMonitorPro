package com.daxiaamu.bambumonitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.MotionEvent
import android.os.SystemClock
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w860dp-h412dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandscapeTest {
    @Test fun preview()=render(2580,1236,"")

}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w640dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompactTest {
    @Test fun compactPhone()=render(1280,720,"compact-")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w1200dp-h760dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TabletTest {
    @Test fun tablet()=render(2400,1520,"tablet-")
}

// OnePlus 8T with the camera cutout on the right (2400 - 103 usable pixels).
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w766dp-h360dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnePlusTest {
    @Test fun phonePanel()=render(2297,1080,"8t-")
}

// Find X9 Pro at 480 dpi with the 120px cutout inset excluded.
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w745dp-h360dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FindX9Test {
    @Test fun jobPanel()=render(2234,1080,"x9-")
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[36],qualifiers="zh-rCN-w766dp-h360dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UpdatePanelTest {
    @Test fun panelUpdate()=render(2297,1080,"update-")
}

private fun render(w:Int,h:Int,prefix:String) {
        val app=org.robolectric.RuntimeEnvironment.getApplication() as PanelApp
        shadowOf(app.getSystemService(android.net.ConnectivityManager::class.java)).setActiveNetworkInfo(null)
        if(prefix=="update-"){
            val prefs=app.getSharedPreferences("github_updates",0)
            runBlocking {
                val raw=exampleUpdate()+"\n"
                val pointer=Pointer(parseRelease(raw,"stable").revision,raw.toByteArray().sha256())
                prefs.edit().putString("stable",raw+"    ").commit()
                repeat(2){
                    val reload=PanelUpdates(app,this){_,previous->check(previous==pointer);raw}
                    check(reload.check(true).isSuccess)
                    check(prefs.getString("stable",null)==encodeManifest(raw))
                }
                prefs.edit().clear().commit()
                var requests=0
                val gate=CompletableDeferred<Unit>()
                val client=PanelUpdates(app,this){_,_-> requests++;gate.await();exampleUpdate() }
                val auto=async{client.check(false)}
                val user=async{client.check(true)}
                yield()
                gate.complete(Unit)
                val info=auto.await().getOrThrow()!!
                check(user.await().getOrThrow()==info && requests==1)
                client.read(info)
                check(!client.state.value.unread && client.check(true).getOrThrow()==info && requests==2)
                check(!PanelUpdates(app,this).state.value.unread)
                prefs.edit().clear().commit()
            }
            prefs.edit().putString("stable",exampleUpdate()).commit()
        }
        if(prefix=="x9-")app.getSharedPreferences("monitor_page",0).edit().putString("last","PRINTER").commit()
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity=controller.get()
        val view=activity.window.decorView
        if(prefix=="8t-"){
            val stale=Any()
            activity.app.resumePanel(stale)
            activity.app.resumePanel(activity.session)
            activity.app.leavePanel(stale)
            check(activity.app.panelOwner.value===activity.session && activity.app.foreground.value)
        }
        fun frame(name:String):Bitmap {
            shadowOf(Looper.getMainLooper()).idleFor(800,TimeUnit.MILLISECONDS)
            view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            view.layout(0,0,w,h)
            shadowOf(Looper.getMainLooper()).idleFor(150,TimeUnit.MILLISECONDS)
            view.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY))
            view.layout(0,0,w,h)
            val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            val file=File("build/preview/$prefix$name.png")
            file.parentFile!!.mkdirs()
            file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}
            return bitmap
        }
        check(activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        frame("start")
        val root=(activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as ViewRootForTest
        fun composeRoot(v:View):ViewRootForTest? {
            if(v is ViewRootForTest)return v
            if(v is android.view.ViewGroup)for(i in 0 until v.childCount){
                composeRoot(v.getChildAt(i))?.let{return it}
            }
            return null
        }
        fun nodes(node:SemanticsNode):List<SemanticsNode> = listOf(node)+node.children.flatMap{nodes(it)}
        fun click(text:String){
            val target=nodes(root.semanticsOwner.rootSemanticsNode).first {
                it.config.getOrNull(SemanticsActions.OnClick)!=null && (it.config.getOrNull(SemanticsProperties.Text)?.any { s->s.text==text }==true ||
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text)==true)
            }
            check(target.config[SemanticsActions.OnClick].action!!.invoke())
            view.requestLayout()
            view.invalidate()
        }
        fun hasText(text:String)=nodes(root.semanticsOwner.rootSemanticsNode).any{
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==text}==true
        }
        fun checkUpdateRow(label:String){
            val all=nodes(root.semanticsOwner.rootSemanticsNode)
            val update=all.single{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true &&
                it.config.contains(SemanticsActions.OnClick)}.boundsInRoot
            val connection=all.first{it.config.getOrNull(SemanticsProperties.Text)?.any{s->
                s.text=="保存并连接" || s.text=="手动输入 IP"}==true}.boundsInRoot
            check(update.top>=connection.bottom && update.height>=48*activity.resources.displayMetrics.density &&
                update.bottom<=h){"$label $update w=$w h=$h"}
        }
        fun checkRail(active:String){
            val all=nodes(root.semanticsOwner.rootSemanticsNode)
            check(all.none{it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("文件")==true &&
                it.config.contains(SemanticsProperties.Selected)})
            for(label in listOf("首页","耗材","设备","智能","设置")){
                check(!hasText(label))
                val button=all.single{
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true &&
                        it.config.getOrNull(SemanticsActions.OnClick)!=null
                }
                check(button.config.getOrNull(SemanticsProperties.Selected)==(active==label))
                val bounds=button.boundsInRoot
                check(bounds.width>0 && bounds.height>0 && bounds.bottom<=h && bounds.left>=0)
            }
        }
        fun checkPage(label:String){
            check(listOf("3D 模拟","机内实况","设备外观","切片预览").none{hasText(it)})
            check(nodes(root.semanticsOwner.rootSemanticsNode).any{
                it.config.getOrNull(SemanticsProperties.TestTag)==label
            })
        }
        fun badge(label:String)=nodes(root.semanticsOwner.rootSemanticsNode).any{
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true
        }
        fun openLiveFromHome(){
            check(!badge("实时画面"))
            click("首页");frame("live-home")
            repeat(2){
                if(nodes(root.semanticsOwner.rootSemanticsNode).none{
                    it.config.getOrNull(SemanticsProperties.TestTag)=="机内实况"
                }){
                    click("下一画面");frame("live-next-$it")
                }
            }
            checkPage("机内实况")
            click("放大画面")
        }
        check(!badge("实时画面"))
        if(prefix=="update-"){
            val saved=app.config.value
            app.config.value=saved.copy(detect=true)
            app.cameraNote.value="有人"
            frame("presence-update")
            check(badge("有人") && !hasText("有人") && !badge("实时画面"))
            app.config.value=saved
            app.cameraNote.value="未启用"
            check(hasText("有更新") && badge("首页有未读更新") && badge("设置有未读更新"))
            check(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing!=true)
            click("有更新");frame("update-settings")
            checkUpdateRow("发现更新 v1.5.0")
            check(badge("更新详情未读") && badge("设置有未读更新"))
            click("发现更新 v1.5.0");frame("update-read");check(!badge("实时画面"))
            check(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.isShowing!=true)
            check(!badge("更新详情未读") && !badge("设置有未读更新"))
            check(!hasText("忽略") && !hasText("跳过此版本") && hasText("下载安装"))
            check(!PanelUpdates(app,app.scope).state.value.unread)
            click("返回设置");frame("update-return")
            click("首页");frame("after-update")
            check(hasText("有更新") && !badge("首页有未读更新"))
            controller.pause().stop().destroy()
            return
        }
        click("智能");frame("devices");checkRail("智能");check(!badge("实时画面"))
        check(hasText("添加设备") && hasText("添加") && !hasText("扫码连接米家"))
        val devices=listOf(
            Device(name="工作灯",route=Route.HA,rule=Rule.PERSON),
            Device(name="排风扇",route=Route.MI,rule=Rule.AMS,materials="ABS,ASA,PC,PA,PA-CF,PETG-CF,ABS-GF",delayMin=15),
            Device(name="照明灯带",route=Route.LAN),
            Device(name="辅助排风",route=Route.MI)
        )
        val original=activity.app.config.value
        activity.app.readings.value=devices.mapIndexed{i,d->d.key to Reading(i%2==0,busy=true,note="")}.toMap()
        activity.app.config.value=original.copy(devices=devices)
        frame("smart")
        check(!hasText("添加设备") && hasText("添加") && hasText("工作灯") && hasText("排风扇"))
        val smart=nodes(root.semanticsOwner.rootSemanticsNode)
        check(smart.any{(it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.maxValue?.invoke()?:0f)>0f})
        if(prefix=="8t-"){
            val overflow=smart.first{(it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.maxValue?.invoke()?:0f)>0f}
            val range=overflow.config[SemanticsProperties.HorizontalScrollAxisRange]
            check(overflow.config[SemanticsActions.ScrollBy].action!!.invoke(range.maxValue(),0f))
            frame("smart-scroll")
            check(range.value()>0f)
            click("添加")
            shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS)
            val sheet=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            check(sheet.isShowing)
            (sheet as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
            shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS)
            check(!sheet.isShowing)
        }
        val meters=listOf(Device(name="打印间",route=Route.MI,model="miaomiaoce.sensor_ht.t2",id="m1"),
            Device(name="干燥箱",route=Route.MI,model="xiaomi.sensor_ht.mini",id="m2"))
        activity.app.readings.value=activity.app.readings.value+meters.mapIndexed{i,d->
            d.key to Reading(busy=true,note="",climate=Climate(23.5+i,42.0-i*25))
        }
        activity.app.config.value=original.copy(devices=meters+devices.take(2))
        click("首页")
        frame("home-climate")
        check(hasText("23.5°C   42%"))
        fun shortcut(label:String)=nodes(root.semanticsOwner.rootSemanticsNode).first{
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true &&
                it.config.contains(SemanticsActions.OnClick)
        }.boundsInRoot
        val first=shortcut("打印间")
        val second=shortcut("干燥箱")
        val third=shortcut("工作灯")
        val fourth=shortcut("排风扇")
        check(first.right<second.left && second.right<third.left && third.right<fourth.left &&
            first.width==second.width && first.width==third.width &&
            fourth.width/first.width in .08f.. .32f){"$prefix $first $second $third $fourth"}
        val reading=nodes(root.semanticsOwner.unmergedRootSemanticsNode).first{
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="23.5°C   42%"}==true
        }
        val measured=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        check(reading.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(measured))
        check(!measured.single().hasVisualOverflow && measured.single().size.width<=reading.boundsInRoot.width+1f){
            "$prefix clipped temperature or humidity"
        }
        click("智能")
        frame("climate")
        check(hasText("23.5°C") && hasText("42%") && hasText("打印间"))
        check(!hasText("联动") && !hasText("温湿度联动"))
        if(prefix=="x9-"){
            val rack=Rack.P3C
            val spools=listOf("EE733B","212633","F1F1EC","323438","F1F1EC").mapIndexed{i,color->
                Spool(rack.base+i,"PLA",color,70)
            }
            val job=sample.copy(name="螺纹口转接",kind=null,rack=rack,slots=spools,tray=rack.base,
                progress=0,left=189,layer=0,layers=178,nozzle=193.0,bed=53.0,chamberTemp=26.0)
            app.config.value=app.config.value.copy(printer=Printer("192.168.1.2","331000000000","testtest"))
            app.bambu.status.value=Link(job,online=true,at=now())
            click("首页");frame("p3c")
            checkPage("设备外观")
            check(hasText("P3C") && hasText(job.name) && hasText("3h 9m") && hasText("0 / 178"))
            val controls=nodes(root.semanticsOwner.rootSemanticsNode)
            val density=activity.resources.displayMetrics.density
            val track=controls.single{it.config.contains(SemanticsProperties.ProgressBarRangeInfo)}
            check(kotlin.math.abs(track.boundsInRoot.height-3*density)<1f)
            for(action in listOf("暂停","停止","标准","下一画面","上一画面","放大画面","腔灯")){
                val box=controls.single{it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(action)==true}.boundsInRoot
                check(box.width>=48*density && box.height>=48*density){"$action $box"}
            }
            app.bambu.status.value=Link(job.copy(progress=68,layer=121,left=60,nozzle=220.0,bed=55.0),online=true,at=now())
            frame("running")
            check(hasText("68%") && hasText("121 / 178"))
            app.config.value=original
            controller.pause().stop().destroy()
            return
        }
        click("首页")
        activity.app.config.value=original
        activity.app.readings.value=emptyMap()
        frame("before-demo")
        check(!badge("实时画面"))
        if(prefix=="8t-" || prefix=="compact-"){
            val previous=app.cameraNote.value
            app.config.value=original.copy(detect=true)
            val states=listOf("有人","无人","检测中","正在启动前摄","缺少相机权限","前摄无画面，联动已暂停")
            states.forEachIndexed{index,note->
                app.cameraNote.value=note
                frame("presence-$index")
                check(badge(note) && !hasText(note) && !badge("实时画面"))
            }
            app.config.value=original
            frame("presence-disabled")
            check(states.none{badge(it)})
            app.cameraNote.value=previous
        }
        // Robolectric has no Android Filament JNI or EGL context. Exercise the
        // unsupported-device state here, and run GrilleProbe for real GPU frames.
        fun waitModel(){
            repeat(30){
                if(it%5==0) frame("loading-model")
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS)
                if(hasText("当前无法显示 3D 预览")){
                    check(!hasText("3D") && !hasText("拖动旋转 · 双指缩放"))
                    return
                }
                if(nodes(root.semanticsOwner.rootSemanticsNode).any{
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("三维打印模型")==true})return
                Thread.sleep(100)
            }
            error("3D preview missing " + activity.app.foreground.value + nodes(root.semanticsOwner.rootSemanticsNode).flatMap{
                listOfNotNull(it.config.getOrNull(SemanticsProperties.Text),it.config.getOrNull(SemanticsProperties.ContentDescription))
            })
        }
        click("查看演示");waitModel();val homeFrame=frame("demo");checkRail("首页");checkPage("3D 模拟")
        if(prefix=="8t-"){
            click("智能");frame("sort-start")
            val lamp=shortcut("工作灯").center
            val fan=shortcut("排风扇").center
            val meter=shortcut("打印间").center
            fun drag(cancel:Boolean){
                val start=SystemClock.uptimeMillis()
                fun touch(action:Int,at:androidx.compose.ui.geometry.Offset){
                    val event=MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,at.x,at.y,0)
                    event.source=android.view.InputDevice.SOURCE_TOUCHSCREEN
                    (root as View).dispatchTouchEvent(event)
                    event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN,lamp)
                // Allow Compose's timeout and Robolectric's looper to advance together.
                repeat(9){
                    shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS)
                    Thread.sleep(100)
                }
                touch(MotionEvent.ACTION_MOVE,fan)
                shadowOf(Looper.getMainLooper()).idleFor(300,TimeUnit.MILLISECONDS)
                touch(MotionEvent.ACTION_MOVE,meter)
                frame("sort-drag")
                touch(if(cancel)MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP,meter)
                frame(if(cancel)"sort-cancel" else "sort-done")
            }
            drag(true)
            check(shortcut("工作灯").center==lamp)
            drag(false)
            check(shortcut("排风扇").center==lamp && shortcut("打印间").center==fan && shortcut("工作灯").center==meter)
            check(hasText("已开") && hasText("已关"))
            click("首页");frame("sort-home")
            check(shortcut("排风扇").left<shortcut("打印间").left && shortcut("打印间").left<shortcut("工作灯").left)
            check(shortcut("工作灯").width==shortcut("打印间").width)
        }
        val density=activity.resources.displayMetrics.density
        val speeds=mapOf("静音" to "50%","标准" to "100%","运动" to "124%","狂暴" to "166%")
        fun checkSpeedButton(current:String,enabled:Boolean=true){
            val button=nodes(root.semanticsOwner.rootSemanticsNode).single{
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(current)==true
            }
            val percent=speeds.getValue(current)
            check(button.config[SemanticsProperties.Text].single().text==percent)
            check(button.config.contains(SemanticsProperties.Disabled)!=enabled)
            val text=nodes(root.semanticsOwner.unmergedRootSemanticsNode).single{
                it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==percent}==true
            }
            val layout=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            check(text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
            check(!layout.first().hasVisualOverflow && text.boundsInRoot.height>0 && text.boundsInRoot.right<=button.boundsInRoot.right){
                "$prefix clipped speed $percent"
            }
        }
        fun checkSpeed(current:String,pick:String?){
            checkSpeedButton(current)
            click(current)
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            check(dialog.isShowing)
            val owner=checkNotNull(composeRoot(dialog.window!!.decorView))
            val panel=owner as View
            fun layout(height:Int){
                panel.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.AT_MOST))
                panel.layout(0,0,panel.measuredWidth,panel.measuredHeight)
            }
            layout(h)
            val content=nodes(owner.semanticsOwner.rootSemanticsNode)
            val options=content.filter{it.config.contains(SemanticsProperties.Selected)}
            check(options.size==4)
            fun option(label:String)=options.single{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true}
            speeds.forEach{(name,percent)->
                val item=option(name)
                check(item.config[SemanticsProperties.Selected]==(name==current))
                check(item.config[SemanticsProperties.Text].any{it.text==percent})
                val box=item.boundsInRoot
                check(box.height>=48*density && box.bottom<=h && box.right<=w){"$prefix $name $box"}
            }
            check(option("静音").boundsInRoot.right<=option("标准").boundsInRoot.left)
            check(option("标准").boundsInRoot.bottom<=option("狂暴").boundsInRoot.top)
            val close=content.single{it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("关闭")==true}
            check(close.boundsInRoot.height>0 && close.boundsInRoot.right<=panel.width && close.config.contains(SemanticsActions.OnClick))
            fun capture(suffix:String):Bitmap {
                val shot=Bitmap.createBitmap(panel.width,panel.height,Bitmap.Config.ARGB_8888)
                panel.draw(Canvas(shot))
                File("build/preview/${prefix}speed$suffix.png").outputStream().use{shot.compress(Bitmap.CompressFormat.PNG,100,it)}
                return shot
            }
            if(current=="标准" && pick!=null)capture("").recycle()
            if(pick==null){
                val full=capture("")
                val shortHeight=(180*density).toInt()
                val window=dialog.window!!
                window.setLayout(w,shortHeight)
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS)
                layout(shortHeight)
                val scroll=nodes(owner.semanticsOwner.rootSemanticsNode).first{it.config.contains(SemanticsProperties.VerticalScrollAxisRange)}
                val range=scroll.config[SemanticsProperties.VerticalScrollAxisRange]
                check(range.maxValue()>0f)
                check(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f,range.maxValue()))
                shadowOf(Looper.getMainLooper()).idleFor(500,TimeUnit.MILLISECONDS)
                layout(shortHeight)
                val scrolled=capture("-scroll")
                check(range.value()==range.maxValue() && range.value()>0f)
                // Compare the full bottom row with the unclipped dialog after scrolling.
                check(scrolled.height==shortHeight)
                val rowHeight=(88*density).toInt() // 56dp buttons, 18dp inset, 14dp margin
                fun bottomRow(image:Bitmap)=IntArray(image.width*rowHeight).also {
                    image.getPixels(it,0,image.width,0,image.height-rowHeight,image.width,rowHeight)
                    image.recycle()
                }
                val actual=bottomRow(scrolled)
                val expected=bottomRow(full)
                // Rounded corners can differ by a few anti-aliased pixels at a new Y offset.
                check(actual.size==expected.size && actual.indices.count{actual[it]!=expected[it]}<actual.size/1000) {
                    "Bottom speed row clipped after scroll"
                }
                window.setLayout(w,h)
                shadowOf(Looper.getMainLooper()).idleFor(100,TimeUnit.MILLISECONDS)
                layout(h)
            }
            val target=if(pick==null)nodes(owner.semanticsOwner.rootSemanticsNode).single{
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("关闭")==true
            } else option(pick)
            check(target.config[SemanticsActions.OnClick].action!!.invoke())
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            check(!dialog.isShowing && badge(pick?:current))
        }
        checkSpeed("标准","狂暴")
        frame("speed-home")
        checkSpeed("狂暴","标准")
        if(prefix=="8t-"){
            frame("speed-standard")
            checkSpeed("标准","静音")
            frame("speed-silent")
            checkSpeed("静音","运动")
            frame("speed-sport")
            checkSpeed("运动","标准")
            frame("speed-restored")
            checkSpeed("标准",null)
        }
        val railRight=nodes(root.semanticsOwner.rootSemanticsNode).single{
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("首页")==true &&
                it.config.contains(SemanticsProperties.Selected)
        }.boundsInRoot.right.toInt()
        // Compare visible ink, not the padded touch target. The fullscreen pane has no rail.
        fun headerInk(bitmap:Bitmap,start:Int):Pair<Int,Float>{
            var left=w
            var top=h
            var bottom=0
            for(y in 0 until (44*density).toInt())for(x in start until start+(39*density).toInt()){
                val pixel=bitmap.getPixel(x,y)
                if(android.graphics.Color.red(pixel)>198 && android.graphics.Color.blue(pixel)>198){
                    left=minOf(left,x);top=minOf(top,y);bottom=maxOf(bottom,y)
                }
            }
            check(left<w)
            return (left-start) to (top+bottom)/2f
        }
        val heading=headerInk(homeFrame,railRight)
        fun checkBackPosition(bitmap:Bitmap,start:Int=railRight){
            val arrow=headerInk(bitmap,start)
            check(kotlin.math.abs(arrow.first-heading.first)<=density &&
                kotlin.math.abs(arrow.second-heading.second)<=density){"$prefix P1S $heading arrow $arrow"}
        }
        check(!hasText(sample.wifi) && hasText("打印中"))
        check(hasText("314 / 460") && !hasText("314 / 460 层"))
        val labels=nodes(root.semanticsOwner.unmergedRootSemanticsNode)
        for(label in listOf("喷嘴","热床","腔温","AMS")){
            val node=labels.first{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true}
            val layout=mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            check(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
            check(!layout.first().isLineEllipsized(0)){"$prefix truncated $label"}
        }
        check(!hasText("26°"))
        val snapshot=nodes(root.semanticsOwner.rootSemanticsNode)
        for (label in listOf("暂停","工作灯","排风扇","AMS","热床","喷嘴","腔温","38°","PLA","68%")){
            val bounds=snapshot.firstOrNull{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true ||
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label)==true}?.boundsInRoot
                ?: error("missing $label ($prefix) " + snapshot.mapNotNull{it.config.getOrNull(SemanticsProperties.Text)})
            check(bounds.height>0 && bounds.width>0 && bounds.right<=w && bounds.bottom<=h){"不可见 $label ($prefix)"}
        }
        if(prefix=="8t-"){
            fun checkArt(label:String){
                check(nodes(root.semanticsOwner.rootSemanticsNode).any{
                    it.config.getOrNull(SemanticsProperties.StateDescription)==label &&
                        it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("P1S 与 AMS 外观")==true
                })
            }
            fun checkFullscreen(){
                val actions=nodes(root.semanticsOwner.rootSemanticsNode).filter{
                    it.config.getOrNull(SemanticsActions.OnClick)!=null
                }
                val back=actions.single{
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("返回工作台")==true
                }.boundsInRoot
                check(back.left>=0 && back.top>=0 && back.right<w*.2f && back.bottom<h*.25f)
                check(actions.none{it.boundsInRoot.width>w*.8f && it.boundsInRoot.height>h*.8f})
            }
            click("放大画面");waitModel();checkBackPosition(frame("model-full"),0);checkFullscreen();checkPage("3D 模拟")
            if(!hasText("当前无法显示 3D 预览"))check(hasText("拖动旋转 · 双指缩放"))
            click("返回工作台");waitModel();frame("model-return")
            check(!hasText("暂停") && !hasText("标准") && !hasText("停止"))
            click("下一画面");frame("demo-camera");checkPage("机内实况")
            click("放大画面");frame("camera-full");checkFullscreen();checkPage("机内实况")
            click("返回工作台");frame("camera-return");checkPage("机内实况")
            click("下一画面");frame("demo-art");checkPage("设备外观")
            click("下一画面");waitModel();frame("demo-cycle");checkPage("3D 模拟")
            click("上一画面");frame("demo-art")
            checkArt("腔灯已开")
            click("放大画面");val lit=frame("printer-on");checkArt("腔灯已开");checkFullscreen();checkPage("设备外观")
            click("腔灯");frame("printer-transition");checkArt("腔灯已关")
            click("返回工作台");frame("demo-off");checkArt("腔灯已关")
            click("放大画面");val dark=frame("printer-off");checkArt("腔灯已关")
            fun gain(x:Int,y:Int):Int{
                val scale=h*.92f/1350
                val px=(w*.5f+(x-466)*scale).toInt()
                val py=(h*.5f+(y-675)*scale).toInt()
                return android.graphics.Color.green(lit.getPixel(px,py))-android.graphics.Color.green(dark.getPixel(px,py))
            }
            check(gain(157,675)>50 && gain(335,880)>20 && gain(330,1090)>20)
            // The fan hub, recessed intake and back-left seam must remain distinct.
            // A uniform boost in exposure passes the lamp test but loses these details.
            check(gain(206,895)-gain(247,894)>35)
            check(gain(314,955)-gain(278,960)>22)
            check(gain(274,955)-gain(278,960)>20)
            check(gain(735,805)==0 && gain(370,122)==0 && gain(606,897)==0)
            lit.recycle();dark.recycle()
            click("腔灯");frame("printer-relit");checkArt("腔灯已开")
            click("返回工作台");frame("demo-relit");checkArt("腔灯已开")
        }
        fun machine(){
            click("设备");frame("machine")
            val all=nodes(root.semanticsOwner.rootSemanticsNode)
            for(name in listOf("风扇","X+","X−","Y+","Y−","回零","床升","床降","挤出","回抽","进料","退料","热床","喷嘴")){
                val rect=all.first { it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==name}==true }.boundsInRoot
                check(rect.height>0 && rect.width>0 && rect.right<=w && rect.bottom<=h){"不可见 $name $rect"}
            }
            check(all.any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("腔灯")==true })
            click("腔灯");frame("lamp-off")
            check(nodes(root.semanticsOwner.rootSemanticsNode).any {
                it.config.getOrNull(SemanticsProperties.ToggleableState)==androidx.compose.ui.state.ToggleableState.Off
            })
            click("腔灯");frame("lamp-on")
        }
        val filesButton=nodes(root.semanticsOwner.rootSemanticsNode).single{
            it.config.getOrNull(SemanticsActions.OnClick)!=null &&
                it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="文件"}==true
        }
        check(filesButton.boundsInRoot.top<h*.15f && filesButton.boundsInRoot.left>w*.45f)
        click("文件");checkBackPosition(frame("file-root"));checkRail("首页");check(!badge("实时画面"))
        val fileHeader=nodes(root.semanticsOwner.rootSemanticsNode)
        val backArrow=fileHeader.single{
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("返回首页")==true &&
                it.config.contains(SemanticsActions.OnClick)
        }.boundsInRoot
        val fileTitle=fileHeader.first{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="机内文件"}==true}.boundsInRoot
        check(backArrow.right<=fileTitle.left && backArrow.center.y in fileTitle.top..fileTitle.bottom)
        check(hasText("机内文件") && !hasText("文件"))
        click("缓存 / cache");checkBackPosition(frame("file-cache"))
        check(hasText("存储卡/cache"))
        click("返回目录");frame("file-root-return")
        check(hasText("存储卡"))
        click("返回首页");frame("file-home");checkRail("首页")
        check(hasText("文件") && !hasText("机内文件"))
        if(prefix.isNotEmpty() && prefix!="8t-"){
            machine()
            click("退出演示");frame("exit")
            click("设置");frame("settings");check(!badge("实时画面"))
            checkUpdateRow("检查更新")
            controller.pause().stop().destroy()
            return
        }
        click("暂停");frame("paused");checkSpeedButton("标准",enabled=false)
        click("继续");frame("resumed");checkSpeedButton("标准")
        click("文件");frame("files")
        check(hasText("3 个文件") && hasText("搜索"))
        click("折叠支架.gcode.3mf");waitModel();checkBackPosition(frame("plate"))
        click("下一盘");waitModel();frame("plate2")
        check(nodes(root.semanticsOwner.rootSemanticsNode).any{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="第 2 盘"}==true})
        activity.onBackPressedDispatcher.onBackPressed();frame("return-files")
        check(hasText("折叠支架.gcode.3mf") && !hasText("正在读取目录…"))
        click("耗材");frame("ams");check(!badge("实时画面"))
        check(hasText("湿度 32%") && hasText("温度 26°"))
        check(hasText("68%") && hasText("≈680 g") && hasText("≈360 g"))
        if(prefix=="8t-"){
            click("编辑A1余量")
            shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS)
            val sheet=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            check(sheet.isShowing)
            val editor=checkNotNull(composeRoot(sheet.window!!.decorView))
            val form=nodes(editor.semanticsOwner.rootSemanticsNode)
            val fields=form.filter{it.config.contains(SemanticsActions.SetText)}
            check(fields.size==2)
            check(fields.last().config[SemanticsActions.SetText].action!!.invoke(androidx.compose.ui.text.AnnotatedString("250")))
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            val saveButton=nodes(editor.semanticsOwner.rootSemanticsNode).single{
                it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="本机保存"}==true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            check(saveButton.config[SemanticsActions.OnClick].action!!.invoke())
            frame("stock-edited")
            check(hasText("250 g") && hasText("25%"))
        }
        machine()
        openLiveFromHome();frame("video");checkPage("机内实况")
        activity.onBackPressedDispatcher.onBackPressed();frame("home")
        if(prefix=="8t-"){
            fun dialogNodes():List<SemanticsNode>{
                shadowOf(Looper.getMainLooper()).idleFor(500,TimeUnit.MILLISECONDS)
                val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                check(dialog.isShowing)
                val content=checkNotNull(composeRoot(dialog.window!!.decorView))
                val panel=content as View
                panel.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.AT_MOST))
                panel.layout(0,0,panel.measuredWidth,panel.measuredHeight)
                val tree=nodes(content.semanticsOwner.rootSemanticsNode)
                if(tree.any{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="一键重打"}==true}){
                    val shot=Bitmap.createBitmap(panel.width,panel.height,Bitmap.Config.ARGB_8888)
                    panel.draw(Canvas(shot))
                    File("build/preview/8t-reprint.png").outputStream().use{shot.compress(Bitmap.CompressFormat.PNG,100,it)}
                    shot.recycle()
                }
                return tree
            }
            fun dialogClick(label:String){
                val button=dialogNodes().single{node->node.config.contains(SemanticsActions.OnClick) &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any{it.text==label}==true}
                check(!button.config.contains(SemanticsProperties.Disabled))
                check(button.config[SemanticsActions.OnClick].action!!.invoke())
            }
            click(sample.name)
            check(dialogNodes().none{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="一键重打"}==true})
            (org.robolectric.shadows.ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog)
                .onBackPressedDispatcher.onBackPressed()
            frame("active-detail-back")
            click("停止");dialogClick("确认停止");frame("demo-idle")
            click(sample.name);dialogClick("一键重打");frame("demo-repeat")
            check(hasText("打印中") && hasText("0%") && hasText("螺旋花瓶.gcode.3mf"))
        }
        click("退出演示");frame("exit")
        if(prefix=="8t-"){
            val printer=activity.app.bambu
            printer.status.value=Link(sample.copy(state="FINISH",progress=100,left=0,layer=sample.layers,nozzle=28.0,bed=27.0,nozzleTarget=0,bedTarget=0),
                online=true,at=now())
            fun checkStats(){
                // The clickable footer merges both labels into one accessibility node.
                val all=nodes(root.semanticsOwner.unmergedRootSemanticsNode)
                fun bounds(text:String)=all.first{it.config.getOrNull(SemanticsProperties.Text)?.any{s->
                    s.text==text}==true}.boundsInRoot
                val bar=all.single{it.config.contains(SemanticsProperties.ProgressBarRangeInfo)}.boundsInRoot
                val a=bounds("完成时间")
                val b=bounds("打印耗时")
                check(kotlin.math.abs(a.top-b.top)<density)
                check(kotlin.math.abs(b.center.x-a.center.x-bar.width/2)<density){"$a $b $bar"}
                val halfTrack=bar.height/2
                val percent=bounds("100%")
                check(bar.center.y-halfTrack>=percent.bottom && bar.center.y+halfTrack<a.top && b.right<bar.right){
                    "$percent $bar $a $b"
                }
            }
            val withTemps=printer.status.value
            val original=app.config.value
            for(name in listOf("a1","mini","p3c","h3c")){
                val rack=Rack.entries.find{it.model.equals(name,true)}
                val kind=if(rack!=null)null else if(name=="mini")PrinterKind.A1_MINI else PrinterKind.A1
                val prefixId=rack?.prefix ?: requireNotNull(kind).prefix
                app.config.value=original.copy(printer=Printer("192.168.1.2",prefixId+"000000000000","testtest"))
                val spoolList=List(rack?.count ?: 4){i->
                    val base=withTemps.report.slots[i%4]
                    val number=(rack?.base ?: 0)+i
                    if(i==5)Spool(number) else base.copy(number=number)
                }
                val unit=rack?.unit ?: 0
                printer.status.value=withTemps.copy(report=withTemps.report.copy(kind=kind,rack=rack,
                    slots=spoolList,tray=spoolList.last().number,trayMask=null,light=true,chamberTemp=if(rack==null)null else 38.0,
                    amsTemps=mapOf(unit to 29.5),amsHumidity=mapOf(unit to AmsHumidity(28))),at=now())
                frame("$name-art")
                check(hasText(rack?.model ?: requireNotNull(kind).title))
                click("放大画面");val illuminated=frame("$name-full")
                if(rack!=null){
                    val on=printer.status.value
                    printer.status.value=on.copy(report=on.report.copy(light=false))
                    frame("$name-dimming").recycle()
                    val off=frame("$name-off")
                    val large=rack==Rack.H3C
                    val k=h*.91f/if(large)816 else 788
                    // The bright strip on the crown should disappear even outside the reel cutout.
                    for(x in 460..680 step 4){
                        val px=(w*.5f+(x-(if(large)517 else 520))*k).toInt()
                        for(y in 2..8){
                            val py=(h*.045f+y*k).toInt()
                            check(android.graphics.Color.green(illuminated.getPixel(px,py))<115){"$name lid glare at $x,$y"}
                        }
                    }
                    fun lightGain(x:Int,y:Int):Int{
                        val px=(w*.5f+(x-(if(large)517 else 520))*k).toInt()
                        val py=(h*.045f+(y-(if(large)89 else 116))*k).toInt()
                        return android.graphics.Color.green(illuminated.getPixel(px,py))-
                            android.graphics.Color.green(off.getPixel(px,py))
                    }
                    val top=if(large)471 else 512
                    for(y in top until top+96 step 3)for(x in 310..550 step 3){
                        check(lightGain(x,y)==0){"$name rack lit at $x,$y"}
                    }
                    check(lightGain(if(large)551 else 545,675)==0)
                    check(lightGain(402,665)>20 && lightGain(425,if(large)734 else 774)>20)
                    off.recycle()
                    // Rear T2 is visible through the roof, to the right of front T3.
                    val colors=listOf("DA191D","FFC226","F1EEEE","121212")
                    val reference=spoolList.mapIndexed{i,s->
                        when(i){
                            4 -> Spool(s.number,"PLA-S","000000",97,transparent=true)
                            in colors.indices -> Spool(s.number,"PLA",colors[i],96)
                            else -> Spool(s.number)
                        }
                    }
                    printer.status.value=on.copy(report=on.report.copy(slots=reference,tray=reference[4].number))
                    frame("$name-depth-settling").recycle()
                    val depth=frame("$name-depth")
                    val px=(w*.5f+(if(large)-58f else -31f)*k).toInt()
                    val py=(h*.045f+(if(large)31 else 37)*k).toInt()
                    val pixel=depth.getPixel(px,py)
                    check(android.graphics.Color.red(pixel)>android.graphics.Color.green(pixel)+18 &&
                        android.graphics.Color.green(pixel)>android.graphics.Color.blue(pixel)+32){"$name T2 not visible through roof"}
                    // The gap between T1 and T3 must remain darker than both rolls.
                    val gapX=if(large)332 else 365
                    fun frontRed(x:Int):Int {
                        val col=(w*.5f+(x-(if(large)517 else 520))*k).toInt()
                        val row=(h*.045f+(if(large)116 else 122)*k).toInt()
                        return android.graphics.Color.red(depth.getPixel(col,row))
                    }
                    val gap=(gapX-3..gapX+3).maxOf{frontRed(it)}
                    check(gap+55<minOf(frontRed(gapX-27),frontRed(gapX+30))){"$name T1/T3 gap missing"}
                    check(frontRed(gapX+(if(large)92 else 98))>130){"$name transparent T5 rendered black"}
                    depth.recycle()
                    printer.status.value=on
                }
                illuminated.recycle()
                click("返回工作台");frame("$name-back")
                if(rack!=null){
                    click("耗材");frame("$name-rack")
                    check(hasText("T1") && hasText("T${rack.count}") && hasText("湿度 28%"))
                    val tree=nodes(root.semanticsOwner.unmergedRootSemanticsNode)
                    val positions=(1..rack.count).map{i->
                        tree.single{it.config.getOrNull(SemanticsProperties.Text)?.any{t->t.text=="T$i"}==true}.boundsInRoot.center
                    }
                    check(positions.zipWithNext().all{(a,b)->a.x<b.x})
                    check(positions.all{it.x in 0f..w.toFloat() && it.y in 0f..h.toFloat()})
                    check(positions.withIndex().all{(i,p)->if(i%2==0)p.y>h*.5f else p.y<h*.5f})
                    click("首页");frame("$name-home")
                }
            }
            app.config.value=original
            printer.status.value=withTemps
            printer.status.value=withTemps.copy(report=withTemps.report.copy(chamberTemp=null,amsTemps=emptyMap()))
            frame("no-enclosure")
            check(!hasText("腔温") && hasText("PLA") && !hasText("26°"))
            printer.status.value=withTemps.copy(report=withTemps.report.copy(chamberTemp=null,tray=255))
            frame("ams-only")
            check(!hasText("腔温") && hasText("–") && !hasText("26°"))
            val longName=withTemps.report.slots.map{if(it.number==0)it.copy(type="PETG-CF") else it}
            printer.status.value=withTemps.copy(report=withTemps.report.copy(slots=longName))
            frame("ams-long-type");check(hasText("PETG-CF") && !hasText("26°"))
            printer.status.value=withTemps
            frame("finished-unknown");checkStats()
            check(hasText("未记录") && hasText("完成时间") && hasText("打印耗时"))
            val end=java.time.LocalDate.now().atTime(6,42).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            val done=printer.status.value
            printer.status.value=done.copy(report=done.report.copy(timing=PrintTiming(end-5_700_000L,end)),at=now())
            val savedConfig=app.config.value
            val previousNote=app.cameraNote.value
            app.config.value=savedConfig.copy(detect=true)
            app.cameraNote.value="有人"
            frame("finished-home");checkStats()
            check(badge("有人") && !badge("实时画面"))
            app.cameraNote.value="无人"
            frame("finished-away")
            check(badge("无人") && !badge("实时画面"))
            app.config.value=savedConfig
            app.cameraNote.value=previousNote
            check(hasText("06:42") && hasText("1小时35分"))
            check(hasText("460 / 460") && !hasText("460 / 460 层"))
            check(!hasText("选择文件打印") && hasText("文件") && hasText("已完成"))
            click("设备");frame("idle-machine")
            fun checkLamp(checked:Boolean,locked:Boolean) {
                val node=nodes(root.semanticsOwner.rootSemanticsNode).single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("腔灯")==true
                }
                check(node.config.contains(SemanticsProperties.Disabled)==locked)
                check(node.config[SemanticsProperties.ToggleableState]==if(checked)
                    androidx.compose.ui.state.ToggleableState.On else androidx.compose.ui.state.ToggleableState.Off)
            }
            checkLamp(true,false)
            val pending=printer.status.value.startLamp(false)!!.copy(lampRequest=LampRequest(false,now()))
            printer.status.value=pending
            frame("pending-lamp")
            checkLamp(false,true)
            openLiveFromHome();frame("pending-full");checkLamp(false,true)
            activity.onBackPressedDispatcher.onBackPressed();frame("pending-home");checkLamp(false,true)
            val sentAt=checkNotNull(pending.lampRequest).sentAt
            printer.status.value=pending.receive(pending.report,true,sentAt+1500)
            frame("pending-home-old-report");checkLamp(false,true)
            click("设备");frame("pending-return");checkLamp(false,true)
            printer.status.value=printer.status.value.receive(pending.report.copy(light=false),false,sentAt+2400)
            frame("lamp-confirmed");checkLamp(false,false)
            fun enabled(label:String):Boolean {
                val n=nodes(root.semanticsOwner.rootSemanticsNode).first {
                    it.config.getOrNull(SemanticsActions.OnClick)!=null &&
                        it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true
                }
                return !n.config.contains(SemanticsProperties.Disabled)
            }
            for(label in listOf("X+","床升","回零","进料","退料"))check(enabled(label)){label}
            fun checkTransfer(slot:String,button:String){
                click(slot)
                shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
                val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                check(dialog.isShowing){"No confirmation for $slot: ${org.robolectric.shadows.ShadowToast.getTextOfLatestToast()}"}
                val dialogRoot=checkNotNull(composeRoot(dialog.window!!.decorView))
                val buttons=nodes(dialogRoot.semanticsOwner.rootSemanticsNode).filter {
                    it.config.getOrNull(SemanticsActions.OnClick)!=null
                }
                fun find(label:String)=buttons.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true
                }
                check(!find(button).config.contains(SemanticsProperties.Disabled))
                check(find("取消").config[SemanticsActions.OnClick].action!!.invoke())
                shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
                check(!dialog.isShowing)
            }
            click("耗材");frame("idle-ams")
            val single=printer.status.value
            val two=single.report.copy(slots=single.report.slots+Spool(4,"PLA","EEB164"),
                amsHumidity=single.report.amsHumidity+(1 to AmsHumidity(level=3)),amsTemps=single.report.amsTemps+(1 to 31.0))
            printer.status.value=single.copy(report=two,at=now())
            frame("ams-two");click("B");frame("ams-level")
            check(hasText("湿度 3 级") && !hasText("湿度 32%") && hasText("温度 31°") && !hasText("温度 26°"))
            printer.status.value=single.copy(report=two.copy(amsHumidity=emptyMap()),at=now())
            frame("ams-without-humidity")
            check(!hasText("湿度 3 级") && !hasText("湿度 32%"))
            printer.status.value=single.copy(at=now())
            frame("ams-restored")
            checkTransfer("A3","确认进料")
            checkTransfer("A1","确认退料")
            // Keep the same device page open while a real home_flag update arrives.
            val unhomed=single.report.merge(json("home_flag" to 0x800))
            printer.status.value=single.copy(report=unhomed,at=now())
            click("设备");frame("before-homing")
            check(hasText("XYZ 未回零"))
            printer.status.value=single.copy(report=unhomed.merge(json("home_flag" to 0x807)),at=now())
            frame("after-homing")
            check(hasText("XYZ 已回零"))
            checkTransfer("X+","确认执行")
            checkTransfer("Y+","确认执行")
            checkTransfer("床升","确认执行")
            for(kind in listOf(PrinterKind.A1,PrinterKind.A1_MINI)){
                printer.status.value=single.copy(report=single.report.copy(kind=kind,homeBits=7),at=now())
                frame("controls-"+kind.name.lowercase())
                check(!hasText("床升") && !hasText("床降"))
                for(label in listOf("X+","Y+","头升","头降","回零","进料","退料"))check(enabled(label)){label}
                checkTransfer("头升","确认执行")
                checkTransfer("头降","确认执行")
                fun dialogLabels():List<String>{
                    shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
                    val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                    check(dialog.isShowing)
                    val d=checkNotNull(composeRoot(dialog.window!!.decorView))
                    val labels=nodes(d.semanticsOwner.rootSemanticsNode).flatMap {
                        it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text->text.text }
                    }
                    (dialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
                    shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
                    return labels
                }
                click("热床")
                val presets=dialogLabels()
                check(if(kind==PrinterKind.A1_MINI)"80°" in presets && "90°" !in presets else "90°" in presets)
                click("风扇")
                val fans=dialogLabels()
                check("部件冷却" in fans && "辅助散热" !in fans && "机箱排风" !in fans)
            }
            // Losing the Z flag on the same page must re-lock Z, not leave a stale permit.
            printer.status.value=single.copy(report=unhomed.merge(json("home_flag" to 0x803)),at=now())
            frame("partial-homing")
            check(hasText("Z 未回零"))
            click("床升")
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            check(org.robolectric.shadows.ShadowToast.getTextOfLatestToast()=="Z 轴未回零，请先回零")
            checkTransfer("X+","确认执行")
            val failed=single.report.copy(state="FAILED")
            fun showFailed(report:Report,name:String,age:Long=0){
                printer.status.value=single.copy(report=report,at=now()-age)
                frame(name)
            }
            showFailed(failed,"failed-controls")
            check(hasText("打印失败") && hasText("XYZ 已回零"))
            for(label in listOf("X+","Y+","床升","床降","回零"))check(enabled(label)){label}
            for(label in listOf("挤出","回抽"))check(enabled(label)){label}
            check(enabled("进料") && enabled("退料"))
            checkTransfer("退料","确认退料")
            click("耗材");frame("failed-ams")
            check(hasText("点选料槽进料 · 点当前槽退料") && !hasText("仅空闲或完成后可操作"))
            checkTransfer("A1","确认退料")
            checkTransfer("A3","确认进料")
            click("设备");showFailed(failed,"failed-device-return")
            checkTransfer("X+","确认执行")
            fun dialogClick(label:String){
                shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
                val dialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                check(dialog.isShowing)
                val owner=checkNotNull(composeRoot(dialog.window!!.decorView))
                val key=nodes(owner.semanticsOwner.rootSemanticsNode).single{
                    it.config.contains(SemanticsActions.OnClick) &&
                        it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true
                }
                check(!key.config.contains(SemanticsProperties.Disabled))
                check(key.config[SemanticsActions.OnClick].action!!.invoke())
            }
            click("喷嘴");dialogClick("设置温度");dialogClick("取消")
            click("热床");dialogClick("设置温度");dialogClick("取消")
            showFailed(failed.copy(nozzle=220.0),"failed-hot")
            checkTransfer("挤出","确认执行")
            checkTransfer("回抽","确认执行")
            click("风扇");dialogClick("满速")
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            val fanDialog=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
            val fanRoot=checkNotNull(composeRoot(fanDialog.window!!.decorView))
            val applyFan=nodes(fanRoot.semanticsOwner.rootSemanticsNode).single{
                it.config.contains(SemanticsActions.OnClick) &&
                    it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="应用 100%"}==true
            }
            check(!applyFan.config.contains(SemanticsProperties.Disabled))
            (fanDialog as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
            shadowOf(Looper.getMainLooper()).idleFor(350,TimeUnit.MILLISECONDS)
            showFailed(failed.copy(error=0x07008003),"failed-unload")
            check(!enabled("挤出") && !enabled("回抽"))
            check(hasText("AMS 退料失败 · 逐次确认") && enabled("X+") && !enabled("退料") && !enabled("进料"))
            checkTransfer("床升","确认执行")
            click("喷嘴");dialogClick("设置温度");dialogClick("取消")
            showFailed(failed.copy(error=1),"failed-error")
            check(!enabled("X+") && hasText("请先处理打印机报错"))
            showFailed(failed.copy(error=0x0300400C),"failed-cancelled")
            check(enabled("挤出") && enabled("回抽"))
            click("热床");dialogClick("停止加热");dialogClick("取消")
            check(enabled("X+") && enabled("退料") && enabled("进料") && hasText("已取消"))
            checkTransfer("退料","确认退料")
            showFailed(failed.copy(tray=255),"failed-unloaded")
            check(!enabled("退料") && enabled("进料"))
            click("进料");dialogClick("A3    ABS");dialogClick("取消")
            click("耗材");frame("failed-reload")
            check(hasText("点选料槽进料"))
            checkTransfer("A3","确认进料")
            click("设备")
            showFailed(failed.copy(amsState=260),"failed-busy")
            check(!enabled("挤出") && !enabled("回抽"))
            check(!enabled("回零") && !enabled("退料") && !enabled("进料") && hasText("AMS 正在换料"))
            showFailed(failed,"failed-stale",15000L)
            check(!enabled("床升") && !enabled("退料") && !enabled("进料")){"stale panel now=${now()} at=${printer.status.value.at} reason=${printer.status.value.staleBlock(now())}"}
            printer.status.value=single.copy(report=failed,at=now())
            printer.manualUntil.value=now()+4000
            frame("locked-machine")
            for(label in listOf("X+","床升","回零","进料","退料"))check(!enabled(label)){label}
            printer.manualUntil.value=0L
            printer.status.value=Link()
        }
        click("智能");frame("devices");checkRail("智能");check(!badge("实时画面"))
        click("首页");frame("home")
        click("连接打印机");frame("settings");check(!badge("实时画面"))
        checkUpdateRow("检查更新")
        check(hasText("v${BuildConfig.VERSION_NAME}"))
        check(hasText("离开后自动息屏"))
        check(!hasText("后台保持打印连接"))
        // A test image with only one eligible launcher can already resolve HOME to this app.
        check(hasText("系统设置") && (hasText("设为桌面") xor hasText("更换桌面")))
        check(hasText("工作台桌面")==hasText("更换桌面"))
        if(prefix=="8t-"){
            val receiver=MonitorRestoreReceiver()
            val system=shadowOf(app)
            while(system.nextStartedService!=null)Unit
            receiver.onReceive(app,android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED))
            check(system.nextStartedService==null)
            val saved=app.config.value
            app.config.value=saved.copy(printer=Printer("192.168.1.23","DEMO12345678901","12345678"))
            receiver.onReceive(app,android.content.Intent(android.content.Intent.ACTION_MAIN))
            check(system.nextStartedService==null)
            for(action in listOf(android.content.Intent.ACTION_BOOT_COMPLETED,android.content.Intent.ACTION_MY_PACKAGE_REPLACED)){
                receiver.onReceive(app,android.content.Intent(action))
                check(system.nextStartedService?.component?.className==PrinterService::class.java.name)
                check(system.nextStartedService==null)
            }
            app.monitoring.value=true
            receiver.onReceive(app,android.content.Intent(android.content.Intent.ACTION_BOOT_COMPLETED))
            check(system.nextStartedService==null)
            frame("settings-paired")
            checkUpdateRow("检查更新")
            check(!hasText("后台保持打印连接"))
            check(!hasText("后台监听未启动，请检查系统后台运行权限。"))
            app.monitoring.value=false
            frame("settings-restricted")
            check(hasText("后台监听未启动，请检查系统后台运行权限。"))
            app.config.value=saved
            frame("settings-restored")
        }
        check(nodes(root.semanticsOwner.rootSemanticsNode).none{
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text.contains("最低亮度")}==true
        })
        val beforeHelp=activity.app.config.value
        click("前摄人体检测说明")
        shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS)
        val help=checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
        check(help.isShowing)
        (help as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        shadowOf(Looper.getMainLooper()).idleFor(400,TimeUnit.MILLISECONDS)
        check(!help.isShowing && activity.app.config.value==beforeHelp)
        for(label in listOf("5 秒","30 秒","1 分钟","5 分钟")){
            val option=nodes(root.semanticsOwner.rootSemanticsNode).single {
                it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true &&
                    it.config.contains(SemanticsActions.OnClick)
            }
            check(option.config[SemanticsProperties.Selected]==(label=="30 秒"))
            check(option.boundsInRoot.height>=48*activity.resources.displayMetrics.density && option.boundsInRoot.bottom<=h)
        }
        fun visible(label:String) = nodes(root.semanticsOwner.rootSemanticsNode).firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true
        }?.boundsInRoot
        for(label in listOf("查找打印机","手动输入 IP")){
            val rect=checkNotNull(visible(label))
            check(rect.height>=50 * activity.resources.displayMetrics.density && rect.bottom<=h)
        }
        check(nodes(root.semanticsOwner.rootSemanticsNode).none{ it.config.getOrNull(SemanticsActions.SetText)!=null })
        click("手动输入 IP");frame("manual")
        check(nodes(root.semanticsOwner.rootSemanticsNode).count{ it.config.getOrNull(SemanticsActions.SetText)!=null }==2)
        check(visible("打印机序列号")==null)
        val save = nodes(root.semanticsOwner.rootSemanticsNode).first {
            it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="保存并连接"}==true
        }.boundsInRoot
        check(save.height >= 50 * activity.resources.displayMetrics.density && save.bottom <= h) { "连接按钮显示不完整 $save" }
        if(prefix=="8t-"){
            controller.newIntent(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME))
            frame("launcher-return")
            checkRail("首页")
        }
        controller.pause().stop().destroy()
}
