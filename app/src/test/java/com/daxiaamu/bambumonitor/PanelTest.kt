package com.daxiaamu.bambumonitor

import org.junit.Assert.*
import org.junit.Test
import org.json.*
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PanelTest {
    @Test fun monitorViewsAndProgress(){
        for(page in MonitorPage.entries){
            assertEquals(page,page.turn(1).turn(1).turn(1))
            assertEquals(page,MonitorPage.read(page.name))
            assertEquals(page,page.turn(1).turn(-1))
        }
        assertNull(MonitorPage.read("unknown"))
        val part=cloud("M83\nG1 X20 Y20\n; CHANGE_LAYER\nG1 X30 E1 Z0.2\n; CHANGE_LAYER\nG1 X20 E1 Z0.6\n; CHANGE_LAYER\nG1 X30 E1 Z1.0")!!
        assertEquals(0,part.level(1,3,90))
        assertEquals(part.nz-1,part.level(3,3,100))
        val palette=ModelPreview().palette
        val vase=Cloud.vase
        val rendering=vase.render(320,240,.55f,.4f,palette,vase.level(200,400,50))
        assertTrue(rendering.any{it ushr 24==135})
        assertTrue(rendering.any{it ushr 24==255})
    }
    @Test fun modelFrontFollowsDrag(){
        // Track a red marker on the near face in screen coordinates.
        val cube=Cloud.surface(32,32,32,ByteArray(32*32*32){i->
            if(i/32%32==0 && i%32 in 12..19 && i/1024 in 12..19)2 else 1
        })!!
        val start=ViewAngle(0f,0f)
        fun marker(dx:Float,dy:Float):Pair<Double,Double>{
            val view=start.drag(dx,dy,320,240)
            val frame=cube.render(320,240,view.yaw,view.pitch,intArrayOf(0x0033ff,0xff1100))
            val red=frame.indices.filter{((frame[it] ushr 16) and 255)>(frame[it] and 255)}
            assertTrue(red.isNotEmpty())
            return red.map{it%320}.average() to red.map{it/320}.average()
        }
        val (x,y)=marker(0f,0f)
        assertTrue(marker(18f,0f).first>x && marker(-18f,0f).first<x)
        assertTrue(marker(0f,18f).second>y && marker(0f,-18f).second<y)
    }
    @Test fun smoothSurfaceAndHole(){
        val plate=Cloud.sample(1)
        val pixels=plate.render(778,576,.55f,.4f,ModelPreview().palette)
        val patch=(130..195).flatMap{y->(360..480).map{x->pixels[y*778+x]}}
        assertTrue(patch.all{it ushr 24==255})
        assertTrue(patch.map{it and 255}.let{it.max()-it.min()}<=5)
        assertEquals(0,pixels[139*778+327]) // through hole
        assertEquals(0,pixels[194*778+579])
    }

    @Test fun thinWallsKeepMaterialAndCut(){
        // Single voxel wall viewed head-on. Neither the smoothing step nor
        // clipping at the halfway point should punch holes or mix filaments.
        val wall=Cloud.surface(80,1,80,ByteArray(80*80){if(it%80<40)1 else 2})!!
        val palette=intArrayOf(0xff1100,0x0011ff)
        val frame=wall.render(360,360,0f,0f,palette,39)
        for(y in 40..320)for(x in 40..320){
            val p=frame[360*y+x]
            assertEquals(if(y<180)135 else 255,p ushr 24)
            if(y>=180 && x!=180)assertEquals(x<180,((p ushr 16) and 255)>(p and 255))
        }
        val solid=Cloud.surface(32,32,32,ByteArray(32768){1})!!
        val cut=solid.render(300,300,.55f,1.5f,palette,15)
        for(y in 110..190)for(x in 110..190)assertEquals(255,cut[300*y+x] ushr 24)
    }

    @Test fun thinArcPerimetersAreContinuous(){
        val model=cloud(buildString{
            append("M83\n")
            repeat(340){k->
                val r=44+kotlin.math.sin(k*.018)*6
                append("; CHANGE_LAYER\nG0 Z${k*.2+.2}\nG0 X${120+r} Y120\nG2 I-$r J0 E3\n")
            }
        })!!
        val pixels=model.render(520,440,.55f,.4f,intArrayOf(0x53d9c2))
        var spikes=0
        for(y in 190..310)for(x in 150..370){
            val i=y*520+x
            assertEquals(255,pixels[i] ushr 24)
            if(kotlin.math.abs((pixels[i] and 255)-(pixels[i+1] and 255))>30)spikes++
        }
        assertTrue("speckles in the single perimeter wall: $spikes",spikes<25)
    }

    @Test fun complexSurfaceFallback(){
        val n=150
        val stack=Cloud.surface(n,n,21,ByteArray(n*n*21){if(it/(n*n)%2==0)1 else 0})!!
        val pixels=stack.render(400,320,.6f,.42f,intArrayOf(0x53d9c2),9)
        assertTrue(pixels.count{it ushr 24==255}>2000)
        assertTrue(pixels.count{it ushr 24==135}>500)
        assertEquals(0,pixels.first())
    }

    @Test fun ongoingPrinterNotification(){
        val running=Link(Report("RUNNING","private.3mf",68,48),online=true)
        assertEquals("打印中 · 68% · 剩余 48 分钟",running.printNotice().text)
        assertEquals("已暂停 · 68% · 剩余 48 分钟",running.copy(report=running.report.copy(state="PAUSE")).printNotice().text)
        assertEquals(PrintNotice("已完成"),running.copy(report=running.report.copy(state="FINISH")).printNotice())
        assertEquals(PrintNotice("正在重试"),running.copy(online=false,message="正在重试").printNotice())
        assertEquals(PrintNotice("准备中"),Link(Report("PREPARE",progress=101,left=-1),true).printNotice())
    }
    @Test fun legacyMonitorSwitchIsIgnored(){
        val paired=Config(printer=Printer("192.168.1.23","DEMO12345678901","12345678"),
            detect=false,screenDelay=ScreenDelay.ONE_MINUTE)
        for(enabled in listOf(false,true)){
            val legacy=JSONObject(paired.encode()).put("monitor",enabled)
            val restored=Config.decode(legacy.toString())
            assertEquals(paired,restored)
            assertTrue(restored.printer.ready)
            assertFalse(JSONObject(restored.encode()).has("monitor"))
        }
        assertFalse(Config.decode("""{"monitor":true}""").printer.ready)
    }
    @Test fun modelSource(){
        val files=listOf(CardItem("/cache/支架.gcode.3mf",false,43),CardItem("/cache/另一件.3mf",false,71))
        val old=Report(state="FINISH",name="旧文件",plateIndex=3,gcodeFile="/旧文件.3mf")
        val job=old.merge(json("gcode_state" to "RUNNING","subtask_name" to "支架"))
        assertNull(job.plateIndex)
        assertEquals("",job.gcodeFile)
        assertEquals(files[0],job.modelKey().locate(files))
        assertNull(job.modelKey().locate(files+CardItem("/支架.3mf",false,90)))
        val plates=listOf(Plate(1),Plate(2))
        assertNull(job.modelKey().select(plates))
        val r=job.merge(json("gcode_file" to "Metadata/plate_2.gcode")).merge(json("mc_percent" to 55))
        assertEquals(files[0],r.modelKey().locate(files))
        assertEquals(2,r.modelKey().select(plates)?.number)
        assertNull(r.modelKey().select(listOf(Plate(1))))
        val sub=r.merge(json("gcode_file" to "file:///sdcard/cache/支架.gcode.3mf","plate_idx" to "2"))
        assertEquals("/cache",sub.modelKey().directory)
        assertEquals(files[0],sub.modelKey().locate(files))
        assertNull(sub.copy(gcodeFile="/sdcard/../../x.gcode").modelKey().directory)
        val sent=SentModel(files[0],ModelPreview(Plate(2)),1000)
        assertTrue(sent.matches(sub.modelKey(),2000))
        assertFalse(sent.matches(sub.copy(plateIndex=1).modelKey(),2000))
        assertFalse(sent.matches(sub.modelKey(),130000))
    }
    private fun cloud(s:String)=Toolpath().build{s.byteInputStream()}
    @Test fun deposition(){
        val prelude="M83\nG1 X1 Y1 Z0.2\nG1 X250 E12\n; CHANGE_LAYER\n; FEATURE: Skirt\nG1 Y250 E12\n; FEATURE: Outer wall\n"
        val square="G0 X100 Y100\nG1 X125 E1\nG1 Y125 E1\nG1 X100 E1\nG1 Y100 E1\n"
        val part=cloud(prelude+square+"G1 X220 Y220 E-0.5\nG0 X255 Y255")!!
        assertEquals(212,part.nx)
        assertEquals(212,part.ny)
        assertEquals(1,part.nz)
        assertNull(cloud("G28\nG1 X10 Y10\nG1 Y20 E-1\n"))
        val abs=cloud("M82\nG92 E0\nG0 X1 Y1\nG1 X26 E1\nG1 Y220 E0.2\n")!!
        assertEquals(1,abs.ny)
        val circle=cloud("G90\nM83\nG1 X120 Y100 Z0.2\nT2\nG2 I-20 J0 E4")!!
        assertTrue(circle.ny>=210 && circle.points.all{it ushr 24==2})
        val rel=cloud("G90\nM83\nG0 X50 Y50\nG91\nG1X10E1\nG1Y10E1")!!
        assertEquals(rel.nx,rel.ny)
    }
    @Test fun slicedPreview()=kotlinx.coroutines.runBlocking{
        val tmp=java.io.File.createTempFile("preview",".3mf")
        try{
            java.util.zip.ZipOutputStream(tmp.outputStream()).use{zip->
                for(i in 1..2){
                    zip.putNextEntry(java.util.zip.ZipEntry("Metadata/plate_$i.gcode"))
                    zip.write(("M83\nG1 X10 Y10 Z0.2\nT$i\nG1 X100 E2\n").toByteArray())
                    zip.closeEntry()
                }
            }
            val plates=Slices.read(tmp)
            val cloud=readModel(tmp,plates[1])!!
            assertTrue(cloud.points.all{it ushr 24==2})
            assertNull(readModel(tmp,Plate(3)))
            val palette=ModelPreview(plates[1]).palette
            val model=Cloud.sample(1)
            val front=model.render(360,260,.6f,.4f,palette)
            assertTrue(front.count{it!=0}>10000)
            assertFalse(front.contentEquals(model.render(360,260,1.8f,.5f,palette)))
        }finally{tmp.delete()}
    }
    private val t=1_800_000_000_000L
    @Test fun timingSurvivesPauseAndRestart(){
        var saved:String?=null
        var writes=0
        fun session()=PrintTracker(saved,t+900000){saved=it;writes++}
        val tracker=session()
        val run=Report("RUNNING","vase")
        tracker.update(Report("IDLE"),json(),t-1000,false)
        tracker.update(run.copy(state="PREPARE"),json(),t,true)
        tracker.update(run,json(),t+45000,true)
        tracker.update(run.copy(state="PAUSE"),json(),t+90000,true)
        val after=session()
        assertEquals(t,after.update(run,json(),t+120000,false).start)
        val done=run.copy(state="FINISH")
        val timing=after.update(done,json(),t+200000,true)
        assertEquals("3分20秒",timing.duration())
        assertEquals(timing,after.update(done,json(),t+400000,true))
        assertFalse(saved!!.contains("vase"))
        assertEquals(timing,session().update(done,json(),t+500000,false))
        assertEquals(2,writes)
        assertNull(session().update(done.copy(name="part"),json(),t+501000,false).end)
        assertEquals(PrintTiming(t+600000),after.update(run,json(),t+600000,true))
        assertEquals("10秒",after.update(done,json(),t+610000,true).duration())
    }
    @Test fun neverUseConnectTimeAsCompletion(){
        val done=Report("FINISH","part",100,0)
        val tracker=PrintTracker(null,t){}
        val missing=json("gcode_start_time" to "0","gcode_end_time" to t+5000)
        assertEquals(PrintTiming(),tracker.update(done,missing,t,false))
        assertEquals(PrintTiming(),tracker.update(done,json(),t+5000,true))
        val mid=PrintTracker(null,t){}
        mid.update(done.copy(state="RUNNING",progress=90),json(),t,false)
        assertEquals(PrintTiming(end=t+55000),mid.update(done,json(),t+55000,true))
        val lost=PrintTracker(null,t){}
        lost.update(done.copy(state="RUNNING"),json("gcode_start_time" to "1800000000"),t,false)
        assertEquals(PrintTiming(t),lost.update(done,json(),t+100000,false))
    }
    @Test fun printerTimestampsAndDates(){
        val tracker=PrintTracker("bad data",t){}
        val done=Report("FINISH","part")
        val stamp=json("gcode_start_time" to "1800000000","gcode_end_time" to t+90000000)
        assertEquals("25小时0分",tracker.update(done,stamp,t+91000000,false).duration())
        val zone=java.time.ZoneOffset.UTC
        val day=java.time.LocalDate.of(2026,12,18)
        val end=day.atTime(23,51).toInstant(zone).toEpochMilli()
        assertEquals("23:51",printTime(end,false,zone,day))
        assertEquals("昨天 23:51",printTime(end,false,zone,day.plusDays(1)))
        assertEquals("12-18 23:51",printTime(end,false,zone,day.plusDays(2)))
    }
    @Test fun lateStartStampSurvivesReconnect(){
        var saved:String?=null
        val tracker=PrintTracker(null,t){saved=it}
        val run=Report("RUNNING","part")
        val done=run.copy(state="FINISH")
        val stale=json("gcode_start_time" to t-800000)
        tracker.update(done,stale,t,false)
        tracker.update(run.copy(state="PREPARE"),stale,t+1000,true)
        assertEquals(t+1000,tracker.update(run,stale,t+2000,true).start)
        val current=json("gcode_start_time" to t+3000,"subtask_id" to "42")
        tracker.update(run,current,t+5000,true)
        val result=tracker.update(done,json(),t+103000,true)
        assertEquals("1分40秒",result.duration())
        assertEquals(result,PrintTracker(saved,t+500000){}.update(done,current,t+500000,false))
        val partial=PrintTracker(saved,t+500000){}
        assertEquals(result,partial.update(done,json(),t+500000,false))
        current.put("subtask_id","43")
        assertNull(partial.update(done,current,t+500000,true).end)
        assertNull(PrintTracker(saved,t+500000){}.update(done,current,t+500000,false).end)
    }
    @Test fun abortAndNewTask(){
        var saved:String?=null
        val tracker=PrintTracker(null,t){saved=it}
        val run=Report("RUNNING","part")
        tracker.update(run,json("gcode_start_time" to t),t,false)
        val done=run.copy(state="FINISH")
        tracker.update(done,json(),t+20000,true)
        val next=PrintTracker(saved,t+50000){saved=it}
        assertEquals(PrintTiming(t+30000),next.update(done,json("gcode_start_time" to t+30000),t+50000,false))
        next.update(run,json(),t+60000,true)
        assertEquals(PrintTiming(),next.update(run.copy(state="FAILED"),json(),t+70000,true))
        assertNull(saved)
    }
    private val ready=Report(state="FINISH",nozzle=222.0,homeBits=7,amsState=768,tray=0,
        slots=listOf(Spool(0,"PLA","FE4321",90,190,230),Spool(5,"PETG","112233",48,230,260)))
    private fun encode(action:Manual,r:Report=ready)=JSONObject(action.packet(r,"7")).getJSONObject("print")
    @Test fun chamberFeedback(){
        val off=Link(ready.copy(light=false),true)
        assertNull(off.copy(online=false).startLamp(true))
        assertNull(off.startLamp(false))
        val locked=checkNotNull(off.startLamp(true))
        assertEquals(true,locked.lamp.displayed)
        assertFalse(locked.lamp.canToggle)
        assertNull(locked.startLamp(true))
        assertNull(locked.startLamp(false))
        val sent=locked.copy(lampRequest=locked.lampRequest!!.copy(sentAt=500))
        val stale=sent.receive(off.report,false,400)
        assertTrue(stale.lamp.busy)
        val temp=json("bed_temper" to 55)
        val partial=sent.receive(off.report.merge(temp),temp.chamberLight(),7200)
        assertTrue(partial.lamp.busy)
        assertEquals(true,partial.lamp.displayed)
        val other=json("lights_report" to JSONArray().put(json("node" to "work_light","mode" to "on")))
        assertNull(other.chamberLight())
        val echo=json("lights_report" to JSONArray().put(json("node" to "chamber_light","mode" to "on")))
        val on=partial.receive(partial.report.merge(echo),echo.chamberLight(),7300)
        assertTrue(on.lamp.canToggle)
        assertEquals(true,on.lamp.displayed)
        val waiting=on.startLamp(false)!!
        assertEquals(false,waiting.lamp.displayed)
        val unresolved=waiting.copy(lampRequest=LampRequest(false,7500,13500))
        assertFalse(unresolved.lamp.canToggle)
        assertEquals(false,unresolved.lamp.displayed)
        assertFalse(unresolved.receive(on.report,true,13499).lamp.canToggle)
        assertFalse(unresolved.receive(on.report,null,17000).lamp.canToggle)
        val rejected=unresolved.receive(on.report,true,17000)
        assertTrue(rejected.lamp.canToggle)
        assertEquals(true,rejected.lamp.displayed)
        val late=unresolved.receive(off.report,false,17000)
        assertTrue(late.lamp.canToggle)
        assertEquals(false,late.lamp.displayed)
    }
    @Test fun staleChamberSnapshotsDoNotBounceTheSwitch(){
        for(initial in listOf(true,false)){
            val old=ready.copy(light=initial)
            val target=old.copy(light=!initial)
            var link=Link(old,true).startLamp(!initial)!!.copy(lampRequest=LampRequest(!initial,500))
            assertTrue(link.receive(target,!initial,499).lamp.busy)
            assertTrue(link.receive(target,!initial,500).lamp.canToggle)
            for(at in listOf(501L,1500L,2000L,4900L,6499L)){
                link=link.receive(old,initial,at)
                assertEquals(!initial,link.lamp.displayed)
                assertFalse(link.lamp.canToggle)
                assertNull(link.startLamp(initial))
            }
            val confirmed=link.receive(target,!initial,6500)
            assertEquals(!initial,confirmed.lamp.displayed)
            assertTrue(confirmed.lamp.canToggle)
            assertEquals(initial,confirmed.receive(old,initial,9000).lamp.displayed)
        }
    }
    @Test fun switchFeedback(){
        for(initial in listOf(false,true)){
            val saved=Reading(initial)
            val changing=saved.begin(!initial)!!
            assertEquals(!initial,changing.displayed)
            assertEquals(initial,changing.on)
            assertFalse(changing.canToggle)
            assertNull(changing.begin(initial))
            assertNull(changing.begin(null))
            val lost=changing.failed("timeout")
            assertEquals(initial,lost.displayed)
            assertFalse(lost.canToggle)
            assertNull(lost.begin(!initial))
            assertNotNull(lost.begin(null))
            assertTrue(Reading(!initial).canToggle)
            assertEquals(initial,saved.begin(null)!!.displayed)
        }
        val mi=fan.copy(route=Route.MI)
        assertEquals(2,cloudRequest(mi,null,true).getInt("datasource"))
        assertFalse(cloudRequest(mi,true,true).has("datasource"))
        assertFalse(cloudRequest(mi,null,false).has("datasource"))
    }
    @Test fun homingFlags(){
        val signed=ready.merge(json("home_flag" to -2147483641))
        assertEquals(7,signed.homeBits)
        assertEquals("XYZ 已回零",signed.axisStatus)
        val unsigned=ready.merge(json("home_flag" to "2147483655"))
        assertEquals(signed.homeFlag,unsigned.homeFlag)
        val none=ready.merge(json("home_flag" to 0)).merge(json("bed_temper" to 24))
        val partial=none.merge(json("home_flag" to 0x803))
        assertEquals("Z 未回零",partial.axisStatus)
        assertTrue(none.noAxisFeedback)
        assertFalse(partial.noAxisFeedback)
        for(axis in "XYZ"){
            assertNull(Manual.Move(axis,1).blocked(signed))
            assertNotNull(Manual.Move(axis,1).blocked(none))
            val confirmed=Manual.Move(axis,1,true)
            assertNull(confirmed.blocked(none))
            assertNotNull(confirmed.blocked(none.copy(state="RUNNING")))
            assertNotNull(confirmed.blocked(none.merge(json("home_flag" to 0x800))))
            assertNotNull(confirmed.blocked(none.merge(json("home_flag" to "invalid"))))
            assertEquals(axis=='Z',confirmed.blocked(partial)!=null)
        }
    }
    @Test fun fanFeedback(){
        val packed=json("fan_gear" to 0x80ff00,"cooling_fan_speed" to "15")
        val initial=ready.merge(packed)
        assertEquals(listOf(0,100,50),initial.fans)
        val request=FanRequest(50,100)
        val other=FanRequest(0,110)
        var link=Link(initial,true).setFan(0,null,request).setFan(1,null,other)
        assertEquals(50,link.shownFan(0))
        assertEquals(0,link.shownFan(1))
        assertSame(request,link.setFan(0,null,other).fanRequests[0])
        fun update(p:JSONObject,t:Long){
            link=link.receive(link.report.merge(p),null,t,p.fanReadings())
        }
        update(json("cooling_fan_speed" to "8"),99)
        update(json("cooling_fan_speed" to "0"),2000)
        update(json("big_fan2_speed" to 8),2500)
        assertEquals(50,link.shownFan(0))
        assertEquals(2,link.fanRequests.size)
        update(json("cooling_fan_speed" to 8),3000)
        assertEquals(53,link.shownFan(0))
        assertEquals(setOf(1),link.fanRequests.keys)
        link=link.setFan(1,other,other.copy(verifyAt=6200))
        update(packed,6100)
        update(json("bed_temper" to 25),6300)
        assertEquals(0,link.shownFan(1))
        update(packed,6600)
        assertEquals(100,link.shownFan(1))
        assertTrue(link.fanRequests.isEmpty())
        assertEquals(0,link.setFan(0,null,request).setFan(0,request,null).shownFan(0))
    }
    @Test fun cooling(){
        val live=ready.merge(json("cooling_fan_speed" to "15","big_fan1_speed" to 0,"big_fan2_speed" to "9"))
        assertEquals(listOf(100,0,60),live.fans)
        assertEquals(listOf(100,100,60),live.merge(json("big_fan1_speed" to 15)).fans)
        for(state in listOf("RUNNING","PAUSE","FINISH","IDLE")){
            val r=live.copy(state=state)
            for(i in 1..3){
                assertEquals("M106 P$i S0\n",encode(Manual.Fan(i,0),r).getString("param"))
                assertEquals("M106 P$i S255\n",encode(Manual.Fan(i,100),r).getString("param"))
                assertEquals("M106 P$i S128\n",encode(Manual.Fan(i,50),r).getString("param"))
            }
            assertEquals("M140 S61\n",encode(Manual.Heat(true,61),r).getString("param"))
        }
        assertNotNull(Manual.Heat(true,0).blocked(live.copy(state="PAUSE")))
        assertTrue(runCatching{Manual.Fan(0,50)}.isFailure)
        assertTrue(runCatching{Manual.Fan(2,101)}.isFailure)
        assertNotNull(Manual.Fan(1,20).blocked(live.copy(state="UNKNOWN")))
    }
    @Test fun reportArrivesBetweenScreenTicks(){
        val base=1_000_000L
        for(period in listOf(400L,500L,600L)){
            var last=base
            for(ms in 0L..60_000L step 13L){
                if(ms+base-last>=997L)last=base+ms
                val tick=base+ms/period*period
                val status=Link(ready,true,at=last)
                assertNull(status.controlBlock(tick))
                assertNull(status.staleBlock(tick))
            }
        }
        val saved=Link(ready,true,at=base)
        assertNull(saved.staleBlock(base+12_000))
        assertNotNull(saved.staleBlock(base+12_001))
        assertNotNull(saved.copy(online=false).staleBlock(base-400))
    }
    @Test fun quietLinkRefresh(){
        assertTrue(needsReport(1,0,0))
        assertFalse(needsReport(12000,5999,1000))
        assertTrue(needsReport(13000,5999,1000))
        assertFalse(needsReport(14000,5999,13000))
        assertFalse(needsReport(89999,89900,1000))
        assertTrue(needsReport(121000,120999,1000))
    }
    @Test fun cardSort(){
        val today=java.time.LocalDate.of(2026,1,12)
        val older=CardItem("/A old.3mf",false,100,"Dec 27 17:05")
        val recent=CardItem("/B NEW.3mf",false,120,"Jan 02 08:10")
        val cache=CardItem("/cache",true,0)
        val items=listOf(older,cache,recent)
        assertEquals(2025,older.fileDate(today)?.year)
        assertEquals(listOf(cache,recent,older),cardRows(items,"",true,today))
        assertEquals(listOf(cache,older,recent),cardRows(items,"",false,today))
        assertEquals(listOf(recent),cardRows(items," new ",true,today))
    }
    @Test fun progressiveListing()=kotlinx.coroutines.runBlocking{
        val source=buildString{
            append("total 5000\r\n")
            for(i in 1..5000)append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 文件$i.3mf\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 文件1.3mf\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 ../unsafe.gcode\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 ignore.mp4\n")
            append("type=file;size=25;modify=20260401010000; 最后一件.gcode")
        }.toByteArray()
        val packets=object:java.io.ByteArrayInputStream(source){
            override fun read(bytes:ByteArray,off:Int,len:Int)=super.read(bytes,off,minOf(len,7))
        }
        val batches=mutableListOf<List<CardItem>>()
        val all=Listing.read("/cache",CardInput(packets,source.size.toLong())){visible->
            if(batches.isEmpty())assertTrue(packets.available()>source.size/2)
            batches.add(visible)
        }
        assertEquals("/cache/文件1.3mf",batches.first().single().path)
        assertTrue(batches.any{it.size==8})
        assertEquals(5001,all.size)
        assertEquals("最后一件.gcode",all.last().name)
        assertEquals(all,batches.last())
        for((a,b) in batches.zipWithNext()){
            assertTrue(a.size<b.size)
            assertEquals(a,b.take(a.size))
        }
        val sorted=DirectorySnapshot.complete(all,java.time.LocalDate.of(2026,5,1))
        assertEquals(5001,sorted.fileCount)
        assertEquals(all.last(),sorted.rows(true).first())
        assertEquals(all.first(),sorted.rows(false).first())
    }

    @Test fun directoryFailures()=kotlinx.coroutines.runBlocking{
        val row="type=file;size=123; part.3mf\r\n"
        val source=(row+row).byteInputStream()
        assertTrue(runCatching{Listing.read("/",CardInput(source,row.length.toLong()))}.exceptionOrNull() is DeviceError)
        assertTrue(runCatching{Listing.read("/","nonsense".byteInputStream())}.exceptionOrNull() is DeviceError)
        assertTrue(Listing.read("/","total 0\n".byteInputStream()).isEmpty())
        var partial=0
        val stopped=runCatching{
            Listing.read("/",(row.repeat(100)).byteInputStream()){
                partial++
                throw kotlinx.coroutines.CancellationException("left directory")
            }
        }
        assertTrue(stopped.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(1,partial)
    }

    @Test fun directoryCacheScope(){
        val cache=DirectoryCache()
        val p=Printer(serial="printer-a")
        val q=p.copy(serial="printer-b")
        val files=listOf(CardItem("/cache/test.3mf",false,123))
        val page=DirectorySnapshot.complete(files,java.time.LocalDate.of(2026,3,2))
        cache.put(p,"/cache",page)
        assertNull(cache.get(q,"/cache"))
        assertNull(cache.get(p,"/"))
        assertTrue(runCatching{cache.put(p,"/cache",DirectorySnapshot.partial(files))}.isFailure)
        assertSame(page,cache.get(p,"/cache"))
        repeat(8){cache.put(p,"/dir$it",page)}
        assertNull(cache.get(p,"/cache"))
        cache.put(q,"/cache",page)
        assertNull(cache.get(p,"/dir7"))
        cache.clear()
        assertNull(cache.get(q,"/cache"))
    }

    @Test fun cardListing(){
        val listing="drwxr-xr-x 1 root root 0 Dec  1 12:30 cache\r\n-rw------- 1 bblp ftp 1536 Jan 31  2026 中文 A.gcode.3mf\r\n"+
            "-rwx------ 1 root root 55 Dec  2 15:33 ../bad.gcode\n-rw------- 1 bblp ftp 433 Feb 14 19:32 timelapse.avi"
        assertEquals(listOf("/cache","/中文 A.gcode.3mf"),Listing.parse("/",listing).map{it.path})
        assertEquals("/cache/job.gcode",Listing.parse("/cache","type=file;size=222;modify=20260401010000; job.gcode").single().path)
        assertFalse(Listing.safe("/../x.3mf"));assertFalse(Listing.safe("/x.gcode\r\nLIST"))
        assertEquals(51208,Listing.passive("227 Entering Passive Mode (192,168,1,2,200,8)."))
        assertTrue(runCatching{Listing.passive("227 (1,2,3,4,0,22)")}.isFailure)
    }
    @Test fun plates(){
        val f=java.io.File.createTempFile("panelslice",".3mf")
        try{
            java.util.zip.ZipOutputStream(f.outputStream()).use{zip->
                fun entry(name:String,body:String){
                    zip.putNextEntry(java.util.zip.ZipEntry("Metadata/"+name))
                    zip.write(body.toByteArray());zip.closeEntry()
                }
                entry("plate_4.gcode","; test")
                entry("plate_2.gcode","; test")
                entry("slice_info.config","""<config><plate><metadata key="index" value="4"/><filament id="2" type="PETG" color="#AABBCC" used_g="82.51"/></plate></config>""")
                entry("project_settings.config","""{"printer_model":"Bambu Lab P1S","filament_type":["PLA","PETG","PLA"]}""")
            }
            val parsed=Slices.read(f)
            assertEquals(listOf(2,4),parsed.map{it.number})
            assertEquals("AABBCC",parsed.last().materials.single().color)
            assertEquals(82.51,parsed.last().materials.single().grams)
            val plan=PrintPlan(CardItem("/cache/demo.gcode.3mf",false,5555),parsed.last(),true,mapOf(2 to ready.slots.last()))
            val payload=JSONObject(plan.packet(ready,"55")).getJSONObject("print")
            assertEquals("Metadata/plate_4.gcode",payload.getString("param"))
            assertEquals("file:///sdcard/cache/demo.gcode.3mf",payload.getString("url"))
            assertEquals("[-1,5,-1]",payload.getJSONArray("ams_mapping").toString())
            assertNotNull(plan.blocked(ready.copy(state="RUNNING")))
            assertNotNull(plan.copy(mapping=emptyMap()).blocked(ready))
            assertNotNull(plan.copy(mapping=mapOf(2 to ready.slots.first())).blocked(ready))
            assertNotNull(plan.copy(plate=parsed.last().copy(model="P3C")).blocked(ready))
            assertNotNull(plan.blocked(ready.copy(trayMask=1)))
            val raw=PrintPlan(CardItem("/a.gcode",false,90),Plate(0),false,emptyMap())
            assertEquals("/sdcard/a.gcode",JSONObject(raw.packet(ready,"5")).getJSONObject("print").getString("param"))
        }finally{f.delete()}
    }
    @Test fun jog(){
        for(axis in "XYZ")for(step in listOf(1,-1,10,-10,100,-100)){
            val msg=encode(Manual.Move(axis,step))
            assertEquals("gcode_line",msg.getString("command"))
            val g=msg.getString("param")
            assertTrue("M211 X1 Y1 Z1\n" in g && "G91\n" in g && g.endsWith("M211 R\n"))
            assertEquals(step/10.0,g.substringAfter("G1 $axis").substringBefore(' ').toDouble(),0.001)
        }
        assertEquals("G28\n",encode(Manual.Home).getString("param"))
        assertNotNull(Manual.Move('Z',10).blocked(ready.copy(homeBits=3)))
        assertNotNull(Manual.Move('X',10).blocked(ready.copy(homeBits=null)))
        assertTrue(runCatching{Manual.Move('E',10)}.isFailure)
        assertTrue(runCatching{Manual.Move('X',200)}.isFailure)
    }
    @Test fun manualInterlocks(){
        for(m in listOf(Manual.Move('X',1),Manual.Home,Manual.Feed(5,0),Manual.Heat(false,210),ready.change(5))){
            for(bad in listOf("RUNNING","PAUSE","PREPARE","","UNKNOWN"))
                assertTrue(runCatching{encode(m,ready.copy(state=bad))}.isFailure)
            assertNotNull(m.blocked(ready.copy(error=1)))
            assertNotNull(m.blocked(ready.copy(amsState=260)))
        }
        assertNull(Link(ready,true,at=1000).controlBlock(9000))
        assertNotNull(Link(ready,false,at=1000).controlBlock(1000))
        assertNotNull(Link(ready,true,at=1000).controlBlock(14000))
    }
    @Test fun failedPrintRecovery(){
        val failed=ready.copy(state="RUNNING").merge(json("gcode_state" to "FAILED","print_error" to 0))
        val cancelled=failed.merge(json("print_error" to 50348044))
        assertEquals("打印失败",failed.status)
        assertEquals("已取消",cancelled.status)
        assertFalse(cancelled.hasPrintFault)
        assertTrue(failed.copy(error=0x0300400D).hasPrintFault)
        val recovery=listOf(Manual.Heat(false,210),Manual.Heat(false,0),Manual.Home)+
            "XYZ".map{Manual.Move(it,10)}
        for(r in listOf(failed,cancelled)){
            assertEquals("FAILED",r.state)
            assertNull(r.axisAndNozzleBlock)
            assertEquals("M104 S210\n",encode(Manual.Heat(false,210),r).getString("param"))
            for(action in recovery){
                assertNull(action.blocked(r))
                assertEquals(encode(action,ready).getString("param"),encode(action,r).getString("param"))
                for(unsafe in listOf(r.copy(error=1),r.copy(error=0x0300400D),r.copy(amsState=260),
                    r.copy(state="PREPARE"),r.copy(state="RUNNING"),r.copy(state="PAUSE"))){
                    assertTrue(runCatching{encode(action,unsafe)}.isFailure)
                }
            }
            assertNotNull(Manual.Move('Z',10).blocked(r.copy(homeBits=3)))
            assertNotNull(Manual.Move('X',10,true).blocked(r.copy(homeBits=null)))
            assertNotNull(Manual.Move('X',10).blocked(r.copy(homeBits=0,homeFlag=0L)))
            assertNotNull(Link(r,true,at=1000).controlBlock(1200))
            for(other in listOf(Manual.Feed(5,0),r.change(5),Manual.Heat(true,55),Manual.Fan(1,50)))
                assertNotNull(other.blocked(r))
            assertNotNull(PrintPlan(CardItem("/a.gcode",false,90),Plate(0),false,emptyMap()).blocked(r))
        }
        assertNotNull(Manual.Home.blocked(cancelled.copy(state="IDLE")))
    }
    @Test fun failedUnloadRequiresExplicitConfirmation(){
        val r=ready.merge(json("gcode_state" to "FAILED","print_error" to 0x07008003L))
        assertTrue(r.hasPrintFault && r.failedUnload)
        for(a in listOf(Manual.Home,Manual.Heat(false,215),Manual.Heat(false,0))+"XYZ".map{Manual.Move(it,10)}){
            assertNull(a.blocked(r))
            assertTrue(runCatching{a.packet(r,"3")}.isFailure)
            assertEquals(a.packet(ready,"3"),a.packet(r,"3",confirmedUnloadFault=true))
            for(v in listOf(r.copy(state="RUNNING"),r.copy(state="PAUSE"),r.copy(state="IDLE"),
                r.copy(error=0x07008004),r.copy(amsState=null),r.copy(amsState=260))){
                assertTrue(runCatching{a.packet(v,"3",confirmedUnloadFault=true)}.isFailure)
            }
        }
        assertNotNull(Manual.Move('Z',1).blocked(r.copy(homeBits=3)))
        assertNotNull(Manual.Feed(1,0).blocked(r))
        assertNotNull(r.change(255).blocked(r))
        assertNotNull(r.manualBlock)
    }
    @Test fun extrusion(){
        for(i in listOf(1,-1,5,-5,10,-10)){
            val m=Manual.Feed(i,0)
            assertTrue(encode(m).getString("param").contains("M83\nG1 E$i F180\n"))
            for(t in listOf(null,30.0,199.9,231.0))assertNotNull(m.blocked(ready.copy(nozzle=t)))
            assertNotNull(m.blocked(ready.copy(tray=5)))
        }
        assertNotNull(Manual.Feed(5,5).blocked(ready.copy(tray=5,nozzle=225.0)))
        assertTrue(runCatching{Manual.Feed(100,0)}.isFailure)
        assertEquals("M104 S220\n",encode(Manual.Heat(false,220)).getString("param"))
        assertEquals("M140 S0\n",encode(Manual.Heat(true,0)).getString("param"))
        assertTrue(runCatching{Manual.Heat(false,290)}.isFailure)
        assertTrue(runCatching{Manual.Heat(true,105)}.isFailure)
    }
    @Test fun actionLabels(){
        assertEquals("确认进料",ready.change(5).confirmLabel)
        assertEquals("确认退料",ready.change(255).confirmLabel)
        assertEquals("确认执行",Manual.Home.confirmLabel)
    }
    @Test fun enclosureAndAmsTemperatures(){
        val update=JSONObject("""{"chamber_temper":38.4,"ams":{"tray_now":"4","ams":[
            {"id":"0","temp":"25.7"},{"id":"1","temp":30,"humidity_raw":"37"}]}}""")
        val report=Report().merge(update)
        assertEquals(38.4,report.chamberTemp)
        assertEquals(mapOf(0 to 25.7,1 to 30.0),report.amsTemps)
        assertEquals(1,report.activeAms)
        val next=report.merge(JSONObject("""{"ams":{"ams":[{"id":"0","humidity":"2"}]}}"""))
        assertEquals(report.amsTemps,next.amsTemps)
        assertEquals(report.chamberTemp,next.chamberTemp)
        val removed=next.merge(JSONObject("""{"ams":{"tray_now":"255","ams_exist_bits":"02"}}"""))
        assertEquals(listOf(1),removed.amsUnits)
        assertEquals(1,removed.activeAms)
        assertTrue(removed.merge(JSONObject("""{"ams":{"ams":[]}}""")).amsTemps.isEmpty())
        val bad=next.merge(JSONObject("""{"chamber_temper":0,"ams":{"ams":[
            {"id":"0","temp":"NaN"},{"id":"1","temp":"0.0"},{"id":"5","temp":"50"}]}}"""))
        assertNull(bad.chamberTemp)
        assertTrue(bad.amsTemps.isEmpty())
        assertNull(next.merge(json("chamber_temper" to 5),p1s=true).chamberTemp)
        assertEquals(5.0,next.merge(json("chamber_temper" to 5)).chamberTemp)
        val packed=json("device" to json("ctc" to json("info" to json("temp" to ((60 shl 16)+43)))))
        assertEquals(43.0,next.merge(packed).chamberTemp)
    }
    @Test fun humidityPerAms(){
        val start=Report().merge(JSONObject("""{"ams":{"ams":[
            {"id":"0","humidity_raw":"32","humidity":"2"},
            {"id":1,"humidity":3},
            {"id":"2","humidity_raw":0,"humidity":0},
            {"id":"3","humidity_raw":"255","humidity":6}
        ]}}"""))
        assertEquals(setOf(0,1),start.amsHumidity.keys)
        assertEquals("湿度 32%",start.amsHumidity[0]?.label)
        assertEquals("湿度 3 级",start.amsHumidity[1]?.label)
        val change=start.merge(JSONObject("""{"ams":{"ams":[
            {"id":0,"tray":[{"id":0,"tray_type":"PLA"}]},
            {"id":1,"humidity_raw":48}
        ]}}""")).merge(json("mc_percent" to 65))
        assertEquals("湿度 32%",change.amsHumidity[0]?.label)
        assertEquals("湿度 48%",change.amsHumidity[1]?.label)
        val missing=change.merge(JSONObject("""{"ams":{"ams":[
            {"id":"0","humidity_raw":null},{"id":"1","humidity_raw":"-1","humidity":"?"}
        ]}}"""))
        assertEquals("湿度 2 级",missing.amsHumidity[0]?.label)
        assertNull(missing.amsHumidity[1])
        assertEquals(setOf(1),change.merge(json("ams" to json("ams_exist_bits" to "02"))).amsHumidity.keys)
        assertTrue(change.merge(json("ams" to json("ams" to JSONArray()))).amsHumidity.isEmpty())
    }
    @Test fun amsTransfer(){
        val load=encode(ready.change(5))
        assertEquals("ams_change_filament",load.getString("command"))
        assertEquals(1,load.getInt("ams_id"));assertEquals(1,load.getInt("slot_id"));assertEquals(5,load.getInt("target"))
        assertEquals(210,load.getInt("curr_temp"));assertEquals(245,load.getInt("tar_temp"))
        val unload=encode(ready.change(255))
        assertEquals(255,unload.getInt("target"));assertEquals(255,unload.getInt("slot_id"))
        assertNotNull(ready.change(0).blocked(ready))
        assertNotNull(ready.change(2).blocked(ready))
        assertNotNull(ready.change(5).blocked(ready.copy(trayMask=1)))
        assertNotNull(ready.change(5).blocked(ready.copy(tray=255)))
        assertNotNull(ready.change(5).blocked(ready.copy(amsState=null)))
        val empty=ready.copy(tray=255)
        assertEquals(0,encode(empty.change(0),empty).getInt("target"))
        assertNotNull(empty.change(255).blocked(empty))
    }
    @Test fun reportLimits(){
        val r=ready.merge(JSONObject("""{"home_flag":2147483651,"ams_status":259,"ams":{"tray_exist_bits":"21",
        "ams":[{"id":"1","tray":[{"id":"1","nozzle_temp_min":"235","nozzle_temp_max":"255"}]}]}}"""))
        assertEquals(3,r.homeBits);assertTrue(r.busyAms);assertTrue(r.present(5))
        assertEquals(235,r.slots.last().low)
        val changed=r.merge(json("ams_status" to 0))
        assertFalse(changed.busyAms);assertEquals(255,changed.slots.last().high)
        assertEquals(3,changed.homeBits)
    }
    private val fan=Device(name="排气",rule=Rule.AMS,materials=" ABS,ASA",delayMin=10)
    private val active=Report().merge(JSONObject("""{"gcode_state":"RUNNING","mc_percent":29,"nozzle_temper":245.1,
        "ams":{"tray_now":"1","ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA"},{"id":"1","tray_type":"ABS"}]}]}}"""))

    @Test fun deltaAndRemoval(){
        assertEquals("ABS",active.current)
        val b=active.merge(json("mc_percent" to 31))
        assertEquals(31,b.progress);assertEquals(245.1,b.nozzle)
        assertEquals("PLA",b.merge(json("ams" to json("tray_now" to "0"))).current)
        assertNull(b.merge(JSONObject("""{"ams":{"ams":[{"id":"0","tray":[{"id":"1"}]}]}}""")).current)
        assertNull(b.merge(json("ams" to json("tray_now" to "255"))).current)
        assertNull(b.merge(json("ams" to json("tray_now" to "254"))).current)
    }
    @Test fun fanChangesAndDelay(){
        val rule=Automation()
        fun choose(t:Long,r:Report?)=rule.decide(fan,t,null,r)
        assertNull(choose(0,active.copy(state="IDLE")))
        assertEquals(true,choose(100,active))
        assertNull(choose(200,null))
        assertNull(choose(300,active.copy(tray=255)))
        assertEquals(false,choose(400,active.copy(tray=0)))
        assertEquals(true,choose(500,active.copy(state="PAUSE")))
        val end=active.copy(state="FINISH")
        assertNull(choose(600,end));assertNull(choose(600599,end))
        assertEquals(false,choose(600600,end))
    }
    @Test fun newJobCancelsPendingShutdown(){
        val rule=Automation()
        rule.decide(fan,0,null,active)
        rule.decide(fan,1,null,active.copy(state="FINISH"))
        assertTrue(rule.until!=null)
        assertNull(rule.decide(fan,100,null,active.copy(state="PREPARE")))
        assertNull(rule.until)
        assertEquals(true,rule.decide(fan,600001,null,active))
        assertNull(rule.decide(fan,600002,null,active.copy(state="UNKNOWN")))
    }
    @Test fun screenDelaySettings(){
        assertEquals(listOf(5,30,60,300),ScreenDelay.entries.map { it.seconds })
        for(delay in ScreenDelay.entries){
            val cfg=Config(detect=true,lock=true,screenDelay=delay)
            assertEquals(cfg,Config.decode(cfg.encode()))
        }
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config().screenDelay)
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config.decode("{}").screenDelay)
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config.decode("""{"screen_delay":-1}""").screenDelay)
    }
    @Test fun screenDelayRestartsOnFaceAndTouch(){
        for(delay in ScreenDelay.entries){
            val timer=PresenceTimer(1000)
            val ms=delay.seconds*1000L
            assertFalse(timer.screenDue(1000+ms-1,0,delay))
            assertTrue(timer.screenDue(1000+ms,0,delay))
            val faceTime=2000+ms
            timer.frame(faceTime,true)
            timer.frame(faceTime+ms-1,false)
            assertFalse(timer.screenDue(faceTime+ms-1,1000,delay))
            assertTrue(timer.screenDue(faceTime+ms,1000,delay))
            val touch=faceTime+2500
            assertFalse(timer.screenDue(touch+ms-1,touch,delay))
            assertTrue(timer.screenDue(touch+ms,touch,delay))
            timer.frame(touch+ms,true)
            assertFalse(timer.screenDue(touch+ms,touch,delay))
        }
    }
    @Test fun screenDelayChangesWithoutChangingFaceAutomation(){
        val timer=PresenceTimer(0)
        timer.frame(1000,true)
        assertEquals(true,timer.frame(6000,false))
        assertTrue(timer.screenDue(6000,0,ScreenDelay.FIVE_SECONDS))
        assertFalse(timer.screenDue(6000,0,ScreenDelay.FIVE_MINUTES))
        assertEquals(false,timer.frame(31000,false))
        assertFalse(timer.screenDue(31000,0,ScreenDelay.FIVE_MINUTES))
        assertTrue(timer.screenDue(301000,0,ScreenDelay.FIVE_MINUTES))
    }
    @Test fun presence(){
        val p=PresenceTimer(0)
        assertNull(p.frame(1000,false))
        assertEquals(true,p.frame(11500,true))
        assertEquals(true,p.frame(41499,false))
        assertEquals(false,p.frame(41500,false))
        assertEquals(true,p.frame(42000,true))
        val light=fan.copy(rule=Rule.FACE)
        assertNull(Automation().decide(light,0,null,active))
        assertEquals(true,Automation().decide(light,0,true,null))
    }
    @Test fun printerIdentity(){
        val sn="01P00A123456789"
        assertEquals(sn,PrinterDiscovery.parseSubject("CN=$sn"))
        assertEquals(sn,PrinterDiscovery.parseSubject("O=Printer, CN=$sn.bambulab.com,C=CN"))
        assertNull(PrinterDiscovery.parseSubject("CN=not-a-printer"))
        assertNull(PrinterDiscovery.parseSubject("CN=$sn.example.org"))
        val data="""NOTIFY * HTTP/1.1
Location: 192.168.1.23
NT: urn:bambulab-com:device:3dprinter:1
NTS: ssdp:alive
USN: $sn
DevName.bambu.com: My P1S"""
        val device=PrinterDiscovery.announcement("192.168.1.23",data)
        assertEquals(sn,device?.sn)
        assertEquals("My P1S",device?.label)
        assertTrue(device!!.compatible)
        val p3c=data.replace(sn,"331001234567890ABC")+"\nDevModel.bambu.com: N11"
        val other=PrinterDiscovery.announcement("192.168.1.23",p3c)!!
        assertEquals("P3C",other.modelName)
        assertFalse(other.compatible)
        val p1s=PrinterDiscovery.announcement("192.168.1.23",data+"\nDevModel.bambu.com: C12")!!
        assertTrue(p1s.compatible)
        assertEquals(sn,p1s.sn)
        assertTrue(p1s.copy(sn="").compatible)
        val c12=data.replace("NTS: ssdp:alive\n","").replace("Location:", "HOST: 239.255.255.250:1900\nLocation:")+"\nDevModel.bambu.com: C12"
        assertEquals(p1s,PrinterDiscovery.announcement("192.168.1.23",c12.replace("\n","\r\n")))
        assertNull(PrinterDiscovery.announcement("192.168.1.24",c12))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",c12+"\nNTS: ssdp:byebye"))
        val reply=data.replace("NOTIFY * HTTP/1.1","HTTP/1.1 200 OK").replace("NT: ","ST: ").replace("NTS: ssdp:alive","EXT:")
        assertEquals(device,PrinterDiscovery.announcement("192.168.1.23",reply+"\u0000"))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",reply.replace("200 OK","400 Bad Request")))
        assertNull(PrinterDiscovery.announcement("192.168.1.24",data))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",data.replace("3dprinter","tv")))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",data.replace("alive","byebye")))
    }
    @Test fun autoPairing()=kotlinx.coroutines.runBlocking {
        val found=FoundPrinter("192.168.1.23","01P00A123456789","P1S")
        val typed=Printer(ip=found.ip,code="12345678")
        assertTrue(typed.canIdentify)
        assertFalse(typed.ready)
        val resolved=typed.resolveSerial { address-> assertEquals(found.ip,address);found.sn }
        assertTrue(resolved.ready)
        assertEquals(resolved,resolved.resolveSerial { error("already selected") })
        assertEquals(resolved,resolved.select(found))
        assertEquals("",resolved.select(found.copy(ip="192.168.1.24")).code)
        assertEquals("",resolved.select(found.copy(sn="01P00A123456780")).code)
        assertFalse(typed.copy(code="").canIdentify)
        assertTrue(runCatching { typed.resolveSerial { "" } }.isFailure)
    }
    @Test fun input(){
        assertTrue(privateIp("192.168.1.1"));assertTrue(privateIp("172.31.2.1"))
        for(s in listOf("example.org","192.168.1.999","172.32.0.14","10.0.1.0/path","8.8.8.8","127.0.0.1")) assertFalse(privateIp(s))
        assertFalse(Home.valid("http://internet.invalid"))
        assertTrue(Home.valid("http://192.168.2.2:8123"))
        assertFalse(Home.valid("https://username:pass@example.org"))
    }
    @Test fun configRoundTrip(){
        val c=Config(Printer("10.0.0.10","A00123456789","12345678"),listOf(fan,Device(route=Route.HA,id="light.a")),true)
        assertEquals(c,Config.decode(c.encode()))
    }
    @Test fun video(){
        val auth=Commands.cameraAuth("abcdefgh")
        assertEquals(80,auth.size);assertEquals("bblp",String(auth,16,4));assertEquals("abcdefgh",String(auth,48,8))
        val bytes=byteArrayOf(-1,-40,1,2,3,-1,-39)
        val header=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array()
        assertArrayEquals(bytes,Commands.jpeg(DataInputStream((header+bytes).inputStream())))
        assertTrue(runCatching { Commands.jpeg(DataInputStream(ByteArray(16).inputStream())) }.isFailure)
    }
    @Test fun commands(){
        assertEquals("chamber_light",JSONObject(Commands.make("ledctrl","on")).getJSONObject("system").getString("led_node"))
        assertEquals("pause",JSONObject(Commands.make("pause")).getJSONObject("print").getString("command"))
        assertTrue(runCatching { Commands.make("print_speed","0") }.isFailure)
    }
    @Test fun localPackets(){
        val codec=MiLan("00112233445566778899aabbccddeeff")
        val packet=codec.pack(ByteArray(32),json("id" to 3,"result" to JSONArray().put(json("code" to 0,"value" to false))))
        assertFalse(readResult(codec.unpack(packet,3).getJSONArray("result"),null))
        assertTrue(runCatching { codec.unpack(packet,4) }.isFailure)
        packet[31]=(packet[31].toInt() xor 1).toByte()
        assertTrue(runCatching { codec.unpack(packet,3) }.isFailure)
    }
    @Test fun cloudPacket(){
        val enc=MiEnvelope("AQIDBA==",ByteArray(12))
        val data="面板".toByteArray()
        assertArrayEquals(data,enc.crypt(enc.crypt(data)))
        assertFalse(property(fan,null).has("value"))
        assertEquals(false,property(fan,false).getBoolean("value"))
    }
}
