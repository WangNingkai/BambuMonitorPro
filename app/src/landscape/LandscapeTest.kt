package com.daxiaamu.bambumonitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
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

private fun render(w:Int,h:Int,prefix:String) {
        val controller=Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity=controller.get()
        val view=activity.window.decorView
        fun frame(name:String) {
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
        }
        check(activity.resources.configuration.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE)
        frame("start")
        val root=(activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0) as ViewRootForTest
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
        click("查看演示");frame("demo")
        val snapshot=nodes(root.semanticsOwner.rootSemanticsNode)
        for (label in listOf("暂停","工作灯","排风扇","AMS","热床","喷嘴","68%")){
            val bounds=snapshot.firstOrNull{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text==label}==true}?.boundsInRoot
                ?: error("missing $label ($prefix) " + snapshot.mapNotNull{it.config.getOrNull(SemanticsProperties.Text)})
            check(bounds.height>0 && bounds.width>0 && bounds.right<=w && bounds.bottom<=h){"不可见 $label ($prefix)"}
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
        if(prefix.isNotEmpty() && prefix!="8t-"){
            machine()
            controller.pause().stop().destroy()
            return
        }
        click("暂停");frame("paused")
        click("继续");frame("resumed")
        click("文件");frame("files")
        click("折叠支架.gcode.3mf");frame("plate")
        click("下一盘");frame("plate2")
        check(nodes(root.semanticsOwner.rootSemanticsNode).any{it.config.getOrNull(SemanticsProperties.Text)?.any{s->s.text=="第 2 盘"}==true})
        activity.onBackPressedDispatcher.onBackPressed();frame("return-files")
        click("耗材");frame("ams")
        machine()
        click("实时画面");frame("video")
        activity.onBackPressedDispatcher.onBackPressed();frame("home")
        click("退出演示");frame("exit")
        if(prefix=="8t-"){
            val printer=activity.app.bambu
            printer.status.value=Link(sample.copy(state="FINISH",nozzle=28.0,bed=27.0,nozzleTarget=0,bedTarget=0),
                online=true,at=now())
            click("设备");frame("idle-machine")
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
                check(dialog.isShowing)
                fun composeRoot(v:View):ViewRootForTest? {
                    if(v is ViewRootForTest)return v
                    if(v is android.view.ViewGroup)for(i in 0 until v.childCount){
                        composeRoot(v.getChildAt(i))?.let{return it}
                    }
                    return null
                }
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
            checkTransfer("A3","确认进料")
            checkTransfer("A1","确认退料")
            click("设备");frame("after-cancel")
            printer.manualUntil.value=now()+4000
            frame("locked-machine")
            for(label in listOf("X+","床升","回零","进料","退料"))check(!enabled(label)){label}
            printer.manualUntil.value=0L
            printer.status.value=Link()
        }
        click("米家");frame("devices")
        click("首页");frame("home")
        click("连接打印机");frame("settings")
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
        controller.pause().stop().destroy()
}
